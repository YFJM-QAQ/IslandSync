package com.yfjm.islandsync.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.animation.DecelerateInterpolator
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import com.yfjm.islandsync.core.LyricDoc
import com.yfjm.islandsync.core.LyricStore
import com.yfjm.islandsync.core.Lyrics
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yfjm.islandsync.SyncHub
import com.yfjm.islandsync.core.MediaContent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * 连接页顶部的胶囊：和悬浮胶囊共用 CapsuleState 和切换逻辑。
 * 左右滑换岛、上下滑换设备；悬浮窗滑动时这里也会同步。
 */
@Composable
fun IslandCapsulePreview(modifier: Modifier = Modifier) {
    val context = LocalContext.current

    // 悬浮胶囊会自己刷新；预览页也每秒刷新一次，跟上报的进度/在线设备保持同步
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            tick++
        }
    }

    val remoteObjects = SyncHub.store.objects.filter { it.originDeviceId != SyncHub.myModel }
    LaunchedEffect(remoteObjects) { CapsuleState.render(remoteObjects) }

    var capsuleThemeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        val listener: () -> Unit = { capsuleThemeTick++ }
        CapsuleThemeStore.addListener(listener)
        onDispose { CapsuleThemeStore.removeListener(listener) }
    }
    val capsuleTheme = remember(capsuleThemeTick) { CapsuleThemeStore.current(context) }
    val backgroundImage = remember(
        capsuleTheme.id,
        capsuleTheme.dirPath,
        capsuleTheme.backgroundImage,
    ) {
        CapsuleThemeStore.loadBitmap(context, capsuleTheme, capsuleTheme.backgroundImage)?.asImageBitmap()
    }
    val prevImage = remember(capsuleTheme.id, capsuleTheme.dirPath, capsuleTheme.prev) {
        CapsuleThemeStore.loadBitmap(context, capsuleTheme, capsuleTheme.prev)?.asImageBitmap()
    }
    val playImage = remember(capsuleTheme.id, capsuleTheme.dirPath, capsuleTheme.play) {
        CapsuleThemeStore.loadBitmap(context, capsuleTheme, capsuleTheme.play)?.asImageBitmap()
    }
    val pauseImage = remember(capsuleTheme.id, capsuleTheme.dirPath, capsuleTheme.pause) {
        CapsuleThemeStore.loadBitmap(context, capsuleTheme, capsuleTheme.pause)?.asImageBitmap()
    }
    val nextImage = remember(capsuleTheme.id, capsuleTheme.dirPath, capsuleTheme.next) {
        CapsuleThemeStore.loadBitmap(context, capsuleTheme, capsuleTheme.next)?.asImageBitmap()
    }
    val primary = Color(capsuleTheme.text)
    val secondary = primary.copy(alpha = primary.alpha * 0.7f)
    val muted = primary.copy(alpha = primary.alpha * 0.55f)
    val control = primary.copy(alpha = primary.alpha * 0.16f)
    val track = primary.copy(alpha = primary.alpha * 0.12f)

    val state = CapsuleState.state
    val island = state.currentIsland
    val media = remember(island?.content) { island?.content?.let { MediaContent.decode(it) } }
    val title = media?.title ?: island?.content?.ifEmpty { "岛" }
    val artistLine = media?.artist?.ifEmpty { null } ?: island?.model
    val sourceName = island?.let {
        "来自 " + DeviceNames.of(it.originDeviceId, SyncHub.peerNames[it.originDeviceId])
    }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(island?.id, media?.playing, media?.posAtMs) {
        nowMs = System.currentTimeMillis()
        if (media?.playing != false) {
            while (true) {
                delay(100)
                nowMs = System.currentTimeMillis()
            }
        }
    }
    val progress = (media?.currentProgressPermille(nowMs) ?: 0) / 1000f
    val playing = media?.playing != false

    var lyricDoc by remember(island?.id) { mutableStateOf<LyricDoc?>(null) }
    LaunchedEffect(island?.id, island?.content) {
        while (true) {
            lyricDoc = LyricStore.read(context, island?.content)?.let { Lyrics.parse(it) }
            delay(500)
        }
    }
    val lyricText = Lyrics.findLine(lyricDoc, media?.currentPositionMs(nowMs) ?: 0L).second?.text ?: ""

    val coverFile = island?.let {
        CoverStore.file(context, it.originDeviceId, it.eid, it.content)
    }
    val cover = remember(coverFile?.path, coverFile?.lastModified()) {
        coverFile?.takeIf { it.exists() }?.let { file ->
            runCatching { BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() }.getOrNull()
        }
    }
    val tint = remember(cover, capsuleTheme.border) {
        cover?.let { progressTint(it, Color(capsuleTheme.border)) } ?: Color(capsuleTheme.border)
    }

    var dragAxis by remember { mutableIntStateOf(0) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var animating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val commitPx = with(density) { 34.dp.toPx() }
    val pageWidthPx = with(density) { 355.dp.toPx() }
    val pageHeightPx = with(density) { 164.dp.toPx() }

    Box(
        modifier = modifier
            .widthIn(max = 355.dp)
            .fillMaxWidth()
            .height(164.dp)
            .then(
                if (backgroundImage != null) Modifier else Modifier.capsuleGlow(capsuleTheme),
            )
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (animating) return@awaitEachGesture
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var axis = 0
                    var totalX = 0f
                    var totalY = 0f
                    val completed = drag(down.id) { change ->
                        tracker.addPosition(change.uptimeMillis, change.position)
                        val delta = change.position - change.previousPosition
                        totalX += delta.x
                        totalY += delta.y
                        if (axis == 0) {
                            val slop = viewConfiguration.touchSlop
                            if (abs(totalX) > slop || abs(totalY) > slop) {
                                axis = if (abs(totalX) >= abs(totalY)) 1 else 2
                                dragAxis = axis
                            }
                        }
                        if (axis != 0) {
                            change.consume()
                            val limit = if (axis == 1) pageWidthPx else pageHeightPx
                            dragOffset = (if (axis == 1) totalX else totalY)
                                .coerceIn(-limit, limit) * 0.9f
                        }
                    }
                    if (axis == 0) return@awaitEachGesture
                    val velocity = tracker.calculateVelocity().let {
                        if (axis == 1) abs(it.x) else abs(it.y)
                    }
                    val delta = if (axis == 1) totalX else totalY
                    val canSwap = completed && CapsuleState.canSwipe(axis) &&
                        (abs(delta) > commitPx || velocity > 900f)
                    val dir = if (delta < 0) 1 else -1
                    val pageSize = if (axis == 1) pageWidthPx else pageHeightPx
                    val duration = settleDuration(velocity)
                    animating = true
                    scope.launch {
                        if (canSwap) {
                            val out = if (dir > 0) -pageSize else pageSize
                            animate(
                                initialValue = dragOffset,
                                targetValue = out,
                                animationSpec = tween(duration, easing = decelerate(1.4f)),
                            ) { value, _ -> dragOffset = value }
                            if (CapsuleState.swipe(axis, dir)) {
                                dragOffset = -out
                                animate(
                                    initialValue = dragOffset,
                                    targetValue = 0f,
                                    animationSpec = tween(duration, easing = decelerate(1.6f)),
                                ) { value, _ -> dragOffset = value }
                            } else {
                                animate(
                                    initialValue = dragOffset,
                                    targetValue = 0f,
                                    animationSpec = tween(duration, easing = decelerate(1.5f)),
                                ) { value, _ -> dragOffset = value }
                            }
                        } else {
                            animate(
                                initialValue = dragOffset,
                                targetValue = 0f,
                                animationSpec = tween(duration, easing = decelerate(1.5f)),
                            ) { value, _ -> dragOffset = value }
                        }
                        dragAxis = 0
                        dragOffset = 0f
                        animating = false
                    }
                }
            },
    ) {
        if (backgroundImage != null) {
            Image(
                bitmap = backgroundImage,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(24.dp)),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(3.dp)
                .clip(RoundedCornerShape(24.dp)),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        translationX = if (dragAxis == 1) dragOffset else 0f
                        translationY = if (dragAxis == 2) dragOffset else 0f
                    },
            ) {
            if (island == null) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text("无岛", color = primary, fontSize = 20.sp)
                    Spacer(Modifier.height(3.dp))
                    Text("当前没有可显示的岛", color = secondary, fontSize = 12.sp)
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (cover != null) {
                            Image(
                                bitmap = cover,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(60.dp)
                                    .clip(RoundedCornerShape(12.dp)),
                            )
                            Spacer(Modifier.width(14.dp))
                        }
                        Column(Modifier.weight(1f)) {
                            Text(
                                title.orEmpty(),
                                color = primary,
                                fontSize = 20.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                artistLine.orEmpty(),
                                color = secondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                sourceName.orEmpty(),
                                color = muted,
                                fontSize = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RoundControl(
                                glyph = "\u23EE",
                                image = prevImage,
                                size = 36.dp,
                                fontSize = 14.sp,
                                contentColor = primary,
                                backgroundColor = control,
                            ) {
                                IslandActions.sendOta(island, "prev")
                            }
                            Spacer(Modifier.width(6.dp))
                            RoundControl(
                                glyph = if (playing) "\u23F8" else "\u25B6",
                                image = if (playing) pauseImage else playImage,
                                size = 44.dp,
                                fontSize = 18.sp,
                                contentColor = primary,
                                backgroundColor = control,
                            ) {
                                IslandActions.togglePlayPause(island)
                            }
                            Spacer(Modifier.width(6.dp))
                            RoundControl(
                                glyph = "\u23ED",
                                image = nextImage,
                                size = 36.dp,
                                fontSize = 14.sp,
                                contentColor = primary,
                                backgroundColor = control,
                            ) {
                                IslandActions.sendOta(island, "next")
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(50))
                            .background(track),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progress)
                                .fillMaxHeight()
                                .background(tint),
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        lyricText,
                        modifier = Modifier.fillMaxWidth(),
                        color = primary.copy(alpha = primary.alpha * 0.88f),
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
        }
    }
}
}

