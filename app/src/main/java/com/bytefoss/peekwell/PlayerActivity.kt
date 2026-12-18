@file:OptIn(ExperimentalMaterial3ExpressiveApi::class)

package com.bytefoss.peekwell

import android.os.Bundle
import android.os.SystemClock
import java.util.Locale
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.delay

/**
 * One camera full screen with sound. OK pauses, Left/Right switches camera, Up zooms in, Back returns to the grid.
 * Zoomed in, the arrows move round the picture, OK zooms in further and Back shows the whole picture again. On a
 * phone, pinch or double-tap zooms and dragging moves.
 */
class PlayerActivity : ComponentActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val cams = Cam.loadCameras(this)
        val start = intent.getIntExtra("i", 0)
        if (start >= cams.size) {
            finish()
            return
        }
        setContent { CamTheme { Player(cams, start) } }
    }
}

@Composable
private fun Player(cams: List<Cam>, start: Int) {
    var index by rememberSaveable { mutableIntStateOf(start) }
    val cam = cams[index]
    // the stream plays only while the screen is started, as the grid's does
    val started by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    // OK and the remote's play/pause keys pause and resume, as TV players do; switching camera plays the new one
    var isPaused by remember(index) { mutableStateOf(false) }
    // the screen stays on while the picture plays, and may go to the screensaver while it's paused
    val view = LocalView.current
    DisposableEffect(isPaused) {
        view.keepScreenOn = !isPaused
        onDispose { view.keepScreenOn = false }
    }
    // the name and what the keys do show for 3 seconds, then fade out: on opening, on switching camera, and on
    // OK; while paused they stay
    val label = remember { Animatable(1f) }
    var labelRequest by remember { mutableIntStateOf(0) } // a tap or a zoom shows them again
    LaunchedEffect(index, isPaused, labelRequest) {
        label.snapTo(1f)
        if (isPaused) return@LaunchedEffect
        delay(3000)
        label.animateTo(0f, tween(500))
    }
    // a picture that gave up offers Try again, focused so OK presses it; once it's gone, focus returns here so
    // Left/Right keep switching camera. There's nothing to zoom meanwhile
    var isVideoFailed by remember(index) { mutableStateOf(false) }
    // Zoom: how much larger than the whole picture (1 to MAX_ZOOM), and where it looks, from -1 (the left or top
    // edge) to 1 (the right or bottom edge) of what can be moved to. Each camera opens showing it all
    var zoom by remember(index) { mutableFloatStateOf(1f) }
    var pan by remember(index) { mutableStateOf(Offset.Zero) }
    val isZoomed = zoom > 1.01f
    fun zoomTo(newZoom: Float) {
        if (isVideoFailed && newZoom > 1f) return
        val before = zoom
        zoom = newZoom.coerceIn(1f, MAX_ZOOM)
        if (kotlin.math.abs(zoom - before) > 0.01f) labelRequest++ // the label says how far it's zoomed
        if (zoom <= 1.01f) pan = Offset.Zero
    }
    // the fitted picture's size in pixels, as last drawn: a drag moves it by as much as the finger
    val pictureSize = remember { FloatArray(2) }
    fun panBy(dx: Float, dy: Float) {
        pan = Offset((pan.x + dx).coerceIn(-1f, 1f), (pan.y + dy).coerceIn(-1f, 1f))
    }
    LaunchedEffect(isVideoFailed) { if (isVideoFailed) zoomTo(1f) }
    // ▲ held down: it zoomed in on its first press, and its repeats until it's let go mustn't pan
    val isZoomKeyHeld = remember { BooleanArray(1) }
    // Back while zoomed in shows the whole picture again, rather than leaving
    BackHandler(enabled = isZoomed) { zoomTo(1f) }
    val isTv = isTv()
    Box(
        Modifier.fillMaxSize().background(Color.Black) // TV players show black round a video that doesn't fill the screen
            .focusRequester(focus).focusable()
            .onKeyEvent { keyEvent ->
                val isDown = keyEvent.type == KeyEventType.KeyDown
                val isOk = keyEvent.key == Key.DirectionCenter || keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter
                if (keyEvent.key == Key.DirectionUp && isZoomKeyHeld[0]) {
                    if (keyEvent.type == KeyEventType.KeyUp) isZoomKeyHeld[0] = false
                    return@onKeyEvent true
                }
                if (isZoomed) {
                    // zoomed in: the arrows move round the picture, a quarter of the way at a time, and OK zooms in
                    val panStep = 0.25f
                    when {
                        isOk -> { if (keyEvent.type == KeyEventType.KeyUp) zoomTo(nextZoom(zoom)); return@onKeyEvent true }
                        keyEvent.key == Key.DirectionLeft -> { if (isDown) panBy(-panStep, 0f); return@onKeyEvent true }
                        keyEvent.key == Key.DirectionRight -> { if (isDown) panBy(panStep, 0f); return@onKeyEvent true }
                        keyEvent.key == Key.DirectionUp -> { if (isDown) panBy(0f, -panStep); return@onKeyEvent true }
                        keyEvent.key == Key.DirectionDown -> { if (isDown) panBy(0f, panStep); return@onKeyEvent true }
                    }
                } else if (keyEvent.key == Key.DirectionUp && !isVideoFailed) {
                    if (isDown && keyEvent.nativeKeyEvent.repeatCount == 0) {
                        zoomTo(nextZoom(zoom))
                        isZoomKeyHeld[0] = true
                    }
                    return@onKeyEvent true
                }
                val pausedAfterKey = when (keyEvent.key) {
                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.MediaPlayPause -> !isPaused
                    Key.MediaPlay -> false
                    Key.MediaPause -> true
                    else -> null
                }
                if (pausedAfterKey != null) {
                    if (keyEvent.type == KeyEventType.KeyUp) isPaused = pausedAfterKey
                    return@onKeyEvent true
                }
                val step = when (keyEvent.key) {
                    Key.DirectionRight -> 1
                    Key.DirectionLeft -> -1
                    else -> 0
                }
                if (step == 0 || cams.size < 2) return@onKeyEvent false
                if (isDown) index = (index + step + cams.size) % cams.size
                true
            }
            // a phone: pinch zooms and a drag moves round the zoomed picture; a double tap zooms in on where it's
            // tapped, or back out; a tap shows the name again
            .pointerInput(index) {
                detectTransformGestures { _, drag, zoomChange, _ ->
                    zoomTo(zoom * zoomChange)
                    if (zoom > 1.01f) { // read afresh: this handler outlives the composition it started in
                        val (width, height) = pictureSize.let { it[0].coerceAtLeast(1f) to it[1].coerceAtLeast(1f) }
                        // the picture moves with the finger: pan is in halves of what lies past the screen's edge
                        panBy(-drag.x / ((zoom - 1f) * width / 2f), -drag.y / ((zoom - 1f) * height / 2f))
                    }
                }
            }
            .pointerInput(index) {
                detectTapGestures(
                    onTap = { labelRequest++ },
                    onDoubleTap = { at ->
                        if (zoom > 1.01f) zoomTo(1f)
                        else {
                            zoomTo(DOUBLE_TAP_ZOOM)
                            // where it was tapped, from the middle of the picture, which is centred on the screen, in
                            // halves of the picture: that spot stays under the finger as it zooms
                            val halfWidth = pictureSize[0].coerceAtLeast(1f) / 2f
                            val halfHeight = pictureSize[1].coerceAtLeast(1f) / 2f
                            if (zoom > 1.01f) pan = Offset(
                                ((at.x - size.width / 2f) / halfWidth).coerceIn(-1f, 1f),
                                ((at.y - size.height / 2f) / halfHeight).coerceIn(-1f, 1f),
                            )
                        }
                    },
                )
            },
    ) {
        if (started.isAtLeast(Lifecycle.State.STARTED)) {
            val t0 = remember(index) { SystemClock.elapsedRealtime() }
            var retryRequest by remember(index) { mutableIntStateOf(0) }
            val retryFocus = remember { FocusRequester() }
            LaunchedEffect(isVideoFailed) { if (!isVideoFailed) runCatching { focus.requestFocus() } }
            LiveVideo(
                cam, hd = true, Modifier.fillMaxSize(), muted = false,
                onFirstFrame = { Log.i("peekwell", "${cam.host}: full screen video in ${SystemClock.elapsedRealtime() - t0} ms") },
                retryRequest = retryRequest, onFailed = { isVideoFailed = it }, isPaused = isPaused,
                // a TextureView, fitted to the video's shape: it stays inside the screen, and it can be zoomed
                isFitted = true,
                videoLayer = {
                    pictureSize[0] = size.width
                    pictureSize[1] = size.height
                    scaleX = zoom
                    scaleY = zoom
                    translationX = -pan.x * (zoom - 1f) * size.width / 2f
                    translationY = -pan.y * (zoom - 1f) * size.height / 2f
                },
                failedAction = {
                    Button(
                        onClick = { retryRequest++ }, shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.focusRequester(retryFocus).focusIndicator(CircleShape),
                    ) { Text("Try again") }
                    LaunchedEffect(Unit) { runCatching { retryFocus.requestFocus() } }
                },
            )
        }
        val name = if (cams.size > 1 && isTv) "‹  ${cam.name}  ·  ${index + 1} of ${cams.size}  ›" else cam.name
        // 1.5×, 2×: written the same in every language here, as the step labels are
        val zoomText = if (isZoomed) "  ·  " + String.format(Locale.ROOT, "%.1f", zoom).removeSuffix(".0") + "×" else ""
        // inside the TV's safe area; clear of a phone's status and navigation bars
        val edge = Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
        StatusLabel(
            (if (isPaused) "$name  ·  Paused" else name) + zoomText,
            if (isPaused) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary,
            Modifier.align(Alignment.TopStart).then(edge).padding(if (isTv) 48.dp else 16.dp).alpha(label.value),
        )
        // straight on the video; KeyHint's shadow keeps it readable on a bright picture
        Row(
            Modifier.align(Alignment.BottomStart).then(edge)
                .padding(start = if (isTv) 48.dp else 16.dp, bottom = if (isTv) 27.dp else 16.dp).alpha(label.value),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            when {
                !isTv -> if (!isVideoFailed) KeyHint(if (isZoomed) "Double-tap" else "Pinch", if (isZoomed) "Whole picture" else "Zoom")
                isZoomed && !isVideoFailed -> {
                    KeyHint("◀ ▶ ▲ ▼", "Look around")
                    if (zoom < MAX_ZOOM) KeyHint("OK", "Zoom in")
                    KeyHint("Back", "Whole picture")
                }
                else -> {
                    KeyHint("OK", if (isPaused) "Play" else "Pause")
                    if (!isVideoFailed) KeyHint("▲", "Zoom")
                    if (cams.size > 1) KeyHint("◀ ▶", "Switch camera")
                    KeyHint("Back", "Cameras")
                }
            }
        }
    }
}

private const val MAX_ZOOM = 4f
private const val DOUBLE_TAP_ZOOM = 2.5f

/** The next zoom step from the remote: 1.5×, 2×, 3×, then 4×, where it stays. */
private fun nextZoom(zoom: Float): Float = listOf(1.5f, 2f, 3f, MAX_ZOOM).firstOrNull { it > zoom + 0.01f } ?: MAX_ZOOM
