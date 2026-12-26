package com.mochyy.mochymusic.island

import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mochyy.mochymusic.lyrics.LyricsEntry
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

@Immutable
data class MochyIslandUiState(
    val visible: Boolean = false,
    val expanded: Boolean = false,
    val songId: String = "",
    val title: String = "",
    val artist: String = "",
    val isPlaying: Boolean = false,
    val isLiked: Boolean = false,
    val durationMs: Long = 0L,
    val basePositionMs: Long = 0L,
    val baseTimestampMs: Long = 0L,
    val playbackSpeed: Float = 1f,
    val artwork: Bitmap? = null,
    val accentColor: Color = Color(0xFFFFB7C5),
    val lyrics: List<LyricsEntry> = emptyList(),
    val lyricsOffsetMs: Long = 0L,
    val showLyricPill: Boolean = true,
)

@Immutable
data class MochyIslandActions(
    val onToggleExpand: () -> Unit,
    val onCollapse: () -> Unit,
    val onPlayPause: () -> Unit,
    val onPrevious: () -> Unit,
    val onNext: () -> Unit,
    val onSeekTo: (Long) -> Unit,
    val onToggleLike: () -> Unit,
    val onToggleLyricPill: () -> Unit,
    val onOpenOutputSwitcher: () -> Unit,
    val onOpenApp: () -> Unit,
)

private val IslandWidthSpring = spring<Float>(dampingRatio = 0.86f, stiffness = 420f)
private val IslandHeightSpring = spring<Float>(dampingRatio = 0.84f, stiffness = 460f)
private val IslandBounceSpring = spring<Float>(dampingRatio = 0.42f, stiffness = 420f)
private val ButtonJellySpring = spring<Float>(dampingRatio = 0.34f, stiffness = 380f)

private val SpeakerTagRegex = Regex("^(?:v\\d+|bg|f|m)\\s*:\\s*", RegexOption.IGNORE_CASE)

/**
 * Ultra-soft 160x64 pre-baked Gaussian plasma aura.
 * Feathers cleanly to exact 0.00 alpha before ALL 4 edges so there is NEVER a hard vertical cut or seam.
 */
private val FlameShapeBitmap: ImageBitmap by lazy {
    val w = 160
    val h = 64
    val pixels = IntArray(w * h)
    val cy = (h - 1) * 0.5f
    for (y in 0 until h) {
        val ny = (y - cy) / cy // -1..1
        // Smooth vertical edge guard so top/bottom borders are strictly 0
        val yEdge = (1f - ny * ny).coerceIn(0f, 1f).pow(1.6f)
        for (x in 0 until w) {
            val nx = x.toFloat() / (w - 1) // 0 (tail) .. 1 (head)
            // Asymmetric horizontal bell peaking smoothly at nx = 0.62 and feathering to 0.0 at nx = 0 and nx = 1
            val hEnv = if (nx <= 0.62f) {
                val t = nx / 0.62f
                t * t * (3f - 2f * t)
            } else {
                val t = ((1f - nx) / 0.38f).coerceIn(0f, 1f)
                t * t * t * (t * (t * 6f - 15f) + 10f) // C2-continuous quintic falloff to 0
            }
            val verticalSigma = 0.14f + 0.32f * sin(nx * PI.toFloat()).coerceAtLeast(0f)
            val vGauss = exp(-(ny * ny) / (2f * verticalSigma * verticalSigma))
            val alpha = (hEnv * vGauss * yEdge).coerceIn(0f, 1f)
            val aInt = (alpha * 255f).roundToInt().coerceIn(0, 255)
            pixels[y * w + x] = (aInt shl 24) or 0x00FFFFFF
        }
    }
    Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888).asImageBitmap()
}

