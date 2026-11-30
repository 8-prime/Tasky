package dev.tasky.android.ui

import android.app.Dialog
import android.graphics.Bitmap
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.tasky.android.data.SessionStore
import dev.tasky.android.data.TaskyRepository
import dev.tasky.android.data.db.TaskyDatabase
import dev.tasky.android.sync.Hlc
import dev.tasky.android.sync.LocalStore
import dev.tasky.android.ui.components.AdjustResizeForIme
import dev.tasky.android.ui.components.EntryDialog
import dev.tasky.android.ui.list.ShoppingListScreen
import dev.tasky.android.ui.list.ShoppingListViewModel
import dev.tasky.android.ui.meals.MealEditScreen
import dev.tasky.android.ui.meals.MealEditViewModel
import dev.tasky.android.ui.plan.PlanScreen
import dev.tasky.android.ui.plan.PlanViewModel
import dev.tasky.android.ui.theme.TaskyTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/**
 * Edge-to-edge: with a (simulated) status bar, tab screens inside [TabsScaffold] must keep their
 * top bar below it, and entry forms must make room for the keyboard exactly once. Robolectric has
 * no real system bars or keyboard, so insets are dispatched by hand.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-night-xxhdpi")
class InsetsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var db: TaskyDatabase
    private lateinit var repo: TaskyRepository
    private val statusBarPx = 120
    private val navBarPx = 60

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TaskyDatabase::class.java)
            .allowMainThreadQueries().build()
        repo = TaskyRepository(LocalStore(db) { "me" }, Hlc("ui")) {}
        runBlocking { repo.addToList(repo.createList("Groceries"), "Milk", 1.0, "l") }
    }

    @After
    fun tearDown() = db.close()

    private val imePx = 900

    private fun showInTabs(
        withNavigationBar: Boolean = true,
        imeShown: Boolean = false,
        screen: @androidx.compose.runtime.Composable () -> Unit,
    ) {
        compose.runOnUiThread { WindowCompat.setDecorFitsSystemWindows(compose.activity.window, false) }
        compose.setContent {
            TaskyTheme {
                TabsScaffold(bottomBar = {
                    if (withNavigationBar) {
                        NavigationBar {
                            NavigationBarItem(selected = true, onClick = {}, icon = { Icon(Icons.Filled.Home, null) }, label = { Text("Tab") })
                        }
                    }
                }) { modifier -> androidx.compose.foundation.layout.Box(modifier) { screen() } }
            }
        }
        compose.runOnUiThread {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, statusBarPx, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, navBarPx))
                .apply {
                    if (imeShown) {
                        // The keyboard's inset is measured from the screen bottom, so it covers the navigation bar too.
                        setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, imePx))
                        setVisible(WindowInsetsCompat.Type.ime(), true)
                    }
                }
                .build()
            ViewCompat.dispatchApplyWindowInsets(compose.activity.window.decorView, insets)
        }
        compose.waitForIdle()
    }

    private fun assertBelowStatusBar(text: String, shot: String) {
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
        val top = compose.onNodeWithText(text, substring = true).getBoundsInRoot().top
        val statusBarDp = with(compose.density) { statusBarPx.toDp() }
        File("build/screenshots/insets").mkdirs()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File("build/screenshots/insets/$shot.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue("'$text' top $top must be below the status bar ($statusBarDp)", top >= statusBarDp + 4.dp)
    }

    @Test
    fun planTopBarClearsStatusBar() {
        val vm = PlanViewModel(repo, SessionStore(ApplicationProvider.getApplicationContext(), PlainBox))
        showInTabs { PlanScreen(vm) }
        assertBelowStatusBar("Week of", "plan")
    }

    @Test
    fun listTopBarClearsStatusBar() {
        val vm = ShoppingListViewModel(repo)
        showInTabs { ShoppingListScreen(vm) }
        assertBelowStatusBar("Groceries", "list")
    }

    /** The meal editor (a pushed screen, no tab bar) ends its form exactly at the keyboard: no extra navigation-bar gap. */
    @Test
    fun mealEditorPadsForTheKeyboardOnce() {
        val vm = MealEditViewModel(repo, null)
        showInTabs(withNavigationBar = false, imeShown = true) { MealEditScreen(vm) {} }
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("New meal")).fetchSemanticsNodes().isNotEmpty() }
        val form = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).getBoundsInRoot()
        val root = compose.onRoot().getBoundsInRoot()
        val imeDp = with(compose.density) { imePx.toDp() }
        val expected = root.bottom - imeDp
        assertTrue("form bottom ${form.bottom} must be at the keyboard top $expected", (form.bottom - expected).value in -1f..1f)
    }

    private fun latestDialog(): Dialog {
        compose.waitForIdle()
        return ShadowDialog.getLatestDialog() ?: error("no dialog shown")
    }

    private fun adjustMode(d: Dialog) = d.window!!.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST

    @Suppress("DEPRECATION")
    private val adjustResize = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE

    /**
     * Entry dialogs resize for the keyboard. Compose dialog windows come up with adjustPan: the
     * dialog is only shifted until the cursor shows, so the unit field and its menu ended up half
     * under the keyboard.
     */
    @Test
    fun entryDialogWindowResizesForTheKeyboard() {
        compose.setContent {
            TaskyTheme {
                EntryDialog(onDismissRequest = {}, title = "Add ingredient", confirmButton = { Text("Save") }) { Text("Unit") }
            }
        }
        val dialog = latestDialog()
        assertEquals(adjustResize, adjustMode(dialog))
        // Compose sets the mode again whenever the dialog recomposes; it must not win.
        compose.runOnUiThread { dialog.window!!.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN) }
        assertEquals(adjustResize, adjustMode(dialog))
    }

    /**
     * ModalBottomSheet sets adjustNothing on API 30+, so the window's visible frame (which
     * ExposedDropdownMenu uses to place its menu) still includes the keyboard area and the unit
     * menu opened downwards, behind the keyboard.
     */
    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun bottomSheetWindowResizesForTheKeyboard() {
        compose.setContent {
            TaskyTheme {
                ModalBottomSheet(onDismissRequest = {}) {
                    AdjustResizeForIme()
                    Text("Add item")
                }
            }
        }
        val sheet = latestDialog()
        assertEquals(adjustResize, adjustMode(sheet))
        compose.runOnUiThread { sheet.window!!.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING) }
        assertEquals(adjustResize, adjustMode(sheet))
    }
}
