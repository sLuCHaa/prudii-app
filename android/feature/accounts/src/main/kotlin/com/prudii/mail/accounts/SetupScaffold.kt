package com.prudii.mail.accounts

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.activity.compose.BackHandler
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.prudii.mail.ui.PrudiiIcons
import com.prudii.mail.ui.WIDE_DP

internal val COLUMN_MAX: Dp = 560.dp
private val WIDE_MAX: Dp = 1080.dp

/** Wide enough for two columns: the manual setup has access on the left and servers on the right. */
@Composable
internal fun isWide(): Boolean = LocalConfiguration.current.screenWidthDp >= WIDE_DP

/** "Step n of 3": the provider is 1, all forms and the check are 2, the fetch is 3. */
internal fun SetupPage.step(): Int? = when (this) {
    SetupPage.WELCOME -> null
    SetupPage.PROVIDER -> 1
    SetupPage.SIGN_IN, SetupPage.SERVERS, SetupPage.POP3_RULE, SetupPage.BROWSER, SetupPage.CHECK -> 2
    SetupPage.FETCH -> 3
    SetupPage.NOTIFICATIONS, SetupPage.BATTERY, SetupPage.SAMSUNG -> null
}

internal const val STEPS = 3

/** Top bar, the three steps, a scrolling column of at most 560 dp, and the main buttons below it, out of the scroll. */
@Composable
internal fun SetupScaffold(
    title: String?,
    step: Int?,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    wide: Boolean = false,
    foot: @Composable ColumnScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val max = if (wide) WIDE_MAX else COLUMN_MAX
    Column(modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                IconButton(onBack) { Icon(painterResource(PrudiiIcons.Back), stringResource(R.string.back)) }
            } else {
                Box(Modifier.padding(start = 16.dp))
            }
            if (title != null) {
                Text(
                    title,
                    Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                )
            }
        }
        if (step != null) Steps(step)
        Box(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = max).fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
        Box(Modifier.fillMaxWidth(), Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = max).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = foot,
            )
        }
    }
}

@Composable
private fun Steps(step: Int) {
    val description = stringResource(R.string.step_of, step, STEPS)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .semantics { contentDescription = description },
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        repeat(STEPS) { index ->
            Box(
                Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)).background(
                    if (index < step) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                ),
            )
        }
    }
}

/** Whether the main button of [page] starts the check: then it says "Connect", otherwise "Next". */
internal fun SetupForm.startsCheck(page: SetupPage, wide: Boolean): Boolean {
    val joined = wide && manual && page == SetupPage.SIGN_IN
    val path = path(false).let { if (joined) it - SetupPage.SERVERS else it }
    return path.getOrNull(path.indexOf(page) + 1) == SetupPage.CHECK
}

/**
 * The pages of the setup with forms. The waiting page (check) only shows a progress bar here.
 * [googleAvailable]: false on a device without Play services, where Google needs an app password.
 */
@Composable
fun SetupFormPage(
    model: SetupViewModel,
    onClose: () -> Unit,
    onGoogle: () -> Unit,
    onMicrosoft: () -> Unit,
    modifier: Modifier = Modifier,
    googleAvailable: Boolean = true,
    onReopen: (() -> Unit)? = null,
    settings: DeviceSettings = NoDeviceSettings,
    onAskNotifications: () -> Unit = {},
) {
    val state by model.state.collectAsStateWithLifecycle()
    val wide = isWide()
    val back = { if (!model.back()) onClose() }
    BackHandler(onBack = back)
    // A failed check shows the form that led to it, with the problem on top.
    val page = if (state.page == SetupPage.CHECK && state.problem != null) {
        state.form.path(false).let { it.getOrElse(it.indexOf(SetupPage.CHECK) - 1) { SetupPage.PROVIDER } }
    } else {
        state.page
    }
    Box(modifier) {
        when {
            state.page == SetupPage.CHECK && state.busy -> CheckPage(state, model::cancel)
            state.page == SetupPage.BROWSER && (state.busy || state.problem != null) -> {
                val google = state.form.preset?.signIn == com.prudii.mail.data.SignInWay.GOOGLE
                BrowserPage(state, onReopen ?: { if (google) onGoogle() else onMicrosoft() }, back)
            }
            state.busy || page.waits() -> WorkingPage(page, back)
            page == SetupPage.FETCH -> FetchPage(state, model, back)
            page == SetupPage.NOTIFICATIONS -> NotificationsPage(state, model, settings, onAskNotifications)
            page == SetupPage.BATTERY -> BatteryPage(state, model, settings)
            page == SetupPage.SAMSUNG -> SamsungPage(state, model, settings)
            page == SetupPage.WELCOME -> WelcomePage(model)
            page == SetupPage.PROVIDER -> ProviderPage(state, model, back)
            page == SetupPage.BROWSER -> BrowserStart(state, model, googleAvailable, onGoogle, onMicrosoft, back)
            page == SetupPage.SIGN_IN || (page == SetupPage.SERVERS && wide && state.form.manual) ->
                SignInPage(state, model, wide, googleAvailable, back)
            page == SetupPage.SERVERS -> ServersPage(state, model, back)
            else -> Pop3RulePage(state, model, back)
        }
    }
}

private fun SetupPage.waits() = when (this) {
    SetupPage.CHECK -> true
    else -> false
}

@Composable
private fun WorkingPage(page: SetupPage, onBack: () -> Unit) {
    SetupScaffold(
        title = null,
        step = page.step(),
        onBack = if (page == SetupPage.CHECK) onBack else null,
    ) {
        Box(Modifier.fillMaxWidth().padding(top = 48.dp), Alignment.Center) { CircularProgressIndicator() }
    }
}