@Composable
fun MochyColorIslandRoot(
    state: MochyIslandUiState,
    actions: MochyIslandActions,
    topInsetDp: Float,
) {
    if (!state.visible || state.title.isBlank()) return

    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    var nowPosMs by remember(state.songId) { mutableLongStateOf(state.basePositionMs) }
    LaunchedEffect(
        state.songId,
        state.isPlaying,
        state.basePositionMs,
        state.baseTimestampMs,
        state.playbackSpeed,
        state.durationMs,
    ) {
        fun computeNow(): Long {
            if (!state.isPlaying) return state.basePositionMs
            val elapsed = (SystemClock.elapsedRealtime() - state.baseTimestampMs).coerceAtLeast(0L)
            val pos = state.basePositionMs + (elapsed * state.playbackSpeed).toLong()
            return if (state.durationMs > 0L) pos.coerceIn(0L, state.durationMs) else pos.coerceAtLeast(0L)
        }
        nowPosMs = computeNow()
        if (state.isPlaying) {
            while (true) {
                withFrameNanos {
                    nowPosMs = computeNow()
                }
            }
        }
    }

    val activeLyric = remember(state.lyrics, nowPosMs, state.lyricsOffsetMs) {
        resolveActiveLyric(state.lyrics, nowPosMs + state.lyricsOffsetMs)
    }

    val morphWidth by animateFloatAsState(
        targetValue = if (state.expanded) 356f else 192f,
        animationSpec = IslandWidthSpring,
        label = "islandWidth",
    )
    val morphHeight by animateFloatAsState(
        targetValue = if (state.expanded) 190f else 34f,
        animationSpec = IslandHeightSpring,
        label = "islandHeight",
    )
    val morphRadius by animateFloatAsState(
        targetValue = if (state.expanded) 32f else 17f,
        animationSpec = IslandWidthSpring,
        label = "islandRadius",
    )
    val glassClear by animateFloatAsState(
        targetValue = if (state.expanded) 1f else 0f,
        animationSpec = tween(durationMillis = 230, delayMillis = if (state.expanded) 50 else 0),
        label = "glassClear",
    )
    val bounceScale = remember { Animatable(1f) }

    val cardAlpha by animateFloatAsState(
        targetValue = if (state.expanded) 1f else 0f,
        animationSpec = tween(durationMillis = 210, delayMillis = if (state.expanded) 65 else 0),
        label = "cardAlpha",
    )
    val capsuleAlpha by animateFloatAsState(
        targetValue = if (state.expanded) 0f else 1f,
        animationSpec = tween(durationMillis = 150),
        label = "capsuleAlpha",
    )

    val artworkBitmap = remember(state.artwork) { state.artwork?.asImageBitmap() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                if (state.expanded) {
                    Modifier.pointerInput(Unit) {
                        detectTapGestures(onTap = { actions.onCollapse() })
                    }
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(top = topInsetDp.dp),
        ) {
            // Deep frosted glass surface paired with Android 12+ hardware window blur-behind
            val shape = RoundedCornerShape(morphRadius.dp)
            val deepTint = lerpColor(Color(0xFF0E121B), state.accentColor, 0.16f)
            val glassTop = lerpColor(Color(0xFF040507), Color(0xFF10131C), glassClear)
                .copy(alpha = 0.98f - 0.10f * glassClear)
            val glassMid = lerpColor(Color(0xFF040507), deepTint, glassClear)
                .copy(alpha = 0.98f - 0.14f * glassClear)
            val glassBottom = lerpColor(Color(0xFF040507), lerpColor(deepTint, Color(0xFF1A2230), 0.45f), glassClear)
                .copy(alpha = 0.98f - 0.16f * glassClear)

            Box(
                modifier = Modifier
                    .width(morphWidth.dp)
                    .height(morphHeight.dp)
                    .graphicsLayer {
                        scaleX = bounceScale.value
                        scaleY = bounceScale.value
                    }
                    .clip(shape)
                    .background(Brush.verticalGradient(listOf(glassTop, glassMid, glassBottom)))
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0f to Color.White.copy(alpha = 0.14f * glassClear),
                                0.35f to Color.White.copy(alpha = 0.03f * glassClear),
                                1f to Color.Transparent,
                            )
                        )
                    )
                    .border(
                        width = if (state.expanded) 1.dp else 0.5.dp,
                        brush = Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = 0.08f + 0.28f * glassClear),
                                Color.White.copy(alpha = 0.04f + 0.10f * glassClear),
                            )
                        ),
                        shape = shape,
                    )
                    .pointerInput(state.expanded) {
                        var totalDragX = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { totalDragX = 0f },
                            onHorizontalDrag = { _, dragAmount ->
                                if (!state.expanded) totalDragX += dragAmount
                            },
                            onDragEnd = {
                                if (!state.expanded && abs(totalDragX) > 48f) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    if (totalDragX < 0f) actions.onNext() else actions.onPrevious()
                                    scope.launch {
                                        bounceScale.snapTo(0.94f)
                                        bounceScale.animateTo(1f, IslandBounceSpring)
                                    }
                                }
                            },
                        )
                    }
                    .pointerInput(state.expanded) {
                        var totalDragY = 0f
                        detectVerticalDragGestures(
                            onDragStart = { totalDragY = 0f },
                            onVerticalDrag = { _, dragAmount -> totalDragY += dragAmount },
                            onDragEnd = {
                                if (state.expanded && totalDragY < -42f) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    actions.onCollapse()
                                } else if (!state.expanded && totalDragY > 36f) {
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    actions.onToggleExpand()
                                }
                            },
                        )
                    }
                    .pointerInput(state.expanded) {
                        detectTapGestures(
                            onTap = {
                                if (!state.expanded) {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    scope.launch {
                                        bounceScale.snapTo(0.95f)
                                        bounceScale.animateTo(1f, IslandBounceSpring)
                                    }
                                    actions.onToggleExpand()
                                }
                            },
                            onLongPress = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                actions.onToggleExpand()
                            },
                        )
                    },
            ) {
                if (capsuleAlpha > 0.02f) {
                    val blurRadius = (1f - capsuleAlpha) * 9f
                    CapsuleFace(
                        artwork = artworkBitmap,
                        isPlaying = state.isPlaying,
                        accentColor = state.accentColor,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = capsuleAlpha
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurRadius > 0.6f) {
                                    renderEffect = BlurEffect(blurRadius, blurRadius, TileMode.Decal)
                                }
                            },
                    )
                }

                if (cardAlpha > 0.02f) {
                    val blurRadius = (1f - cardAlpha) * 12f
                    ExpandedCardFace(
                        state = state,
                        artwork = artworkBitmap,
                        nowPosMs = nowPosMs,
                        activeLyricText = activeLyric.text.ifBlank { state.artist },
                        actions = actions,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = cardAlpha
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && blurRadius > 0.6f) {
                                    renderEffect = BlurEffect(blurRadius, blurRadius, TileMode.Decal)
                                }
                            },
                    )
                }
            }

            // Floating Frosted-Glass Karaoke Lyric Pill below collapsed capsule
            val showStrip = !state.expanded && state.showLyricPill &&
                (activeLyric.text.isNotBlank() || activeLyric.isInstrumentalPause)
            val stripAlpha by animateFloatAsState(
                targetValue = if (showStrip) 1f else 0f,
                animationSpec = tween(durationMillis = 200),
                label = "lyricStripAlpha",
            )
            if (stripAlpha > 0.02f) {
                Spacer(modifier = Modifier.height(6.dp))
                FloatingLyricPill(
                    lyric = activeLyric,
                    accentColor = state.accentColor,
                    modifier = Modifier
                        .graphicsLayer {
                            alpha = stripAlpha
                            val r = (1f - stripAlpha) * 6f
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && r > 0.6f) {
                                renderEffect = BlurEffect(r, r, TileMode.Decal)
                            }
                        }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { actions.onToggleExpand() },
                        ),
                )
            }
        }
    }
}

