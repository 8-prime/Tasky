package dev.tasky.android.ui.household

import dev.tasky.android.R
import dev.tasky.android.api.ApiException
import dev.tasky.android.api.ReceiptApi
import dev.tasky.api.ErrorCode
import dev.tasky.api.ReceiptDraft
import dev.tasky.api.ReceiptModel
import dev.tasky.api.ReceiptProviderSettings
import dev.tasky.api.ReceiptProviderTestResult
import dev.tasky.api.UpdateReceiptProviderRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The receipt scanning setup against a fake server (no OpenRouter involved). */
@OptIn(ExperimentalCoroutinesApi::class)
class ReceiptSettingsViewModelTest {
    private val models = listOf(
        ReceiptModel("anthropic/claude-haiku-5.5", "Claude Haiku 5.5", true, "google/gemini-3.5-flash-lite", 0.0105),
        ReceiptModel("google/gemini-3.5-flash-lite", "Gemini 3.5 Flash Lite", true, "anthropic/claude-haiku-5.5", 0.0011),
        ReceiptModel("openai/gpt-6-luna", "GPT-6 Luna", false, null, 0.02),
    )

    private inner class Fake : ReceiptApi {
        var settings = ReceiptProviderSettings(configured = false)
        var loadError: Exception? = null
        var putError: Exception? = null
        val puts = mutableListOf<UpdateReceiptProviderRequest>()
        var removed = 0
        var modelCalls = 0

        override suspend fun receiptProvider(householdId: String): ReceiptProviderSettings {
            assertEquals("h1", householdId)
            loadError?.let { throw it }
            return settings
        }
        override suspend fun setReceiptProvider(householdId: String, req: UpdateReceiptProviderRequest): ReceiptProviderSettings {
            putError?.let { throw it }
            puts += req
            settings = ReceiptProviderSettings(true, req.model, req.fallback_model, "sk-or-…one")
            return settings
        }
        override suspend fun removeReceiptProvider(householdId: String) {
            removed++
            settings = ReceiptProviderSettings(configured = false)
        }
        override suspend fun receiptModels(householdId: String): List<ReceiptModel> {
            modelCalls++
            return models
        }
        override suspend fun testReceiptProvider(householdId: String) = ReceiptProviderTestResult(true, 44, 44, 7.2)
        override suspend fun parseReceipt(householdId: String, jpeg: ByteArray, onUpload: (Float) -> Unit): ReceiptDraft = error("unused")
    }

    private val api = Fake()
    private var refreshed = 0
    private lateinit var vm: ReceiptSettingsViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        vm = ReceiptSettingsViewModel({ api }, { "h1" }) { refreshed++ }
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun ownerWithoutSetupGetsTheFormWithTheDefaultModelAndItsFallback() {
        vm.load(owner = true)
        val s = vm.state.value
        assertTrue(s.editing)
        assertEquals("anthropic/claude-haiku-5.5", s.model)
        assertEquals("google/gemini-3.5-flash-lite", s.fallback)
        assertTrue(s.needsKey)
        assertFalse(s.canSave) // no key yet
        vm.setApiKey("  sk-or-test-key-for-tasky-tests-one ")
        assertTrue(vm.state.value.canSave)
    }

    @Test
    fun membersOnlySeeTheStatus() {
        vm.load(owner = false)
        assertFalse(vm.state.value.editing)
        assertEquals(0, api.modelCalls)
        assertFalse(vm.state.value.settings!!.configured)
    }

    @Test
    fun serverWithScanningTurnedOffHidesTheSection() {
        api.loadError = ApiException(404, ErrorCode.NotFound, "off")
        vm.load(owner = true)
        assertTrue(vm.state.value.off)
        assertNull(vm.state.value.loadError)
    }

    @Test
    fun fallbackFollowsTheModelUntilPickedAndNeverEqualsIt() {
        vm.load(owner = true)
        vm.pickModel("google/gemini-3.5-flash-lite")
        assertEquals("anthropic/claude-haiku-5.5", vm.state.value.fallback)
        vm.pickModel("openai/gpt-6-luna")
        assertEquals("", vm.state.value.fallback) // no suggestion for untested models
        vm.pickFallback("google/gemini-3.5-flash-lite")
        vm.pickModel("anthropic/claude-haiku-5.5")
        assertEquals("google/gemini-3.5-flash-lite", vm.state.value.fallback) // picked by hand: kept
        vm.pickModel("google/gemini-3.5-flash-lite")
        assertEquals("", vm.state.value.fallback)
    }

    @Test
    fun savingSendsTheTrimmedKeyThenOnlyModelsAndRefreshesTheHousehold() = runBlocking {
        val saved = mutableListOf<Int>()
        val collector = launch(Dispatchers.Unconfined) { vm.saved.collect { saved += it } }
        vm.load(owner = true)
        vm.setApiKey(" sk-or-test-key-for-tasky-tests-one ")
        vm.save()
        assertEquals(
            UpdateReceiptProviderRequest("sk-or-test-key-for-tasky-tests-one", "anthropic/claude-haiku-5.5", "google/gemini-3.5-flash-lite"),
            api.puts.single(),
        )
        val s = vm.state.value
        assertFalse(s.editing)
        assertEquals("", s.apiKey)
        assertEquals("sk-or-…one", s.settings!!.key_hint)
        assertEquals(1, refreshed)

        // Changing only the model keeps the stored key.
        vm.edit()
        assertFalse(vm.state.value.needsKey)
        assertEquals(1, api.modelCalls) // loaded once
        vm.pickModel("openai/gpt-6-luna")
        vm.pickFallback("")
        vm.save()
        assertEquals(UpdateReceiptProviderRequest(null, "openai/gpt-6-luna", null), api.puts.last())
        assertEquals(listOf(R.string.receipts_saved_on, R.string.receipts_saved_updated), saved)
        collector.cancel()
    }

    @Test
    fun aRefusedKeyStaysInTheFormWithItsError() {
        vm.load(owner = true)
        vm.setApiKey("sk-or-test-key-for-tasky-tests-one")
        api.putError = ApiException(422, ErrorCode.ProviderKeyInvalid, "invalid key")
        vm.save()
        val s = vm.state.value
        assertTrue(s.editing)
        assertFalse(s.saving)
        assertEquals(ErrorCode.ProviderKeyInvalid, (s.formError as ApiException).code)
        assertEquals("sk-or-test-key-for-tasky-tests-one", s.apiKey)
        assertEquals(0, refreshed)
    }

    @Test
    fun testConnectionShowsTheResultAndRemoveTurnsItOff() = runBlocking {
        api.settings = ReceiptProviderSettings(true, "anthropic/claude-haiku-5.5", null, "sk-or-…one")
        vm.load(owner = true)
        assertFalse(vm.state.value.editing)
        vm.test()
        assertEquals(ReceiptProviderTestResult(true, 44, 44, 7.2), vm.state.first { !it.testing }.testResult)
        vm.remove()
        assertEquals(1, api.removed)
        assertFalse(vm.state.value.settings!!.configured)
        assertNull(vm.state.value.testResult)
        assertTrue(vm.state.value.editing) // ready to set it up again
        assertEquals(1, refreshed)
    }
}
