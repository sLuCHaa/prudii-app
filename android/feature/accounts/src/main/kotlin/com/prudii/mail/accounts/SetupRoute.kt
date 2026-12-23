package com.prudii.mail.accounts

import android.Manifest
import android.accounts.AccountManager
import android.app.Activity
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import android.view.WindowManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * The whole setup: forms, check, and the sign-in in the browser. [onClose] is called when the user leaves
 * from the first page, and when the last page is done.
 */
@Composable
fun SetupRoute(
    viewModel: SetupViewModel,
    onClose: () -> Unit,
    settings: DeviceSettings,
    modifier: Modifier = Modifier,
) {
    val activity = LocalActivity.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    val close by rememberUpdatedState(onClose)

    val consent = rememberLauncherForActivityResult(StartIntentSenderForResult()) { result ->
        viewModel.onGoogleConsent(result.data)
    }
    val chooser = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        val email = result.data?.getStringExtra(AccountManager.KEY_ACCOUNT_NAME)
        viewModel.onGoogleAccount(email.takeIf { result.resultCode == Activity.RESULT_OK })
    }
    // Pages with a password stay out of screenshots and the recent-apps view.
    val secure = state.page == SetupPage.SIGN_IN || state.page == SetupPage.SERVERS || state.page == SetupPage.CHECK
    val window = activity?.window
    DisposableEffect(window, secure) {
        if (secure) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (secure) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    // Google wants its consent screen opened, once.
    state.consent?.let { pending ->
        LaunchedEffect(pending) {
            consent.launch(IntentSenderRequest.Builder(pending).build())
            viewModel.consentLaunched()
        }
    }
    // Back from a settings page: the model looks whether it gave what the page asked for.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.resumed() }
    val notifications = rememberLauncherForActivityResult(RequestPermission()) { granted ->
        val again = activity?.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) == true
        viewModel.notificationAnswer(granted, again)
    }
    // The last page is done.
    LaunchedEffect(state.finished) { if (state.finished) close() }

    SetupFormPage(
        model = viewModel,
        onClose = onClose,
        onGoogle = { chooser.launch(viewModel.googleChooser()) },
        onMicrosoft = { activity?.let(viewModel::signInWithMicrosoft) },
        onReopen = {
            if (viewModel.state.value.form.preset?.signIn == com.prudii.mail.data.SignInWay.GOOGLE) {
                viewModel.resetBrowser()
                chooser.launch(viewModel.googleChooser())
            } else {
                activity?.let(viewModel::reopenBrowser)
            }
        },
        modifier = modifier,
        googleAvailable = viewModel.googleAvailable,
        settings = settings,
        onAskNotifications = {
            // Before Android 13 there is no dialog: only the settings are left.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                viewModel.notificationAnswer(granted = false, mayAskAgain = false)
            }
        },
    )
}