@Composable
private fun CapsuleFace(
    artwork: ImageBitmap?,
    isPlaying: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.padding(horizontal = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            if (artwork != null) {
                Image(
                    bitmap = artwork,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.MusicNote,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(13.dp),
                )
            }
        }

        MiniWaveformBars(
            isPlaying = isPlaying,
            color = lerpColor(Color.White, accentColor, 0.35f),
            modifier = Modifier
                .padding(end = 3.dp)
                .width(24.dp)
                .height(15.dp),
        )
    }
}

@Composable
private fun MiniWaveformBars(
    isPlaying: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val infinite = rememberInfiniteTransition(label = "islandWave")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2f * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1250, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "wavePhase",
    )
    val energy by animateFloatAsState(
        targetValue = if (isPlaying) 1f else 0.18f,
        animationSpec = tween(durationMillis = 260),
        label = "waveEnergy",
    )

    Canvas(modifier = modifier) {
        val bars = 5
        val barW = 2.4.dp.toPx()
        val gap = (size.width - bars * barW) / (bars - 1)
        val midY = size.height * 0.5f
        val freqs = floatArrayOf(1.0f, 1.45f, 1.9f, 1.3f, 0.95f)
        val offsets = floatArrayOf(0.0f, 1.3f, 2.5f, 3.8f, 5.1f)
        val baseHeights = floatArrayOf(0.45f, 0.85f, 1.0f, 0.78f, 0.42f)

        for (i in 0 until bars) {
            val wave = 0.5f + 0.5f * sin(phase * freqs[i] + offsets[i])
            val hFrac = (0.22f + 0.78f * wave * baseHeights[i] * energy).coerceIn(0.20f, 1f)
            val barH = size.height * hFrac
            val x = i * (barW + gap)
            drawRoundRect(
                color = color,
                topLeft = Offset(x, midY - barH * 0.5f),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(barW * 0.5f, barW * 0.5f),
            )
        }
    }
}

