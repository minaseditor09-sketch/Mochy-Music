// PorcelainWheelHomeScreen.kt

package com.mochyy.mochymusic.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.mochyy.mochymusic.LocalPlayerAwareWindowInsets
import com.mochyy.mochymusic.LocalPlayerConnection
import com.mochyy.mochymusic.db.entities.Song
import com.mochyy.mochymusic.models.toMediaMetadata
import com.mochyy.mochymusic.module.catalog.SongItem
import com.mochyy.mochymusic.playback.queues.YouTubeQueue
import com.mochyy.mochymusic.ui.theme.InterFontFamily
import com.mochyy.mochymusic.viewmodels.HomeViewModel
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

private enum class WheelSource(val label: String) {
    ALL("Tất cả"),
    RECENT("Nghe gần đây"),
    MOST_PLAYED("Nghe nhiều"),
    RECOMMENDED("Đề xuất"),
}

private sealed interface WheelTrack {
    val id: String
    val title: String
    val artist: String
    val thumbnailUrl: String?

    data class Local(val song: Song) : WheelTrack {
        override val id: String = song.id
        override val title: String = song.song.title
        override val artist: String = song.artists.joinToString(", ") { it.name }.ifBlank { "Unknown Artist" }
        override val thumbnailUrl: String? = song.song.thumbnailUrl
    }

    data class Catalog(val item: SongItem) : WheelTrack {
        override val id: String = item.id
        override val title: String = item.title
        override val artist: String = item.artists.joinToString(", ") { it.name }.ifBlank { "Unknown Artist" }
        override val thumbnailUrl: String? = item.thumbnail
    }
}

