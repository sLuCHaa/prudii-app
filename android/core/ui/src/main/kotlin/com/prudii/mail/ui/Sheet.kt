package com.prudii.mail.ui

import android.os.Build
import android.view.View
import android.view.WindowInsetsController
import androidx.annotation.DrawableRes
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** So long what was chosen is seen before the choices close. */
private const val CHOSEN_MILLIS = 150L

/** Pixels in a second from which on the sheet goes on by itself when let go. */
private const val FLING = 1200f

private val MenuWidth = 300.dp

private val MenuShape = RoundedCornerShape(18.dp)

/** Room around the menu for its shadow, which its window would cut off otherwise. */
private val ShadowRoom = 24.dp

/** Lies over the page: comes with `room`, goes with `fast`; with reduced motion it only fades. */
private class Layer(private val scope: CoroutineScope, private val still: Boolean, private val onClosed: () -> Unit) {
    private val way = Animatable(0f)
    private var leaving: Job? = null

    /** 0: away, 1: there. */
    val part: Float get() = way.value.coerceIn(0f, 1f)

    /** How much of its size and way is still to come. */
    val rest: Float get() = if (still) 0f else 1f - part
    val alpha: Float get() = if (still) part else 1f

    suspend fun come() {
        way.animateTo(1f, if (still) tween(FADE_MILLIS) else PrudiiMotion.room(.001f))
    }

    /** With [after] what was chosen is seen for a moment; another choice in this time starts it anew. */
    fun leave(after: Long = 0L) {
        leaving?.cancel()
        leaving = scope.launch {
            delay(after)
            way.animateTo(0f, if (still) tween(FADE_MILLIS) else PrudiiMotion.fast(.001f))
            onClosed()
        }
    }
}

@Composable
private fun rememberLayer(onClosed: () -> Unit): Layer {
    val scope = rememberCoroutineScope()
    val closed by rememberUpdatedState(onClosed)
    val still = LocalReducedMotion.current
    val layer = remember(scope, still) { Layer(scope, still) { closed() } }
    LaunchedEffect(layer) { layer.come() }
    return layer
}

/**
 * A row with one of several things as its value; all of them are in a sheet, or in a menu where there is room. It closes shortly
 * after the choice, and the row has the focus again. [text] is the title of what is chosen if not given.
 */
@Composable
fun <T> RowCardScope.PickRow(
    title: String,
    options: List<Option<T>>,
    selected: T,
    text: String? = options.firstOrNull { it.value == selected }?.title,
    @DrawableRes icon: Int? = null,
    leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    onSelect: (T) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    var wasOpen by remember { mutableStateOf(false) }
    val row = remember { FocusRequester() }
    LaunchedEffect(open) {
        if (open) wasOpen = true else if (wasOpen) row.requestFocus()
    }
    Box(Modifier.layoutId(leadOf(icon, leading))) {
        RowBody(
            title, text, icon, leading, null, false, enabled,
            Modifier.focusRequester(row).clickable(enabled, role = Role.DropdownList) { open = true },
        ) { UnfoldCaret(open) }
        if (open) {
            val onClosed = { open = false }
            if (LocalConfiguration.current.screenWidthDp >= WIDE_DP) PickMenu(title, options, selected, onSelect, onClosed)
            else PickSheet(title, options, selected, onSelect, onClosed)
        }
    }
}

/** The window of the sheet only carries it: the ground behind it and its way are drawn here. */
@Composable
private fun PlainWindow(dark: Boolean) {
    val view = LocalView.current
    SideEffect {
        val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        window.setDimAmount(0f)
        window.setWindowAnimations(0)
        // The sheet reaches below the buttons of the system, which have to be dark on a light one.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val light = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(if (dark) 0 else light, light)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.run {
                val light = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                systemUiVisibility = if (dark) systemUiVisibility and light.inv() else systemUiVisibility or light
            }
        }
    }
}

