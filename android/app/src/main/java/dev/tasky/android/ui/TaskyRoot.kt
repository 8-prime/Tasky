package dev.tasky.android.ui

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.tasky.android.AppContainer
import dev.tasky.android.BuildConfig
import dev.tasky.android.InviteLink
import dev.tasky.android.R
import dev.tasky.android.ui.onboarding.OnboardingScreen
import dev.tasky.android.ui.onboarding.OnboardingViewModel
import kotlinx.coroutines.flow.MutableStateFlow

@Composable
fun TaskyRoot(
    container: AppContainer,
    invite: MutableStateFlow<InviteLink?>,
    sharedUrl: MutableStateFlow<String?> = MutableStateFlow(null),
) {
    val session by container.sessions.session.collectAsState()
    val pendingInvite by invite.collectAsState()
    if (session == null) {
        val vm: OnboardingViewModel = viewModel {
            OnboardingViewModel(container.account, container.sessions.lastServerUrl, BuildConfig.DEFAULT_SERVER_URL)
        }
        LaunchedEffect(pendingInvite) {
            pendingInvite?.let {
                vm.openInvite(it.server, it.code)
                invite.value = null
            }
        }
        // A shared recipe link waits until the user has signed in; MainScaffold then opens it.
        val pendingShare by sharedUrl.collectAsState()
        val context = LocalContext.current
        LaunchedEffect(pendingShare) {
            if (pendingShare != null) Toast.makeText(context, R.string.share_sign_in_first, Toast.LENGTH_LONG).show()
        }
        OnboardingScreen(vm)
    } else {
        // Already signed in: v1 has one household per user, so invite links are ignored.
        LaunchedEffect(pendingInvite) { invite.value = null }
        MainScaffold(container, sharedUrl)
    }
}
