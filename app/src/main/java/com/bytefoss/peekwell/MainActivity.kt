@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)

package com.bytefoss.peekwell

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

/**
 * Every camera live in a grid, two columns on a TV and one on a phone held upright, plus an Add tile. OK (or a tap)
 * opens a camera full screen; holding it shows the camera's actions.
 */
class MainActivity : ComponentActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContent { CamTheme { Grid() } }
    }
}

@Composable
private fun Grid() {
    val ctx = LocalContext.current
    var cams by remember { mutableStateOf(Cam.loadCameras(ctx)) }
    var alerts by remember { mutableStateOf(Cam.isAlertsOn(ctx)) }
    var overlayOk by remember { mutableStateOf(Settings.canDrawOverlays(ctx)) }
    // what's paused is read again each half minute, so "paused until" goes once the time is up, and after each change
    var pauseCheckedAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            pauseCheckedAt = System.currentTimeMillis()
        }
    }
    val allPausedUntil = remember(pauseCheckedAt) { Cam.getPausedUntil(ctx) }
    // back from the camera's settings or full screen: reload, and (re)start alerts as the settings say
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        cams = Cam.loadCameras(ctx)
        alerts = Cam.isAlertsOn(ctx)
        overlayOk = Settings.canDrawOverlays(ctx)
        pauseCheckedAt = System.currentTimeMillis()
        MotionService.syncService(ctx, false)
    }
    // streams only while the grid is on screen: the camera takes few at once, and full screen needs one
    val started by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val playing = started.isAtLeast(Lifecycle.State.STARTED)

    var lastFocus by rememberSaveable { mutableIntStateOf(0) }
    // A picture that gave up may mean its camera got a new address: discovery looks for it under its stable ID, and
    // the grid asks before using a new address. At most every 5 minutes; the alert service looks too while alerts
    // are on
    val scope = rememberCoroutineScope()
    var lastDiscoveryAt by remember { mutableLongStateOf(0L) }
    fun findMovedCameras() {
        val now = SystemClock.elapsedRealtime()
        if (lastDiscoveryAt != 0L && now - lastDiscoveryAt < 5 * 60_000L) return
        lastDiscoveryAt = now
        scope.launch {
            val isOffered = withContext(Dispatchers.IO) { runCatching { Cam.updateFromDiscovery(ctx) }.getOrDefault(false) }
            if (isOffered) cams = Cam.loadCameras(ctx)
        }
    }
    var isSettingsFocused by remember { mutableStateOf(false) }
    val focus = remember(cams.size) { List(cams.size + 1) { FocusRequester() } }
    // a moving tile keeps focus, so the grid wouldn't scroll to follow it: each move brings it into view itself
    val inView = remember(cams.size) { List(cams.size) { BringIntoViewRequester() } }
    val focusTarget = minOf(lastFocus, focus.size - 1)

    // Hold OK on a camera shows its actions over its own tile: Move lifts the tile so the arrows slide it through the
    // grid, as moving an app on the TV's home screen works (OK keeps the new order, Back puts it back); Edit; Delete,
    // after asking. focusedAction names the focused one in the hint bar
    var menuIndex by remember { mutableStateOf<Int?>(null) }
    var focusedAction by remember { mutableStateOf("") }
    var deleteIndex by remember { mutableStateOf<Int?>(null) }
    var movingIndex by remember { mutableStateOf<Int?>(null) }
    var orderBeforeMove by remember { mutableStateOf<List<Cam>>(emptyList()) }
    fun moveCamera(to: Int) {
        val from = movingIndex ?: return
        if (to !in cams.indices || to == from) return
        cams = cams.toMutableList().apply { add(to, removeAt(from)) }
        movingIndex = to
        lastFocus = to
    }
    fun finishMove(isKept: Boolean) {
        val moved = cams[movingIndex ?: return]
        if (isKept) Cam.saveCameras(ctx, cams) else cams = orderBeforeMove.toMutableList()
        lastFocus = cams.indexOf(moved)
        movingIndex = null
    }
    BackHandler(enabled = movingIndex != null) { finishMove(isKept = false) }
    val isTv = isTv()
    val columns = if (isCompactWidth()) 1 else 2
    LaunchedEffect(movingIndex, cams) {
        val moving = movingIndex ?: return@LaunchedEffect
        runCatching { focus[moving].requestFocus() }
        withFrameNanos { } // laid out in its new place first
        runCatching { inView[moving].bringIntoView() }
    }
    fun closeActions() {
        val i = menuIndex ?: return
        menuIndex = null
        runCatching { focus[i].requestFocus() } // back to the tile, rather than lost with the buttons
    }
    // a phone's back gesture, when the actions' buttons don't have focus to take it as a key
    BackHandler(enabled = menuIndex != null) { closeActions() }
    deleteIndex?.let { i ->
        ConfirmDialog(
            "Delete ${cams[i].name}?", "Its live view, alerts and login are removed from this TV", "Delete",
            onConfirm = {
                cams = cams.toMutableList().apply { removeAt(i) }
                Cam.saveCameras(ctx, cams)
                MotionService.syncService(ctx, true)
                lastFocus = minOf(i, cams.size) // the camera after it, or Add camera
                deleteIndex = null
            },
            onDismiss = { deleteIndex = null },
        )
    }
    // A camera discovery found at a new address: the user says whether it's really theirs, since any device on the
    // network can answer with a camera's ID, and the camera's login would go to it. Accepting checks again first
    var isCheckingMove by remember { mutableStateOf(false) }
    val movedIndex = cams.indexOfFirst { it.movedTo.isNotEmpty() }
    if (movedIndex >= 0 && !isCheckingMove && deleteIndex == null && menuIndex == null && movingIndex == null) {
        val moved = cams[movedIndex]
        MoveDialog(
            moved.name, moved.host.substringBefore(':'), moved.movedTo.substringBefore(':'),
            onAccept = {
                isCheckingMove = true
                scope.launch {
                    val isMoved = withContext(Dispatchers.IO) { runCatching { Cam.acceptMove(ctx, moved.deviceId) }.getOrDefault(false) }
                    cams = Cam.loadCameras(ctx)
                    if (isMoved) MotionService.syncService(ctx, true)
                    isCheckingMove = false
                }
            },
            onSetAside = { isDeclined ->
                Cam.setAsideMove(ctx, moved.deviceId, isDeclined)
                cams = Cam.loadCameras(ctx)
                MotionService.syncService(ctx, false) // its notification stops asking
            },
        )
    }
    // after a delete the tiles shift: focus goes back to the one now in that place
    LaunchedEffect(cams.size) { runCatching { focus[minOf(lastFocus, focus.size - 1)].requestFocus() } }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).pagePadding(horizontal = 80.dp, vertical = 0.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = if (isCompactWidth()) 8.dp else 40.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.logo), "Peekwell", Modifier.height(44.dp))
            Spacer(Modifier.weight(1f))
            // the settings for every camera; Up from the top row of tiles reaches it
            FilledTonalButton(
                onClick = { ctx.startActivity(Intent(ctx, SettingsActivity::class.java)) },
                modifier = Modifier.focusProperties { canFocus = movingIndex == null && menuIndex == null }
                    .focusIndicator(CircleShape).onFocusChanged { isSettingsFocused = it.hasFocus },
                shapes = ButtonDefaults.shapes(),
            ) {
                Icon(painterResource(R.drawable.ic_settings), null, Modifier.size(ButtonDefaults.IconSize))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text("Settings")
            }
        }
        // blank (but still a line tall, so the header doesn't jump) until there's a camera to count
        var sub = when (cams.size) { 0 -> ""; 1 -> "1 camera"; else -> "${cams.size} cameras" }
        if (cams.isNotEmpty()) sub += when {
            !alerts -> " · Motion alerts off"
            allPausedUntil > 0 -> " · Motion alerts paused until " + DateFormat.getTimeFormat(ctx).format(Date(allPausedUntil))
            else -> " · Motion alerts on"
        }
        if (alerts && cams.isNotEmpty() && !overlayOk) sub += " · Allow Display over other apps for pop-ups"
        Text(
            sub, Modifier.padding(top = 4.dp, bottom = 4.dp),
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (cams.isEmpty()) {
            // nothing to watch yet: one clear way to start, focused
            val addFocus = remember { FocusRequester() }
            LaunchedEffect(playing) { if (playing) runCatching { addFocus.requestFocus() } }
            Column(
                Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("Welcome to Peekwell", style = MaterialTheme.typography.headlineMediumEmphasized,
                    color = MaterialTheme.colorScheme.onSurface)
                Text(
                    "Find an ONVIF camera on your network, sign in and watch it live here",
                    Modifier.padding(top = 8.dp).widthIn(max = 560.dp), style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                )
                Button(
                    onClick = { ctx.startActivity(Intent(ctx, SetupActivity::class.java)) },
                    modifier = Modifier.padding(top = 24.dp).focusRequester(addFocus).focusIndicator(CircleShape)
                        .onFocusChanged { if (it.hasFocus) lastFocus = cams.size },
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Icon(painterResource(R.drawable.ic_add), null, Modifier.size(ButtonDefaults.IconSize))
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text("Add camera")
                }
            }
        } else {
            val spacing = if (columns == 1) 16.dp else 32.dp
            LazyVerticalGrid(
                GridCells.Fixed(columns),
                Modifier.weight(1f).onPreviewKeyEvent { keyEvent ->
                    val moving = movingIndex ?: return@onPreviewKeyEvent false
                    val isDown = keyEvent.type == KeyEventType.KeyDown
                    when (keyEvent.key) {
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> if (!isDown) finishMove(isKept = true)
                        Key.DirectionLeft -> if (isDown && moving % columns > 0) moveCamera(moving - 1)
                        Key.DirectionRight -> if (isDown && moving % columns < columns - 1) moveCamera(moving + 1)
                        Key.DirectionUp -> if (isDown) moveCamera(moving - columns)
                        Key.DirectionDown -> if (isDown) moveCamera(moving + columns)
                        else -> return@onPreviewKeyEvent false
                    }
                    true
                },
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalArrangement = Arrangement.spacedBy(spacing),
                // room for the focused tile to grow and for its ring: the grid clips what's drawn above and below it
                contentPadding = if (columns == 1) PaddingValues(bottom = 16.dp, top = 12.dp) else PaddingValues(bottom = 48.dp, top = 24.dp),
            ) {
                itemsIndexed(cams, key = { _, c -> System.identityHashCode(c) }) { i, cam ->
                    // the tile to focus claims it once it's laid out: on opening, and on coming back from a camera
                    LaunchedEffect(playing) { if (playing && i == focusTarget) runCatching { focus[i].requestFocus() } }
                    // a picture that gave up: OK tries it again here rather than opening full screen
                    var isVideoFailed by remember(playing) { mutableStateOf(false) }
                    var retryRequest by remember { mutableIntStateOf(0) }
                    // while one camera is moving or showing its actions, the others are dimmed and out of reach
                    val busyIndex = movingIndex ?: menuIndex
                    Tile(
                        // tiles slide to their new places when one is moved, and close the gap when one is deleted
                        Modifier.animateItem(placementSpec = MaterialTheme.motionScheme.defaultSpatialSpec())
                            .bringIntoViewRequester(inView[i])
                            .focusRequester(focus[i]).focusProperties { canFocus = busyIndex == null || busyIndex == i }
                            .onFocusChanged { if (it.hasFocus) lastFocus = i },
                        onClick = {
                            val moving = movingIndex
                            when {
                                menuIndex != null -> closeActions() // a tap off the open actions closes them
                                // moving by touch: a tap puts the moving camera in the tapped one's place
                                moving != null -> {
                                    moveCamera(i)
                                    finishMove(isKept = true)
                                }
                                isVideoFailed -> retryRequest++
                                else -> ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra("i", i))
                            }
                        },
                        onLongClick = { menuIndex = i },
                        isLifted = movingIndex == i, isDimmed = busyIndex != null && busyIndex != i,
                    ) {
                        var isLive by remember { mutableStateOf(false) }
                        if (playing) {
                            LiveVideo(
                                cam, hd = false, Modifier.fillMaxSize(), onPlaying = { isLive = it },
                                retryRequest = retryRequest,
                            onFailed = { isFailed ->
                                isVideoFailed = isFailed
                                if (isFailed) findMovedCameras()
                            },
                                failedAction = {
                                    Text(
                                        "Press OK to try again", style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                },
                            )
                        }
                        StatusLabel(
                            cam.name, if (isLive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            Modifier.align(Alignment.BottomStart).padding(14.dp),
                        )
                        // alerts that are on but not working say so, rather than staying quiet; not while the video has
                        // failed too, whose message says much the same and would run into this label
                        val alertProblem = if (alerts) MotionService.alertProblems[cam.host] else null
                        // read again after each change: the tile keeps the same camera object
                        val isPaused = remember(pauseCheckedAt, cam) { cam.isPaused }
                        // a paused camera says so; why its alerts don't work shows again once it's resumed
                        androidx.compose.animation.AnimatedVisibility(
                            alerts && isPaused, Modifier.align(Alignment.TopEnd).padding(14.dp),
                            enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                            exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
                        ) {
                            StatusLabel("Alerts paused", MaterialTheme.colorScheme.outline, isSmall = true)
                        }
                        var shownProblem by remember { mutableStateOf("") } // kept while it fades out
                        LaunchedEffect(alertProblem) { if (alertProblem != null) shownProblem = alertProblem }
                        // named in full: the grid's Column scope would otherwise pick its Column-only version
                        androidx.compose.animation.AnimatedVisibility(
                            alertProblem != null && !isPaused && !isVideoFailed, Modifier.align(Alignment.TopEnd).padding(14.dp),
                            enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                            exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
                        ) {
                            StatusLabel(
                                shownProblem,
                                if (shownProblem == Watcher.STARTING) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.error,
                                isSmall = true,
                            )
                        }
                        androidx.compose.animation.AnimatedVisibility(
                            menuIndex == i, Modifier.matchParentSize(),
                            enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                            exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
                        ) {
                            Box(Modifier.fillMaxSize()) {
                                TileActions(
                                    isShown = menuIndex == i, isSmall = columns == 1 && !isTv, onFocusAction = { focusedAction = it }, onClose = ::closeActions,
                                    onMove = {
                                        menuIndex = null
                                        orderBeforeMove = cams.toList()
                                        movingIndex = i
                                    },
                                    onEdit = {
                                        menuIndex = null
                                        ctx.startActivity(Intent(ctx, SetupActivity::class.java).putExtra("i", i))
                                    },
                                    isPaused = isPaused,
                                    onPause = {
                                        closeActions()
                                        cam.isPaused = !cam.isPaused
                                        Cam.saveCameras(ctx, cams)
                                        pauseCheckedAt = System.currentTimeMillis()
                                    },
                                    onDelete = {
                                        closeActions()
                                        deleteIndex = i
                                    },
                                )
                            }
                        }
                    }
                }
                item {
                    LaunchedEffect(playing) { if (playing && cams.size == focusTarget) runCatching { focus[cams.size].requestFocus() } }
                    val isBusy = movingIndex != null || menuIndex != null
                    Tile(
                        Modifier.animateItem(placementSpec = MaterialTheme.motionScheme.defaultSpatialSpec())
                            .focusRequester(focus[cams.size]).focusProperties { canFocus = !isBusy }
                            .onFocusChanged { if (it.hasFocus) lastFocus = cams.size },
                        onClick = {
                            when {
                                menuIndex != null -> closeActions()
                                movingIndex == null -> ctx.startActivity(Intent(ctx, SetupActivity::class.java))
                            }
                        }, isOutlined = true,
                        isDimmed = isBusy,
                    ) {
                        Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically) {
                            Icon(painterResource(R.drawable.ic_add), null, Modifier.size(32.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                "Add camera", Modifier.padding(start = 12.dp),
                                style = MaterialTheme.typography.headlineSmallEmphasized,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
        // What the remote's buttons do on the focused item, as TV apps show it: at the bottom, off the picture. A phone
        // has no remote: only what a move needs, said for a finger
        val keyHints = when {
            !isTv -> if (movingIndex != null) listOf("Tap" to "Where it goes", "Back" to "Cancel") else emptyList()
            movingIndex != null -> listOf("◀ ▶ ▲ ▼" to "Move", "OK" to "Done", "Back" to "Cancel")
            menuIndex != null -> listOf("◀ ▶" to "Choose", "OK" to focusedAction, "Back" to "Close")
            isSettingsFocused -> listOf("OK" to "Open settings")
            lastFocus < cams.size -> listOf("OK" to "Full screen", "Hold OK" to "Move, edit, pause or delete")
            else -> listOf("OK" to "Add a camera")
        }
        val motion = MaterialTheme.motionScheme
        AnimatedContent(
            keyHints, Modifier.padding(top = if (keyHints.isEmpty()) 0.dp else 8.dp, bottom = if (isTv) 27.dp else 0.dp), // 27 dp: inside the TV's safe area
            transitionSpec = { fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec()) },
        ) { hints ->
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                for ((key, action) in hints) KeyHint(key, action)
            }
        }
    }
}

/**
 * A 16:9 Material card with the focus indicator, a little larger while focused, as TV launchers do, so it reads from
 * across the room. OK clicks; holding OK long-clicks (Card's own onClick has no long click, so the card takes clicks
 * from combinedClickable). isOutlined for an action, like Add camera, rather than a camera. isLifted while it's being
 * moved, isDimmed while another tile is.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Tile(
    modifier: Modifier, onClick: () -> Unit, onLongClick: (() -> Unit)? = null, isOutlined: Boolean = false,
    isLifted: Boolean = false, isDimmed: Boolean = false, content: @Composable BoxScope.() -> Unit,
) {
    val shape = MaterialTheme.shapes.extraLarge
    var isFocused by remember { mutableStateOf(false) }
    // a phone's tiles span the screen and are tapped, not focused: only the one being moved grows, a little
    val isTv = isTv()
    val scale by animateFloatAsState(
        when {
            isLifted -> if (isTv) 1.1f else 1.03f
            isFocused && isTv -> 1.05f
            else -> 1f
        },
        MaterialTheme.motionScheme.defaultSpatialSpec(),
    )
    val alpha by animateFloatAsState(if (isDimmed) 0.4f else 1f, MaterialTheme.motionScheme.defaultEffectsSpec())
    val cardModifier = modifier.onFocusChanged { isFocused = it.hasFocus }
        .graphicsLayer { scaleX = scale; scaleY = scale; this.alpha = alpha }
        .then(if (isTv) Modifier.focusIndicator(shape) else Modifier).fillMaxWidth().aspectRatio(16f / 9f).clip(shape)
        .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    // an action reads as an outline, not as another picture
    if (isOutlined) OutlinedCard(cardModifier, shape = shape) { Box(Modifier.fillMaxSize(), content = content) }
    else ElevatedCard(cardModifier, shape = shape) { Box(Modifier.fillMaxSize(), content = content) }
}

/**
 * A camera's actions over its own tile, shown by holding OK on it: Move, Edit and Delete as icon buttons on a dimmed
 * picture. Focus stays on them until one is chosen or Back closes them. The hold goes on sending OK until it's
 * released, which would press the first button, so OK only counts once it's pressed afresh here.
 */
@Composable
private fun BoxScope.TileActions(
    isShown: Boolean, isSmall: Boolean, onFocusAction: (String) -> Unit, onClose: () -> Unit, onMove: () -> Unit, onEdit: () -> Unit, isPaused: Boolean,
    onPause: () -> Unit, onDelete: () -> Unit,
) {
    var isOkPressedHere by remember { mutableStateOf(false) }
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
    Box(Modifier.matchParentSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f)))
    val actions = listOf(
        Triple("Move", R.drawable.ic_move, onMove), Triple("Edit", R.drawable.ic_edit, onEdit),
        if (isPaused) Triple("Resume alerts", R.drawable.ic_alerts, onPause)
        else Triple("Pause alerts", R.drawable.ic_alerts_off, onPause),
        Triple("Delete", R.drawable.ic_delete, onDelete),
    )
    Row(
        Modifier.align(Alignment.Center).onPreviewKeyEvent { keyEvent ->
            // fading out after a choice: no second choice (Move lifts the tile, and the grid above takes its arrows first)
            if (!isShown) return@onPreviewKeyEvent true
            // Back closes them here: left to Compose, the first Back would only take focus off the buttons
            if (keyEvent.key == Key.Back) {
                if (keyEvent.type == KeyEventType.KeyUp) onClose()
                return@onPreviewKeyEvent true
            }
            val isOk = keyEvent.key == Key.DirectionCenter || keyEvent.key == Key.Enter || keyEvent.key == Key.NumPadEnter
            if (!isOk) return@onPreviewKeyEvent false
            // a button would take the hold's repeated presses as a press and click on its release, so every OK is
            // swallowed until a fresh press (repeat count 0) made here
            if (keyEvent.type == KeyEventType.KeyDown && keyEvent.nativeKeyEvent.repeatCount == 0) isOkPressedHere = true
            !isOkPressedHere
        },
        horizontalArrangement = Arrangement.spacedBy(if (isSmall) 12.dp else 16.dp),
    ) {
        actions.forEachIndexed { k, (label, icon, onClick) ->
            val isDelete = label == "Delete"
            // each button grows in a beat after the one before it, left to right
            val appearProgress = remember { Animatable(0f) }
            val appearSpec = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
            LaunchedEffect(Unit) {
                delay(40L * k)
                appearProgress.animateTo(1f, appearSpec)
            }
            FilledTonalIconButton(
                onClick = onClick,
                modifier = (if (k == 0) Modifier.focusRequester(firstFocus) else Modifier).size(if (isSmall) 56.dp else 72.dp)
                    .graphicsLayer {
                        scaleX = 0.6f + 0.4f * appearProgress.value
                        scaleY = scaleX
                        alpha = appearProgress.value.coerceIn(0f, 1f)
                    }
                    .focusProperties {
                        up = FocusRequester.Cancel
                        down = FocusRequester.Cancel
                        if (k == 0) left = FocusRequester.Cancel
                        if (k == actions.lastIndex) right = FocusRequester.Cancel
                    }
                    .onFocusChanged { if (it.isFocused) onFocusAction(label) }.focusIndicator(CircleShape),
                colors = if (isDelete) IconButtonDefaults.filledTonalIconButtonColors(contentColor = MaterialTheme.colorScheme.error)
                else IconButtonDefaults.filledTonalIconButtonColors(),
            ) { Icon(painterResource(icon), label, Modifier.size(if (isSmall) 26.dp else 32.dp)) }
        }
    }
}

/**
 * Asks whether a camera that stopped answering at oldIp is the device now answering with its ID at newIp. Use checks
 * again and moves it; Not now (or Back) asks again on a later discovery; Not this camera stops offering newIp.
 */
@Composable
private fun MoveDialog(name: String, oldIp: String, newIp: String, onAccept: () -> Unit, onSetAside: (isDeclined: Boolean) -> Unit) {
    val laterFocus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = { onSetAside(false) },
        title = { Text("Has $name moved to $newIp?") },
        text = {
            Text("$name isn't answering at $oldIp, and a device at $newIp says it's the same camera. Only use it if " +
                    "your router lists this camera at $newIp: its login is sent there.")
        },
        confirmButton = {
            TextButton(
                onClick = onAccept, modifier = Modifier.focusIndicator(CircleShape),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Use $newIp") }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { onSetAside(true) }, modifier = Modifier.focusIndicator(CircleShape)) {
                    Text("Not this camera")
                }
                FilledTonalButton(
                    onClick = { onSetAside(false) }, modifier = Modifier.focusRequester(laterFocus).focusIndicator(CircleShape),
                ) { Text("Not now") }
            }
        },
    )
    LaunchedEffect(Unit) { runCatching { laterFocus.requestFocus() } }
}