@Composable
private fun <T> PickSheet(title: String, options: List<Option<T>>, selected: T, onSelect: (T) -> Unit, onClosed: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val layer = rememberLayer(onClosed)
    val scope = rememberCoroutineScope()
    val pulled = remember { Animatable(0f) }
    var height by remember { mutableIntStateOf(0) }
    Dialog({ layer.leave() }, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        PlainWindow(scheme.isDark)
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Box(
                Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = .42f * layer.part) }
                    .pointerInput(layer) { detectTapGestures { layer.leave() } },
            )
            Column(
                Modifier.widthIn(max = 640.dp).fillMaxWidth().heightIn(max = maxHeight * .86f)
                    .onSizeChanged { height = it.height }
                    .graphicsLayer {
                        alpha = layer.alpha
                        translationY = layer.rest * size.height + pulled.value
                    }
                    .background(LocalMailColors.current.menu, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                    .pointerInput(Unit) { detectTapGestures {} } // not through to the ground
                    .semantics { paneTitle = title }
                    .navigationBarsPadding(),
            ) {
                Column(
                    Modifier.fillMaxWidth().draggable(
                        rememberDraggableState { by -> scope.launch { pulled.snapTo((pulled.value + by).coerceAtLeast(0f)) } },
                        Orientation.Vertical,
                        onDragStopped = { speed ->
                            if (pulled.value > height / 4f || speed > FLING) layer.leave() else pulled.animateTo(0f, PrudiiMotion.fast(1f))
                        },
                    ),
                ) {
                    Box(
                        Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp, bottom = 12.dp).size(34.dp, 4.dp)
                            .background(scheme.onSurface.copy(alpha = .25f), CircleShape),
                    )
                    Text(
                        title, Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 8.dp).semantics { heading() },
                        color = scheme.onSurface,
                        style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp, lineHeight = 25.sp),
                    )
                }
                Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 8.dp, end = 8.dp, bottom = 16.dp)) {
                    PickOptions(options, selected, MaterialTheme.shapes.medium, 54.dp) {
                        onSelect(it)
                        layer.leave(CHOSEN_MILLIS)
                    }
                }
            }
        }
    }
}

/** Below the end of the row, or above it where there is no room below. */
private class AtTheEnd(private val room: Int, private val aside: Int, private val onPlace: (above: Boolean) -> Unit) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val above = anchorBounds.bottom + popupContentSize.height - 2 * room > windowSize.height && anchorBounds.top > windowSize.height - anchorBounds.bottom
        onPlace(above)
        val x = if (layoutDirection == LayoutDirection.Rtl) anchorBounds.left + aside - room
        else anchorBounds.right - aside - popupContentSize.width + room
        val y = if (above) anchorBounds.top - popupContentSize.height + room else anchorBounds.bottom - room
        return IntOffset(x, y)
    }
}

@Composable
private fun <T> PickMenu(title: String, options: List<Option<T>>, selected: T, onSelect: (T) -> Unit, onClosed: () -> Unit) {
    val layer = rememberLayer(onClosed)
    val scheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var above by remember { mutableStateOf(false) }
    val place = remember(density) { with(density) { AtTheEnd(ShadowRoom.roundToPx(), 8.dp.roundToPx()) { above = it } } }
    Popup(place, { layer.leave() }, PopupProperties(focusable = true)) {
        Column(
            Modifier.padding(ShadowRoom)
                .graphicsLayer {
                    alpha = layer.part
                    scaleX = 1f - .1f * layer.rest
                    scaleY = scaleX
                    transformOrigin = TransformOrigin(if (rtl) 0f else 1f, if (above) 1f else 0f)
                }
                .shadow(if (scheme.isDark) 0.dp else 12.dp, MenuShape)
                .background(LocalMailColors.current.menu, MenuShape)
                .then(if (scheme.isDark) Modifier.border(1.dp, scheme.outlineVariant, MenuShape) else Modifier)
                .width(MenuWidth).heightIn(max = 420.dp)
                .semantics { paneTitle = title }
                .verticalScroll(rememberScrollState()).padding(6.dp),
        ) {
            PickOptions(options, selected, MaterialTheme.shapes.small, 48.dp) {
                onSelect(it)
                layer.leave(CHOSEN_MILLIS)
            }
        }
    }
}

@Composable
private fun <T> PickOptions(options: List<Option<T>>, selected: T, shape: Shape, minHeight: Dp, onPick: (T) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.selectableGroup()) {
        for (option in options) {
            val on = option.value == selected
            RowBody(
                option.title, option.text, option.icon, null, null, on, true,
                Modifier.clip(shape)
                    .background(if (on) scheme.primaryContainer else Color.Transparent)
                    .selectable(on, role = Role.RadioButton) { onPick(option.value) },
                font = option.font, minHeight = minHeight, tag = option.tag,
            ) { Check(on, scheme.onPrimaryContainer, Modifier.size(20.dp)) }
        }
    }
}