@Composable
private fun FloatingLyricPill(
    lyric: ActiveLyricState,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(17.dp)
    val glassTop = lerpColor(Color(0xFF141822), accentColor, 0.14f).copy(alpha = 0.88f)
    val glassBottom = lerpColor(Color(0xFF0E1118), accentColor, 0.10f).copy(alpha = 0.92f)

    Box(
        modifier = modifier
            .height(34.dp)
            .widthIn(min = 96.dp, max = 268.dp)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(glassTop, glassBottom)))
            .background(
                Brush.verticalGradient(
                    colorStops = arrayOf(
                        0f to Color.White.copy(alpha = 0.14f),
                        0.45f to Color.Transparent,
                        1f to Color.Transparent,
                    )
                )
            )
            .border(
                width = 0.85.dp,
                brush = Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = 0.30f),
                        Color.White.copy(alpha = 0.10f),
                    )
                ),
                shape = shape,
            )
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = if (lyric.isInstrumentalPause) "__PAUSE__" else lyric.text,
            transitionSpec = {
                fadeIn(tween(220)) togetherWith fadeOut(tween(160))
            },
            label = "lyricTextTransition",
        ) { target ->
            if (target == "__PAUSE__") {
                InstrumentalDots()
            } else {
                val progress = lyric.progress.coerceIn(0f, 1f)
                Text(
                    text = target,
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .basicMarquee(iterations = Int.MAX_VALUE)
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            if (lyric.hasKaraokeProgress) {
                                val split = size.width * progress
                                val soft = (size.width * 0.12f).coerceAtLeast(18f)
                                drawRect(
                                    brush = Brush.horizontalGradient(
                                        colorStops = arrayOf(
                                            0f to Color.White,
                                            ((split - soft) / size.width).coerceIn(0f, 1f) to Color.White,
                                            ((split + soft) / size.width).coerceIn(0f, 1f) to Color.White.copy(alpha = 0.50f),
                                            1f to Color.White.copy(alpha = 0.50f),
                                        )
                                    ),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                        },
                )
            }
        }
    }
}

@Composable
private fun InstrumentalDots() {
    val infinite = rememberInfiniteTransition(label = "pauseDots")
    val t by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = infiniteRepeatable(
            animation = tween(1500, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "pauseDotPhase",
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (i in 0 until 3) {
            val active = (t - i).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .size((5.5f + 1.5f * active).dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.35f + 0.65f * active)),
            )
        }
    }
}

