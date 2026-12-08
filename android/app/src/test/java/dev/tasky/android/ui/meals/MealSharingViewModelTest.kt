package dev.tasky.android.ui.meals

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.tasky.android.api.ApiException
import dev.tasky.android.data.MealSharing
import dev.tasky.android.data.TaskyRepository
import dev.tasky.android.data.db.TaskyDatabase
import dev.tasky.android.sync.Hlc
import dev.tasky.android.sync.LocalStore
import dev.tasky.api.ErrorCode
import dev.tasky.api.MealShareResponse
import dev.tasky.api.RedeemMealShareResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Sharing a meal and adding a shared one, against an in-memory store and a fake server. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class MealSharingViewModelTest {
    private lateinit var db: TaskyDatabase
    private lateinit var repo: TaskyRepository

    private class FakeSharing(
        var shareResult: suspend () -> MealShareResponse = { MealShareResponse("ABCD-1234", 1_000) },
        var redeemResult: suspend (String) -> RedeemMealShareResponse = { RedeemMealShareResponse("copy", "Soup") },
    ) : MealSharing {
        val shared = mutableListOf<String>()
        val redeemed = mutableListOf<String>()
        override suspend fun share(mealId: String) = shareResult().also { shared += mealId }
        override suspend fun redeem(code: String) = redeemResult(code).also { redeemed += code }
        var pdfResult: suspend (String, Int) -> ByteArray = { id, servings -> "%PDF-$id@$servings".toByteArray() }
        override suspend fun pdf(mealId: String, servings: Int) = pdfResult(mealId, servings)
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TaskyDatabase::class.java)
            .allowMainThreadQueries().build()
        repo = TaskyRepository(LocalStore(db) { "a" }, Hlc("t")) {}
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private fun invalidCode() = ApiException(404, ErrorCode.InvalidShareCode, "unknown")

    @Test
    fun `sharing asks the server for a code for this meal`() {
        val soup = runBlocking { repo.createMeal("Soup", 2, null, null) }
        val fake = FakeSharing()
        val vm = MealPageViewModel(repo, soup, null, sharing = fake)
        assertTrue(vm.canShare)
        vm.share()
        assertEquals(ShareCodeState.Ready(MealShareResponse("ABCD-1234", 1_000)), vm.share.value)
        assertEquals(listOf(soup), fake.shared)
        vm.dismissShare()
        assertNull(vm.share.value)
    }

    @Test
    fun `exporting a PDF fetches it at the chosen servings`() {
        val soup = runBlocking { repo.createMeal("Soup", 2, null, null) }
        val fake = FakeSharing()
        val vm = MealPageViewModel(repo, soup, null, sharing = fake)
        vm.exportPdf(5)
        assertEquals("%PDF-$soup@5", (vm.pdf.value as PdfExport.Ready).bytes.decodeToString())
        vm.pdfHandled()
        assertNull(vm.pdf.value)

        fake.pdfResult = { _, _ -> throw invalidCode() }
        vm.exportPdf(2)
        assertTrue(vm.pdf.value is PdfExport.Failed)
    }

    @Test
    fun `a failed share shows the error, and closing a pending one drops its result`() {
        val soup = runBlocking { repo.createMeal("Soup", 2, null, null) }
        val fake = FakeSharing(shareResult = { throw invalidCode() })
        val vm = MealPageViewModel(repo, soup, null, sharing = fake)
        vm.share()
        assertTrue(vm.share.value is ShareCodeState.Failed)

        val pending = CompletableDeferred<MealShareResponse>()
        fake.shareResult = { pending.await() }
        vm.share()
        assertEquals(ShareCodeState.Loading, vm.share.value)
        vm.dismissShare()
        pending.complete(MealShareResponse("LATE-CODE", 1))
        assertNull(vm.share.value)
    }

    @Test
    fun `without a server there is nothing to share or redeem`() {
        val soup = runBlocking { repo.createMeal("Soup", 2, null, null) }
        assertFalse(MealPageViewModel(repo, soup, null).canShare)
        assertFalse(MealsViewModel(repo).canRedeem)
    }

    @Test
    fun `redeeming opens the copy and closes the dialog`() {
        val fake = FakeSharing()
        val vm = MealsViewModel(repo, sharing = fake)
        vm.startRedeem()
        assertEquals(RedeemState(), vm.redeem.value)
        val opened = mutableListOf<String>()
        vm.redeem("abcd-1234") { opened += it }
        assertEquals(listOf("abcd-1234"), fake.redeemed)
        assertEquals(listOf("copy"), opened)
        assertNull(vm.redeem.value)
    }

    @Test
    fun `a bad code keeps the dialog open with the error`() {
        val vm = MealsViewModel(repo, sharing = FakeSharing(redeemResult = { throw invalidCode() }))
        vm.startRedeem()
        val opened = mutableListOf<String>()
        vm.redeem("nope") { opened += it }
        val state = vm.redeem.value!!
        assertFalse(state.busy)
        assertEquals(ErrorCode.InvalidShareCode, (state.error as ApiException).code)
        assertTrue(opened.isEmpty())
        vm.dismissRedeem()
        assertNull(vm.redeem.value)
    }
}
