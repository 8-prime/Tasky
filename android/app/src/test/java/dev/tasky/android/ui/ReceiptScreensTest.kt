package dev.tasky.android.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToString
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.tasky.android.api.ReceiptApi
import dev.tasky.android.data.Session
import dev.tasky.android.data.SessionStore
import dev.tasky.android.data.TaskyRepository
import dev.tasky.android.data.db.TaskyDatabase
import dev.tasky.android.sync.Hlc
import dev.tasky.android.sync.LocalStore
import dev.tasky.android.ui.expenses.ExpensesScreen
import dev.tasky.android.ui.expenses.ExpensesViewModel
import dev.tasky.android.ui.expenses.ReceiptScanDeps
import dev.tasky.android.ui.household.ReceiptSettingsSection
import dev.tasky.android.ui.household.ReceiptSettingsViewModel
import dev.tasky.android.ui.theme.TaskyTheme
import dev.tasky.api.ReceiptDraft
import dev.tasky.api.ReceiptModel
import dev.tasky.api.ReceiptProviderSettings
import dev.tasky.api.ReceiptProviderTestResult
import dev.tasky.api.UpdateReceiptProviderRequest
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Receipt scanning on screen: the entry points and the household setup (no dialogs with text fields, see ScreensTest). */
@RunWith(RobolectricTestRunner::class)
class ReceiptScreensTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var db: TaskyDatabase
    private lateinit var repo: TaskyRepository
    private lateinit var sessions: SessionStore
    private val online = MutableStateFlow(true)

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TaskyDatabase::class.java)
            .allowMainThreadQueries().build()
        repo = TaskyRepository(LocalStore(db) { "me" }, Hlc("ui")) {}
        sessions = SessionStore(ApplicationProvider.getApplicationContext(), PlainBox)
    }

    @After
    fun tearDown() {
        sessions.clear()
        db.close()
    }

    private fun signIn(receiptScanning: Boolean) = sessions.save(
        Session("https://tasky.example.com", "t", "me", "me", "Me", "h1", "Home", receiptScanning = receiptScanning),
    )

    private fun waitFor(text: String) = try {
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: Throwable) {
        val roots = compose.onAllNodes(isRoot())
        (0 until roots.fetchSemanticsNodes().size).forEach { println(roots[it].printToString()) }
        throw e
    }

    private val api = object : ReceiptApi {
        var settings = ReceiptProviderSettings(false)
        override suspend fun receiptProvider(householdId: String) = settings
        override suspend fun setReceiptProvider(householdId: String, req: UpdateReceiptProviderRequest) = settings
        override suspend fun removeReceiptProvider(householdId: String) = Unit
        override suspend fun receiptModels(householdId: String) = listOf(
            ReceiptModel("anthropic/claude-haiku-5.5", "Claude Haiku 5.5", true, "google/gemini-3.5-flash-lite", 0.0105),
            ReceiptModel("google/gemini-3.5-flash-lite", "Gemini 3.5 Flash Lite", true, null, 0.0011),
        )
        override suspend fun testReceiptProvider(householdId: String) = ReceiptProviderTestResult(true, 44, 44, 7.0)
        override suspend fun parseReceipt(householdId: String, jpeg: ByteArray, onUpload: (Float) -> Unit): ReceiptDraft = error("unused")
    }

    private fun expensesVm() = ExpensesViewModel(
        repo, sessions,
        receipts = ReceiptScanDeps({ api }, { "h1" }, online, prepare = { File.createTempFile("scan", ".jpg") }),
    )

    private fun showExpenses(vm: ExpensesViewModel) {
        val snackbar = SnackbarHostState()
        compose.setContent {
            CompositionLocalProvider(LocalSnackbarHostState provides snackbar) { TaskyTheme { ExpensesScreen(vm) } }
        }
    }

    @Test
    fun scanButtonOnlyWhenTheHouseholdHasScanning() {
        signIn(receiptScanning = false)
        showExpenses(expensesVm())
        waitFor("No expenses yet")
        compose.onNode(hasContentDescription("Scan receipt")).assertDoesNotExist()
    }

    @Test
    fun offlineTheScanButtonExplainsWhyItCantScan() {
        signIn(receiptScanning = true)
        online.value = false
        showExpenses(expensesVm())
        waitFor("No expenses yet")
        compose.onNodeWithContentDescription("Scan receipt").performClick()
        waitFor("Scanning needs a connection to the server")
    }

    /** Robolectric has no Google Play services: the photo comes from the camera app or the photo picker. */
    @Test
    fun withoutPlayServicesScanningOffersCameraAndPhotoPicker() {
        signIn(receiptScanning = true)
        showExpenses(expensesVm())
        waitFor("No expenses yet")
        compose.onNodeWithContentDescription("Scan receipt").performClick()
        waitFor("The document scanner isn’t available on this device")
        compose.onNodeWithText("Take a photo").assertExists()
        compose.onNodeWithText("Choose a photo").assertExists()
    }

    @Test
    fun ownerSeesTheSetupWithKeyHintAndActions() {
        api.settings = ReceiptProviderSettings(true, "anthropic/claude-haiku-5.5", "google/gemini-3.5-flash-lite", "sk-or-…one")
        val vm = ReceiptSettingsViewModel({ api }, { "h1" })
        compose.setContent { TaskyTheme { Column { ReceiptSettingsSection(vm, owner = true, ownerName = "Me", scanning = true) } } }
        waitFor("On, using Claude Haiku 5.5, then Gemini 3.5 Flash Lite.")
        compose.onNodeWithText("OpenRouter key: sk-or-…one").assertExists()
        compose.onNodeWithText("Remove").assertExists()
        compose.onNodeWithText("Test connection").performClick()
        waitFor("It works: the sample receipt was read correctly (44 of 44 lines)")
    }

    @Test
    fun membersSeeWhoCanSetItUp() {
        val vm = ReceiptSettingsViewModel({ api }, { "h1" })
        compose.setContent {
            TaskyTheme { Column { ReceiptSettingsSection(vm, owner = false, ownerName = "Anna", scanning = false); SnackbarHost(SnackbarHostState()) } }
        }
        waitFor("Off.")
        compose.onNodeWithText("Anna can set it up with an OpenRouter key", substring = true).assertExists()
        compose.onNode(hasText("Test connection")).assertDoesNotExist()
    }
}