@Composable
private fun ExpandedCardFace(
    state: MochyIslandUiState,
    artwork: ImageBitmap?,
    nowPosMs: Long,
    activeLyricText: String,
    actions: MochyIslandActions,
    modifier: Modifier = Modifier,
) {
    val haptics = LocalHapticFeedback.current
    var draggingFraction by remember { mutableStateOf<Float?>(null) }

    val displayPosMs = if (draggingFraction != null && state.durationMs > 0L) {
        (draggingFraction!! * state.durationMs).toLong()
    } else {
        nowPosMs
    }
    val progressFraction = if (state.durationMs > 0L) {
        (displayPosMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Column(
        modifier = modifier.padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .clickable { actions.onOpenApp() },
                contentAlignment = Alignment.Center,
            ) {
                if (artwork != null) {
                    Image(
                        bitmap = artwork,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .clickable { actions.onOpenApp() },
            ) {
                Text(
                    text = state.title,
                    color = Color.White,
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    modifier = Modifier.basicMarquee(iterations = Int.MAX_VALUE),
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = activeLyricText,
                    color = Color.White.copy(alpha = 0.78f),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.width(8.dp))

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.16f))
                        .clickable { actions.onOpenApp() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(14.dp),
                    )
                }

                Icon(
                    imageVector = Icons.Rounded.Subtitles,
                    contentDescription = null,
                    tint = if (state.showLyricPill) Color.White.copy(alpha = 0.9f) else Color.White.copy(alpha = 0.38f),
                    modifier = Modifier
                        .size(17.dp)
                        .clickable {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            actions.onToggleLyricPill()
                        },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = formatTimeMs(displayPosMs),
                color = Color.White.copy(alpha = 0.75f),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
            )

            Spacer(modifier = Modifier.width(10.dp))

            FlameGlowSeekBar(
                progress = progressFraction,
                live = state.isPlaying,
                held = draggingFraction != null,
                accentColor = state.accentColor,
                onDragFraction = { draggingFraction = it },
                onCommitFraction = { frac ->
                    draggingFraction = null
                    if (state.durationMs > 0L) {
                        actions.onSeekTo((frac * state.durationMs).toLong())
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp),
            )

            Spacer(modifier = Modifier.width(10.dp))

            Text(
                text = formatTimeMs(state.durationMs),
                color = Color.White.copy(alpha = 0.75f),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            JellyIslandButton(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    actions.onToggleLike()
                },
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = if (state.isLiked) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
                    contentDescription = null,
                    tint = if (state.isLiked) Color(0xFFFF6B8B) else Color.White.copy(alpha = 0.88f),
                    modifier = Modifier.size(22.dp),
                )
            }

            JellyIslandButton(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    actions.onPrevious()
                },
                nudgeX = -5f,
                modifier = Modifier.size(42.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipPrevious,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(28.dp),
                )
            }

            JellyIslandButton(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    actions.onPlayPause()
                },
                modifier = Modifier
                    .size(46.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.22f))
                    .border(0.8.dp, Color.White.copy(alpha = 0.30f), CircleShape),
            ) {
                Icon(
                    imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(28.dp),
                )
            }

            JellyIslandButton(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    actions.onNext()
                },
                nudgeX = 5f,
                modifier = Modifier.size(42.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(28.dp),
                )
            }

            JellyIslandButton(
                onClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    actions.onOpenOutputSwitcher()
                },
                modifier = Modifier.size(40.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Podcasts,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.88f),
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun FlameGlowSeekBar(
    progress: Float,
    live: Boolean,
    held: Boolean,
    accentColor: Color,
    onDragFraction: (Float) -> Unit,
    onCommitFraction: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val trackHeight by animateDpAsState(
        targetValue = if (held) 8.dp else 5.dp,
        animationSpec = spring(dampingRatio = 0.75f, stiffness = 500f),
        label = "flameTrackHeight",
    )
    val infinite = rememberInfiniteTransition(label = "flameGleam")
    val gleamPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "gleamPhase",
    )
    val flameAlpha by animateFloatAsState(
        targetValue = if (live || held) 1f else 0.35f,
        animationSpec = tween(320),
        label = "flameAlpha",
    )

    var lastFrac by remember { mutableFloatStateOf(progress) }

    Canvas(
        modifier = modifier
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    val f = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                    onCommitFraction(f)
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { offset ->
                        val f = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        lastFrac = f
                        onDragFraction(f)
                    },
                    onHorizontalDrag = { change, _ ->
                        change.consume()
                        val f = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        lastFrac = f
                        onDragFraction(f)
                    },
                    onDragEnd = { onCommitFraction(lastFrac) },
                    onDragCancel = { onCommitFraction(lastFrac) },
                )
            },
    ) {
        drawFlameBar(
            progress = progress,
            trackHeightPx = trackHeight.toPx(),
            accentColor = accentColor,
            flameAlpha = flameAlpha,
            gleamPhase = if (live) gleamPhase else -1f,
        )
    }
}

