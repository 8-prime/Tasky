package dev.tasky.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import kotlinx.coroutines.flow.MutableStateFlow
import dev.tasky.android.domain.RecipeImport
import dev.tasky.android.domain.CookingRef
import dev.tasky.android.ui.TaskyRoot
import dev.tasky.android.ui.VolumeKeyHost
import dev.tasky.android.ui.theme.TaskyTheme

/** An invite link: tasky://join?server=<url>&code=<code> */
data class InviteLink(val server: String, val code: String)

class MainActivity : ComponentActivity(), VolumeKeyHost {
    private val invite = MutableStateFlow<InviteLink?>(null)
    /** A recipe link shared to the app, waiting to be imported. */
    private val sharedUrl = MutableStateFlow<String?>(null)

    override var volumeKeys: ((up: Boolean) -> Unit)? = null

    /** While a screen listens (cooking mode), the volume keys page instead of changing the volume. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val handler = volumeKeys
        if (handler != null && isVolumeKey(keyCode)) {
            if (event.repeatCount == 0) handler(keyCode == KeyEvent.KEYCODE_VOLUME_UP)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        (volumeKeys != null && isVolumeKey(keyCode)) || super.onKeyUp(keyCode, event)

    private fun isVolumeKey(keyCode: Int) = keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handle(intent)
        val container = (application as TaskyApp).container
        setContent {
            TaskyTheme {
                TaskyRoot(container, invite, sharedUrl)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent?) {
        parseInvite(intent?.data)?.let { invite.value = it }
        if (intent?.action == Intent.ACTION_SEND && intent.type?.startsWith("text/") == true) {
            val url = RecipeImport.sharedUrl(intent.getStringExtra(Intent.EXTRA_TEXT), intent.getStringExtra(Intent.EXTRA_SUBJECT))
            if (url != null) sharedUrl.value = url
            else Toast.makeText(this, R.string.share_only_links, Toast.LENGTH_LONG).show()
        }
        // A timer notification: open cooking mode for its meal.
        intent?.getStringExtra(EXTRA_COOK_MEAL)?.let { mealId ->
            val ref = CookingRef(mealId, intent.getStringExtra(EXTRA_COOK_ENTRY), intent.getIntExtra(EXTRA_COOK_SERVINGS, 0))
            (application as TaskyApp).container.timers.openRequests.value = ref
            intent.removeExtra(EXTRA_COOK_MEAL)
        }
    }

    companion object {
        const val EXTRA_COOK_MEAL = "cook_meal_id"
        const val EXTRA_COOK_ENTRY = "cook_plan_entry_id"
        const val EXTRA_COOK_SERVINGS = "cook_servings"

        fun parseInvite(uri: Uri?): InviteLink? {
            if (uri == null || uri.scheme != "tasky" || uri.host != "join") return null
            val server = uri.getQueryParameter("server") ?: return null
            val code = uri.getQueryParameter("code") ?: return null
            return InviteLink(server, code)
        }
    }
}