@Composable
private fun RoundControl(
    glyph: String,
    image: ImageBitmap?,
    size: Dp,
    fontSize: TextUnit,
    contentColor: Color,
    backgroundColor: Color,
    onClick: () -> Unit,
) {
    if (image != null) {
        Image(
            bitmap = image,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(size)
                .clip(CircleShape)
                .clickable(onClick = onClick),
        )
        return
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .background(backgroundColor)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(glyph, color = contentColor, fontSize = fontSize)
    }
}

/** 深色圆角 + 多层描边，颜色来自胶囊主题；仅在没有背景图时使用。 */
private fun Modifier.capsuleGlow(theme: CapsuleTheme): Modifier = drawBehind {
    val ring = 3.dp.toPx()
    val corner = 24.dp.toPx()
    val innerLeft = ring
    val innerTop = ring
    val innerWidth = size.width - ring * 2
    val innerHeight = size.height - ring * 2

    drawRoundRect(
        color = Color(theme.backgroundFill),
        topLeft = Offset(innerLeft, innerTop),
        size = Size(innerWidth, innerHeight),
        cornerRadius = CornerRadius(corner, corner),
    )

    val layers = 6
    val strokeWidth = ring / layers
    val border = Color(theme.border)
    for (i in 0 until layers) {
        val t = i / layers.toFloat()
        val alpha = (230 * (1f - t) * (1f - t)).toInt().coerceIn(0, 255)
        val inset = ring - strokeWidth / 2f - i * (ring / layers)
        val left = innerLeft - inset
        val top = innerTop - inset
        drawRoundRect(
            color = border.copy(alpha = border.alpha * (alpha / 255f)),
            topLeft = Offset(left, top),
            size = Size(size.width - left * 2, size.height - top * 2),
            cornerRadius = CornerRadius(corner + inset, corner + inset),
            style = Stroke(width = strokeWidth),
        )
    }
}

