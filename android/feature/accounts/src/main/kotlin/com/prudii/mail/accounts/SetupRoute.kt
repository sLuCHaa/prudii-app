package com.prudii.mail.accounts

import android.accounts.AccountManager
import android.app.Activity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.activity.result.contract.ActivityResultContracts.StartIntentSenderForResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import android.view.WindowManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * The whole setup: forms, check, and the sign-in in the browser. [onClose] is called when the user leaves
 * from the first page, and when the account is saved.
 */
@Composable
fun SetupRoute(viewModel: SetupViewModel, onClose: () -> Unit, modifier: Modifier = Modifier) {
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
    // The saved account is the end of this part: the pace and the battery follow in the next task.
    if (state.page == SetupPage.FETCH) LaunchedEffect(Unit) { close() }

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
    )
}
