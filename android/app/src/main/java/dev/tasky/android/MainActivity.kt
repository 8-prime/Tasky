package dev.tasky.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import kotlinx.coroutines.flow.MutableStateFlow
import dev.tasky.android.domain.RecipeImport
import dev.tasky.android.ui.TaskyRoot
import dev.tasky.android.ui.theme.TaskyTheme

/** An invite link: tasky://join?server=<url>&code=<code> */
data class InviteLink(val server: String, val code: String)

class MainActivity : ComponentActivity() {
    private val invite = MutableStateFlow<InviteLink?>(null)
    /** A recipe link shared to the app, waiting to be imported. */
    private val sharedUrl = MutableStateFlow<String?>(null)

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
    }

    companion object {
        fun parseInvite(uri: Uri?): InviteLink? {
            if (uri == null || uri.scheme != "tasky" || uri.host != "join") return null
            val server = uri.getQueryParameter("server") ?: return null
            val code = uri.getQueryParameter("code") ?: return null
            return InviteLink(server, code)
        }
    }
}