private fun DrawScope.drawFlameBar(
    progress: Float,
    trackHeightPx: Float,
    accentColor: Color,
    flameAlpha: Float,
    gleamPhase: Float,
) {
    val cy = size.height * 0.5f
    val top = cy - trackHeightPx * 0.5f
    val radius = CornerRadius(trackHeightPx * 0.5f, trackHeightPx * 0.5f)
    val fillW = (size.width * progress).coerceIn(0f, size.width)

    // Inactive track
    drawRoundRect(
        color = Color.White.copy(alpha = 0.22f),
        topLeft = Offset(0f, top),
        size = Size(size.width, trackHeightPx),
        cornerRadius = radius,
    )

    if (fillW <= 1f) return

    val warmTint = lerpColor(Color(0xFFFFC5CE), accentColor, 0.45f)

    // Active track gradient
    drawRoundRect(
        brush = Brush.horizontalGradient(
            colors = listOf(warmTint.copy(alpha = 0.92f), Color.White),
            startX = 0f,
            endX = fillW.coerceAtLeast(1f),
        ),
        topLeft = Offset(0f, top),
        size = Size(fillW, trackHeightPx),
        cornerRadius = radius,
    )

    // Silky feathered plasma aura (no hard clipRect, feathers to exact 0 alpha on all 4 edges)
    if (flameAlpha > 0.02f && fillW > trackHeightPx) {
        val flameW = min(fillW * 1.15f, size.width * 0.54f).coerceAtLeast(trackHeightPx * 4.5f)
        val flameH = min(size.height, trackHeightPx * 5.6f)
        val dstLeft = (fillW - flameW * 0.86f).roundToInt()
        val dstTop = (cy - flameH * 0.5f).roundToInt()

        drawImage(
            image = FlameShapeBitmap,
            dstOffset = IntOffset(dstLeft, dstTop),
            dstSize = IntSize(flameW.roundToInt().coerceAtLeast(1), flameH.roundToInt().coerceAtLeast(1)),
            alpha = 0.68f * flameAlpha,
            colorFilter = ColorFilter.tint(warmTint),
            blendMode = BlendMode.Plus,
        )

        val coreW = (flameW * 0.54f).roundToInt().coerceAtLeast(1)
        val coreH = (flameH * 0.52f).roundToInt().coerceAtLeast(1)
        drawImage(
            image = FlameShapeBitmap,
            dstOffset = IntOffset((fillW - coreW * 0.84f).roundToInt(), (cy - coreH * 0.5f).roundToInt()),
            dstSize = IntSize(coreW, coreH),
            alpha = 0.55f * flameAlpha,
            colorFilter = ColorFilter.tint(Color.White),
            blendMode = BlendMode.Plus,
        )
    }

    // Periodic gleam sweep along active bar every 2.8s
    if (gleamPhase in 0f..1f && fillW > 12f) {
        val gleamX = fillW * gleamPhase
        val gleamW = (fillW * 0.25f).coerceIn(18f, 64f)
        drawRoundRect(
            brush = Brush.horizontalGradient(
                colors = listOf(Color.Transparent, Color.White.copy(alpha = 0.65f), Color.Transparent),
                startX = gleamX - gleamW * 0.5f,
                endX = gleamX + gleamW * 0.5f,
            ),
            topLeft = Offset(0f, top),
            size = Size(fillW, trackHeightPx),
            cornerRadius = radius,
            blendMode = BlendMode.Plus,
        )
    }
}