private fun settleDuration(velocity: Float): Int =
    (280f - velocity / 24f).toLong().coerceIn(90L, 280L).toInt()

private fun decelerate(factor: Float): Easing = Easing { t ->
    DecelerateInterpolator(factor).getInterpolation(t)
}

/** 从封面取一个主题色，进度条用；和悬浮胶囊的取色逻辑一致 */
private fun progressTint(image: ImageBitmap, fallback: Color): Color = runCatching {
    val small = Bitmap.createScaledBitmap(image.asAndroidBitmap(), 8, 8, false)
    var r = 0L
    var g = 0L
    var b = 0L
    var n = 0
    for (y in 0 until small.height) {
        for (x in 0 until small.width) {
            val p = small.getPixel(x, y)
            if (android.graphics.Color.alpha(p) > 128) {
                r += android.graphics.Color.red(p)
                g += android.graphics.Color.green(p)
                b += android.graphics.Color.blue(p)
                n++
            }
        }
    }
    if (n == 0) {
        fallback
    } else {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(
            android.graphics.Color.rgb((r / n).toInt(), (g / n).toInt(), (b / n).toInt()),
            hsv,
        )
        hsv[1] = (hsv[1] * 1.7f).coerceAtMost(1f)
        hsv[2] = (hsv[2] * 1.25f).coerceAtMost(1f)
        if (hsv[2] < 0.35f) hsv[2] = 0.45f
        Color(android.graphics.Color.HSVToColor(hsv))
    }
}.getOrElse { fallback }