@Composable
fun PorcelainWheelHomeScreen(
    navController: NavController,
    viewModel: HomeViewModel,
    onSwitchClassic: () -> Unit,
) {
    val playerConnection = LocalPlayerConnection.current
    val isPlaying by (playerConnection?.isEffectivelyPlaying?.collectAsState() ?: remember { mutableStateOf(false) })
    val activeMedia by (playerConnection?.mediaMetadata?.collectAsState() ?: remember { mutableStateOf(null) })

    val recentHistory by viewModel.recentHistorySongs.collectAsStateWithLifecycle()
    val recentlyPlayed by viewModel.recentlyPlayed.collectAsStateWithLifecycle()
    val mostPlayed by viewModel.mostPlayedSongsForHome.collectAsStateWithLifecycle()
    val recommended by viewModel.userRecommendedSongs.collectAsStateWithLifecycle()

    var sourceFilter by remember { mutableStateOf(WheelSource.ALL) }
    var darkPorcelain by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }

    val tracks = remember(sourceFilter, recentHistory, recentlyPlayed, mostPlayed, recommended) {
        val seen = HashSet<String>()
        val result = ArrayList<WheelTrack>()

        fun addLocal(list: List<Song>?) {
            list?.forEach { s ->
                if (seen.add(s.id)) result.add(WheelTrack.Local(s))
            }
        }

        fun addCatalog(list: List<SongItem>) {
            list.forEach { s ->
                if (seen.add(s.id)) result.add(WheelTrack.Catalog(s))
            }
        }

        when (sourceFilter) {
            WheelSource.ALL -> {
                addLocal(recentHistory)
                addLocal(recentlyPlayed?.filterIsInstance<Song>())
                addLocal(mostPlayed)
                addCatalog(recommended)
            }
            WheelSource.RECENT -> {
                addLocal(recentHistory)
                addLocal(recentlyPlayed?.filterIsInstance<Song>())
            }
            WheelSource.MOST_PLAYED -> addLocal(mostPlayed)
            WheelSource.RECOMMENDED -> addCatalog(recommended)
        }
        result
    }

    val scrollOffset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    var lastHapticIndex by remember { mutableIntStateOf(0) }

    LaunchedEffect(tracks.size) {
        if (tracks.isEmpty()) {
            scrollOffset.snapTo(0f)
        } else if (scrollOffset.value > tracks.lastIndex.toFloat()) {
            scrollOffset.snapTo(tracks.lastIndex.toFloat())
        }
    }

    val currentSnapIndex = scrollOffset.value.roundToInt().coerceIn(0, (tracks.size - 1).coerceAtLeast(0))
    LaunchedEffect(currentSnapIndex) {
        if (currentSnapIndex != lastHapticIndex) {
            lastHapticIndex = currentSnapIndex
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    val playTrack: (WheelTrack) -> Unit = remember(playerConnection, activeMedia) {
        { track ->
            if (playerConnection != null) {
                if (track.id == activeMedia?.id) {
                    playerConnection.togglePlayPause()
                } else {
                    when (track) {
                        is WheelTrack.Local -> playerConnection.playQueue(
                            YouTubeQueue.radio(track.song.toMediaMetadata())
                        )
                        is WheelTrack.Catalog -> playerConnection.playQueue(
                            YouTubeQueue.forSong(track.item.endpoint, track.item.toMediaMetadata())
                        )
                    }
                }
            }
        }
    }

    // Porcelain light palette matching reference design (plus optional dark porcelain mode)
    val bgTop = if (darkPorcelain) Color(0xFF0E1016) else Color(0xFFFAFBFD)
    val bgBottom = if (darkPorcelain) Color(0xFF141720) else Color(0xFFF3F5FA)
    val textPrimary = if (darkPorcelain) Color(0xFFF4F6FA) else Color(0xFF14161A)
    val textSecondary = if (darkPorcelain) Color(0xFF949AA8) else Color(0xFF8C92A0)
    val pillBg = if (darkPorcelain) Color(0xFF1D212D) else Color(0xFFFFFFFF)
    val pillBorder = if (darkPorcelain) Color(0xFF2D3344) else Color(0xFFEBEEF5)
    val btnBg = if (darkPorcelain) Color(0xFF272C3B) else Color(0xFFF7F8FC)
    val btnBorder = if (darkPorcelain) Color(0xFF394054) else Color(0xFFE3E7F0)
    val discPlaceholder = if (darkPorcelain) Color(0xFF262A36) else Color(0xFFE4E7EF)

    val bottomInset = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding()
    val itemStepPx = with(density) { 86.dp.toPx() }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(bgTop, bgBottom)))
    ) {
        // Curved radial disc wheel area
        if (tracks.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = bottomInset),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "Chưa có bài hát nào để hiển thị",
                    fontFamily = InterFontFamily,
                    fontSize = 15.sp,
                    color = textSecondary,
                )
            }
        } else {
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(top = 56.dp, bottom = bottomInset)
                    .pointerInput(tracks.size) {
                        val velocityTracker = VelocityTracker()
                        detectVerticalDragGestures(
                            onDragStart = {
                                velocityTracker.resetTracking()
                                scope.launch { scrollOffset.stop() }
                            },
                            onVerticalDrag = { change, dragAmount ->
                                change.consume()
                                velocityTracker.addPosition(change.uptimeMillis, change.position)
                                val deltaIndex = -dragAmount / itemStepPx
                                val next = (scrollOffset.value + deltaIndex).coerceIn(
                                    -0.35f,
                                    (tracks.lastIndex + 0.35f).coerceAtLeast(0f),
                                )
                                scope.launch { scrollOffset.snapTo(next) }
                            },
                            onDragEnd = {
                                val velocityY = velocityTracker.calculateVelocity().y
                                val velocityIndexPerSec = -velocityY / itemStepPx
                                val projected = scrollOffset.value + velocityIndexPerSec * 0.22f
                                val target = projected.roundToInt().coerceIn(0, tracks.lastIndex).toFloat()
                                scope.launch {
                                    scrollOffset.animateTo(
                                        targetValue = target,
                                        initialVelocity = velocityIndexPerSec.coerceIn(-18f, 18f),
                                        animationSpec = spring(
                                            dampingRatio = 0.84f,
                                            stiffness = Spring.StiffnessMediumLow,
                                        ),
                                    )
                                }
                            },
                            onDragCancel = {
                                val target = scrollOffset.value.roundToInt().coerceIn(0, tracks.lastIndex).toFloat()
                                scope.launch {
                                    scrollOffset.animateTo(
                                        targetValue = target,
                                        animationSpec = spring(
                                            dampingRatio = 0.84f,
                                            stiffness = Spring.StiffnessMediumLow,
                                        ),
                                    )
                                }
                            },
                        )
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                val centerIndex = scrollOffset.value.roundToInt().coerceIn(0, tracks.lastIndex)
                val firstVisible = (centerIndex - 4).coerceAtLeast(0)
                val lastVisible = (centerIndex + 4).coerceAtMost(tracks.lastIndex)

                for (index in firstVisible..lastVisible) {
                    val track = tracks[index]
                    val d = index - scrollOffset.value
                    val dist = abs(d)
                    val focus = (1f - dist).coerceIn(0f, 1f)
                    val alpha = (1f - (dist / 3.35f).pow(1.65f)).coerceIn(0f, 1f)
                    if (alpha <= 0.01f) continue

                    val angleDeg = -d * 13.5f
                    val dxPx = with(density) { ((d * d) * 19f).dp.toPx() }
                    val dyPx = with(density) { (sin(d * 0.245f) * 345f).dp.toPx() }
                    val scale = 1f - (dist * 0.045f).coerceAtMost(0.18f)
                    val isTrackPlaying = isPlaying && activeMedia?.id == track.id

                    PorcelainWheelRow(
                        track = track,
                        focus = focus,
                        isTrackPlaying = isTrackPlaying,
                        textPrimary = textPrimary,
                        textSecondary = textSecondary,
                        pillBg = pillBg,
                        pillBorder = pillBorder,
                        btnBg = btnBg,
                        btnBorder = btnBorder,
                        discPlaceholder = discPlaceholder,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp)
                            .zIndex(10f - dist)
                            .graphicsLayer {
                                translationX = dxPx
                                translationY = dyPx
                                rotationZ = angleDeg
                                scaleX = scale
                                scaleY = scale
                                this.alpha = alpha
                                transformOrigin = TransformOrigin(0.12f, 0.5f)
                            },
                        onClickRow = {
                            if (dist < 0.35f) {
                                playTrack(track)
                            } else {
                                scope.launch {
                                    scrollOffset.animateTo(
                                        targetValue = index.toFloat(),
                                        animationSpec = spring(
                                            dampingRatio = 0.84f,
                                            stiffness = Spring.StiffnessMediumLow,
                                        ),
                                    )
                                }
                            }
                        },
                        onClickPlay = { playTrack(track) },
                    )
                }
            }
        }

        // Top & bottom subtle porcelain mist fades matching the reference gradient
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
                .align(Alignment.TopCenter)
                .background(Brush.verticalGradient(listOf(bgTop, bgTop.copy(alpha = 0f))))
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(100.dp + bottomInset)
                .align(Alignment.BottomCenter)
                .background(Brush.verticalGradient(listOf(bgBottom.copy(alpha = 0f), bgBottom)))
        )

        // Minimal top header: "Explore" on the left, "•••" menu on the right
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 24.dp, vertical = 14.dp)
                .align(Alignment.TopCenter),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Explore",
                fontFamily = InterFontFamily,
                fontWeight = FontWeight.Bold,
                fontSize = 24.sp,
                letterSpacing = (-0.5).sp,
                color = textPrimary,
            )

            Box {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { menuExpanded = true }
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    repeat(3) {
                        Box(
                            modifier = Modifier
                                .size(4.dp)
                                .clip(CircleShape)
                                .background(textPrimary)
                        )
                    }
                }

                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    WheelSource.entries.forEach { src ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = if (src == sourceFilter) "✓ ${src.label}" else src.label,
                                    fontFamily = InterFontFamily,
                                )
                            },
                            onClick = {
                                sourceFilter = src
                                menuExpanded = false
                                scope.launch { scrollOffset.snapTo(0f) }
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = if (darkPorcelain) "Nền Trắng sứ (Light)" else "Nền Tối (Dark)",
                                fontFamily = InterFontFamily,
                            )
                        },
                        onClick = {
                            darkPorcelain = !darkPorcelain
                            menuExpanded = false
                        },
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "Chuyển về Trang chủ gốc",
                                fontFamily = InterFontFamily,
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onSwitchClassic()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PorcelainWheelRow(
    track: WheelTrack,
    focus: Float,
    isTrackPlaying: Boolean,
    textPrimary: Color,
    textSecondary: Color,
    pillBg: Color,
    pillBorder: Color,
    btnBg: Color,
    btnBorder: Color,
    discPlaceholder: Color,
    modifier: Modifier = Modifier,
    onClickRow: () -> Unit,
    onClickPlay: () -> Unit,
) {
    val context = LocalContext.current
    val pillShape = RoundedCornerShape(42.dp)
    val spinRotation = if (isTrackPlaying) {
        val infinite = rememberInfiniteTransition(label = "discSpin")
        infinite.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 12_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "discAngle",
        ).value
    } else {
        0f
    }

    val interactionSource = remember { MutableInteractionSource() }

    Row(
        modifier = modifier
            .height(74.dp)
            .shadow(
                elevation = (16f * focus).dp,
                shape = pillShape,
                clip = false,
                ambientColor = Color(0x2A5E6A88),
                spotColor = Color(0x365E6A88),
            )
            .clip(pillShape)
            .background(pillBg.copy(alpha = focus))
            .border(
                width = if (focus > 0.05f) 1.dp else 0.dp,
                color = pillBorder.copy(alpha = focus),
                shape = pillShape,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClickRow,
            )
            .padding(start = 6.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Circular vinyl disc cover
        Box(
            modifier = Modifier
                .size(62.dp)
                .shadow(
                    elevation = 6.dp,
                    shape = CircleShape,
                    ambientColor = Color(0x22000000),
                    spotColor = Color(0x28000000),
                )
                .clip(CircleShape)
                .background(discPlaceholder)
                .border(1.5.dp, Color.White.copy(alpha = 0.85f), CircleShape)
                .graphicsLayer { rotationZ = spinRotation },
            contentAlignment = Alignment.Center,
        ) {
            AsyncImage(
                model = ImageRequest.Builder(context)
                    .data(track.thumbnailUrl)
                    .build(),
                contentDescription = track.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            // Subtle vinyl spindle hole
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.78f))
                    .border(1.dp, Color(0x33000000), CircleShape)
            )
        }

        Spacer(modifier = Modifier.width(14.dp))

        // Song title & artist
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = track.title,
                fontFamily = InterFontFamily,
                fontWeight = if (focus > 0.5f) FontWeight.SemiBold else FontWeight.Medium,
                fontSize = 15.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = textPrimary,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = track.artist,
                fontFamily = InterFontFamily,
                fontWeight = FontWeight.Normal,
                fontSize = 12.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = textSecondary,
            )
        }

        // Tactile Play / Pause pill button visible on focused center card
        if (focus > 0.05f) {
            Spacer(modifier = Modifier.width(10.dp))
            Box(
                modifier = Modifier
                    .graphicsLayer {
                        alpha = focus
                        scaleX = 0.88f + 0.12f * focus
                        scaleY = 0.88f + 0.12f * focus
                    }
                    .shadow(
                        elevation = (4f * focus).dp,
                        shape = RoundedCornerShape(50),
                        ambientColor = Color(0x18000000),
                        spotColor = Color(0x20000000),
                    )
                    .clip(RoundedCornerShape(50))
                    .background(btnBg)
                    .border(1.dp, btnBorder, RoundedCornerShape(50))
                    .clickable(onClick = onClickPlay)
                    .padding(horizontal = 18.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = if (isTrackPlaying) "Pause" else "Play",
                    fontFamily = InterFontFamily,
                    fontWeight = FontWeight.Medium,
                    fontSize = 12.5.sp,
                    color = textPrimary,
                )
            }
        }
    }
}