@Composable
private fun JellyIslandButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    nudgeX: Float = 0f,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 0.82f else 1f,
        animationSpec = spring(dampingRatio = 0.40f, stiffness = 460f),
        label = "btnPress",
    )
    val jelly = remember { Animatable(0f) }
    val shift = remember { Animatable(0f) }

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = pressScale * (1f + 0.14f * jelly.value)
                scaleY = pressScale * (1f - 0.11f * jelly.value)
                translationX = shift.value
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    scope.launch {
                        jelly.snapTo(1f)
                        jelly.animateTo(0f, ButtonJellySpring)
                    }
                    if (nudgeX != 0f) {
                        scope.launch {
                            shift.snapTo(nudgeX)
                            shift.animateTo(0f, ButtonJellySpring)
                        }
                    }
                    onClick()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Immutable
private data class ActiveLyricState(
    val text: String = "",
    val progress: Float = 0f,
    val hasKaraokeProgress: Boolean = false,
    val isInstrumentalPause: Boolean = false,
)

private fun resolveActiveLyric(entries: List<LyricsEntry>, positionMs: Long): ActiveLyricState {
    if (entries.isEmpty()) return ActiveLyricState()
    var idx = -1
    for (i in entries.indices) {
        if (entries[i].time <= positionMs) idx = i else break
    }
    if (idx < 0) return ActiveLyricState()
    val current = entries[idx]
    val cleanText = current.text.trim().replace(SpeakerTagRegex, "").trim()
    if (cleanText.isEmpty() || cleanText == "♪" || cleanText == "...") {
        return ActiveLyricState(isInstrumentalPause = true)
    }
    val nextTime = entries.getOrNull(idx + 1)?.time ?: (current.time + 4500L)
    val words = current.words
    if (!words.isNullOrEmpty()) {
        val firstStart = normalizeWordMs(words.first().startTime)
        val lastEnd = normalizeWordMs(words.last().endTime).coerceAtLeast(firstStart + 400L)
        val frac = ((positionMs - firstStart).toFloat() / (lastEnd - firstStart).toFloat()).coerceIn(0f, 1f)
        return ActiveLyricState(text = cleanText, progress = frac, hasKaraokeProgress = true)
    }
    val span = (nextTime - current.time).coerceIn(800L, 9000L)
    val frac = ((positionMs - current.time).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    return ActiveLyricState(text = cleanText, progress = frac, hasKaraokeProgress = true)
}

private fun normalizeWordMs(raw: Double): Long =
    if (raw < 10_000.0) (raw * 1000.0).toLong() else raw.toLong()

private fun formatTimeMs(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return "%02d:%02d".format(min, sec)
}

private fun lerpColor(a: Color, b: Color, t: Float): Color {
    val c = t.coerceIn(0f, 1f)
    return Color(
        red = a.red + (b.red - a.red) * c,
        green = a.green + (b.green - a.green) * c,
        blue = a.blue + (b.blue - a.blue) * c,
        alpha = a.alpha + (b.alpha - a.alpha) * c,
    )
}

fun extractIslandAccentColor(bitmap: Bitmap?): Color {
    if (bitmap == null || bitmap.width <= 0 || bitmap.height <= 0) return Color(0xFFFFB7C5)
    var rSum = 0L
    var gSum = 0L
    var bSum = 0L
    var count = 0L
    val stepX = max(1, bitmap.width / 12)
    val stepY = max(1, bitmap.height / 12)
    var y = stepY / 2
    while (y < bitmap.height) {
        var x = stepX / 2
        while (x < bitmap.width) {
            val px = bitmap.getPixel(x, y)
            val r = (px shr 16) and 0xFF
            val g = (px shr 8) and 0xFF
            val b = px and 0xFF
            val maxC = max(r, max(g, b))
            val minC = min(r, min(g, b))
            if (maxC > 55 && (maxC - minC) > 18) {
                rSum += r
                gSum += g
                bSum += b
                count++
            }
            x += stepX
        }
        y += stepY
    }
    if (count == 0L) return Color(0xFFFFB7C5)
    val r = ((rSum / count) / 255f).coerceIn(0f, 1f)
    val g = ((gSum / count) / 255f).coerceIn(0f, 1f)
    val b = ((bSum / count) / 255f).coerceIn(0f, 1f)
    return lerpColor(Color(r, g, b, 1f), Color.White, 0.25f)
}
