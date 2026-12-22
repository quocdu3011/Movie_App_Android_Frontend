package com.example.movieapp.feature.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.media3.ui.PlayerView
import com.example.movieapp.core.player.PlayerManager
import com.example.movieapp.core.player.PlayerState
import com.example.movieapp.core.ui.component.ErrorView
import com.example.movieapp.core.ui.component.LoadingIndicator
import com.example.movieapp.core.ui.component.ResumeConfirmDialog
import com.example.movieapp.core.ui.theme.DarkSurface
import com.example.movieapp.core.ui.theme.PrimaryCoral
import com.example.movieapp.core.ui.theme.TextPrimaryDark
import com.example.movieapp.core.ui.theme.TextSecondaryDark
import com.example.movieapp.domain.model.PlayableItem
import com.example.movieapp.domain.model.displayLabel
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerScreen(
    movieId: String,
    playableId: String,
    sourceItemId: String,
    profileId: String,
    viewModel: PlayerViewModel,
    onBackClick: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val playerState by viewModel.playerManager.playerState.collectAsState()
    val videoHeights by viewModel.playerManager.videoHeights.collectAsState()
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    // Screen Orientation & Fullscreen Immersive System Bars Management
    DisposableEffect(Unit) {
        val activity = context.findActivity()
        val window = activity?.window

        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        if (window != null) {
            WindowInsetsControllerCompat(window, window.decorView).apply {
                hide(WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        }

        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            if (window != null) {
                WindowInsetsControllerCompat(window, window.decorView).show(WindowInsetsCompat.Type.systemBars())
                // Trả độ sáng về mức hệ thống sau khi người dùng vuốt chỉnh trong player.
                window.attributes = window.attributes.apply {
                    screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                }
            }
        }
    }

    val exitPlayer = {
        viewModel.finishSession(StopReason.NormalStop)
        onBackClick()
    }

    LaunchedEffect(uiState.isFinished) {
        if (uiState.isFinished) onBackClick()
    }

    // Tạm dừng khi rời app; ViewModel tự đóng phiên nếu rời quá lâu.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> viewModel.onBackground()
                Lifecycle.Event.ON_RESUME -> viewModel.onForeground()
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    DisposableEffect(viewModel) {
        onDispose { viewModel.finishSession(StopReason.NormalStop) }
    }

    LaunchedEffect(movieId, playableId, sourceItemId, profileId) {
        viewModel.startPlayback(movieId, playableId, sourceItemId, profileId)
    }

    BackHandler(onBack = exitPlayer)

    // UI Overlay state
    var isControlsVisible by remember { mutableStateOf(true) }
    var isScrubbing by remember { mutableStateOf(false) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showQualitySheet by remember { mutableStateOf(false) }
    var showEpisodesSheet by remember { mutableStateOf(false) }

    // Gesture indicator overlays state
    var brightnessPercent by remember { mutableFloatStateOf(-1f) }
    var volumePercent by remember { mutableFloatStateOf(-1f) }

    // Seek accumulation state for double taps
    var accumulatedSeekSeconds by remember { mutableIntStateOf(0) }
    var seekOverlaySide by remember { mutableStateOf<String?>(null) } // "left" or "right"
    var lastDoubleTapTimestamp by remember { mutableLongStateOf(0L) }

    // Auto-hide controls timer
    LaunchedEffect(isControlsVisible, isScrubbing, playerState) {
        if (isControlsVisible && !isScrubbing && playerState is PlayerState.Playing) {
            delay(4000)
            isControlsVisible = false
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
        contentAlignment = Alignment.Center
    ) {
        // Player View
        if (uiState.session != null && !uiState.showResumeDialog) {
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        player = viewModel.playerManager.getPlayer()
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        useController = false
                    }
                },
                update = { playerView ->
                    playerView.player = viewModel.playerManager.getPlayer()
                    playerView.keepScreenOn = playerState is PlayerState.Playing || playerState is PlayerState.Buffering
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        // Gesture Detection Overlay Box
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = {
                            isControlsVisible = !isControlsVisible
                        },
                        onDoubleTap = { offset ->
                            val isLeft = offset.x < size.width / 2f
                            val now = System.currentTimeMillis()
                            val side = if (isLeft) "left" else "right"

                            if (side == seekOverlaySide && (now - lastDoubleTapTimestamp) < 1200) {
                                accumulatedSeekSeconds += if (isLeft) -10 else 10
                            } else {
                                accumulatedSeekSeconds = if (isLeft) -10 else 10
                                seekOverlaySide = side
                            }
                            lastDoubleTapTimestamp = now

                            viewModel.seekRelative((if (isLeft) -10_000L else 10_000L))

                            coroutineScope.launch {
                                delay(1200)
                                if (System.currentTimeMillis() - lastDoubleTapTimestamp >= 1000) {
                                    seekOverlaySide = null
                                    accumulatedSeekSeconds = 0
                                }
                            }
                        }
                    )
                }
                .pointerInput(Unit) {
                    val activity = context.findActivity()
                    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                    var adjustsBrightness = false
                    // Cộng dồn dạng số thực: âm lượng chỉ có ~15 nấc nên làm tròn từng sự kiện sẽ mất phần lẻ.
                    var level = 0f

                    detectVerticalDragGestures(
                        onDragStart = { start ->
                            adjustsBrightness = start.x < size.width / 2f && activity != null
                            level = if (adjustsBrightness) {
                                activity!!.window.attributes.screenBrightness.takeIf { it >= 0 } ?: 0.5f
                            } else {
                                audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() /
                                        audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                            }
                        },
                        onDragEnd = {
                            coroutineScope.launch {
                                delay(800)
                                brightnessPercent = -1f
                                volumePercent = -1f
                            }
                        },
                        onDragCancel = {
                            brightnessPercent = -1f
                            volumePercent = -1f
                        },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            level = (level - dragAmount / (size.height * 0.7f)).coerceIn(0f, 1f)

                            if (adjustsBrightness) {
                                brightnessPercent = level.coerceAtLeast(0.05f)
                                activity!!.window.apply {
                                    attributes = attributes.apply { screenBrightness = brightnessPercent }
                                }
                            } else {
                                val maxVolume = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                audioManager.setStreamVolume(
                                    AudioManager.STREAM_MUSIC,
                                    (level * maxVolume).roundToInt(),
                                    0
                                )
                                volumePercent = level
                            }
                        }
                    )
                }
        )

        if (brightnessPercent >= 0f) {
            LevelIndicator(
                text = "Độ sáng ${(brightnessPercent * 100).toInt()}%",
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 48.dp)
            )
        }

        if (volumePercent >= 0f) {
            LevelIndicator(
                text = "Âm lượng ${(volumePercent * 100).toInt()}%",
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 48.dp)
            )
        }

        // Overlay Indicator: Double-Tap Seek Accumulation
        if (seekOverlaySide != null) {
            Box(
                modifier = Modifier
                    .align(if (seekOverlaySide == "left") Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 64.dp)
                    .background(PrimaryCoral.copy(alpha = 0.85f), CircleShape)
                    .padding(horizontal = 24.dp, vertical = 16.dp)
            ) {
                Text(
                    text = if (accumulatedSeekSeconds > 0) "+${accumulatedSeekSeconds}s" else "${accumulatedSeekSeconds}s",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp
                )
            }
        }

        // Custom Player Controls Overlay
        AnimatedVisibility(
            visible = isControlsVisible,
            enter = fadeIn(),
            exit = fadeOut()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.5f))
            ) {
                // Top Bar: Back Button & Title
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = exitPlayer
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Quay lại",
                            tint = Color.White
                        )
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    Column {
                        Text(
                            text = uiState.movieTitle.ifBlank { "Đang phát" },
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 16.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (uiState.episodeTitle.isNotBlank()) {
                            Text(
                                text = uiState.episodeTitle,
                                color = TextSecondaryDark,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Center Controls: Tua lùi 10s | Play/Pause | Tua tới 10s
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(36.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Tua lùi 10s
                    IconButton(
                        onClick = { viewModel.seekRelative(-10_000L) },
                        modifier = Modifier
                            .size(52.dp)
                            .background(Color.Black.copy(alpha = 0.4f), CircleShape)
                    ) {
                        Text(
                            text = "-10s",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                    }

                    // Play / Pause
                    IconButton(
                        onClick = {
                            if (playerState is PlayerState.Playing) {
                                viewModel.playerManager.pause()
                            } else {
                                viewModel.playerManager.play()
                            }
                        },
                        modifier = Modifier
                            .size(68.dp)
                            .background(PrimaryCoral, CircleShape)
                    ) {
                        val isPlaying = playerState is PlayerState.Playing
                        Icon(
                            painter = painterResource(if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play),
                            contentDescription = if (isPlaying) "Tạm dừng" else "Phát",
                            tint = Color.White,
                            modifier = Modifier.size(40.dp)
                        )
                    }

                    // Tua tới 10s
                    IconButton(
                        onClick = { viewModel.seekRelative(10_000L) },
                        modifier = Modifier
                            .size(52.dp)
                            .background(Color.Black.copy(alpha = 0.4f), CircleShape)
                    ) {
                        Text(
                            text = "+10s",
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                    }
                }

                // Bottom Bar Controls & Progress Slider
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter)
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    SeekBar(
                        playerManager = viewModel.playerManager,
                        onScrubbingChange = { isScrubbing = it }
                    )

                    // Controls Row Below Progress Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Left side controls: Tập trước | Tốc độ | Độ phân giải
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // Tập trước
                            EpisodeButton(
                                iconRes = R.drawable.ic_skip_previous,
                                description = "Tập trước",
                                item = uiState.previousPlayableItem,
                                onClick = viewModel::playEpisode
                            )

                            // Tốc độ phim
                            TextButton(
                                onClick = { showSpeedSheet = true }
                            ) {
                                Text(
                                    text = "Tốc độ ${uiState.currentSpeed}x",
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            // Độ phân giải: chỉ hiện khi luồng có nhiều mức để chọn
                            if (videoHeights.size > 1) {
                                TextButton(
                                    onClick = { showQualitySheet = true }
                                ) {
                                    Text(
                                        text = qualityLabel(uiState.currentQuality),
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                        }

                        // Right side controls: Danh sách tập | Tập tiếp theo
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // Danh sách tập
                            if (uiState.playableItems.size > 1) {
                                IconButton(
                                    onClick = { showEpisodesSheet = true }
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.List,
                                        contentDescription = "Danh sách tập",
                                        tint = Color.White
                                    )
                                }
                            }

                            // Tập tiếp theo
                            EpisodeButton(
                                iconRes = R.drawable.ic_skip_next,
                                description = "Tập tiếp theo",
                                item = uiState.nextPlayableItem,
                                onClick = viewModel::playEpisode
                            )
                        }
                    }
                }
            }
        }

        // Resume confirm dialog
        if (uiState.showResumeDialog) {
            ResumeConfirmDialog(
                resumePositionSeconds = uiState.resumePositionSeconds,
                onConfirm = { resume ->
                    viewModel.onResumeConfirmed(resume)
                }
            )
        }

        // Loading indicator
        if (uiState.isLoading || playerState is PlayerState.Buffering) {
            LoadingIndicator()
        }

        // Error View
        if (uiState.errorMessage != null && !uiState.showResumeDialog) {
            ErrorView(
                message = uiState.errorMessage ?: "Không thể kết nối",
                onRetry = viewModel::retry
            )
        }

        // Bottom Sheet: Playback Speed Selection
        if (showSpeedSheet) {
            OptionSheet(
                title = "Tốc độ phát",
                options = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f),
                selected = uiState.currentSpeed,
                label = { "${it}x" },
                onSelected = viewModel::setSpeed,
                onDismiss = { showSpeedSheet = false }
            )
        }

        // Bottom Sheet: Quality Selection
        if (showQualitySheet) {
            OptionSheet(
                title = "Độ phân giải",
                options = listOf(null) + videoHeights,
                selected = uiState.currentQuality,
                label = ::qualityLabel,
                onSelected = viewModel::setQuality,
                onDismiss = { showQualitySheet = false }
            )
        }

        // Bottom Sheet: Episodes List Selection
        if (showEpisodesSheet) {
            EpisodesSelectionSheet(
                playableItems = uiState.playableItems,
                currentPlayableId = uiState.currentPlayableId,
                onEpisodeSelected = { item ->
                    showEpisodesSheet = false
                    viewModel.playEpisode(item)
                },
                onDismiss = { showEpisodesSheet = false }
            )
        }
    }
}

private fun qualityLabel(height: Int?): String = if (height == null) "Tự động" else "${height}p"

@Composable
private fun LevelIndicator(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        color = Color.White,
        fontWeight = FontWeight.Bold,
        fontSize = 16.sp,
        modifier = modifier
            .background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(12.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp)
    )
}

@Composable
private fun EpisodeButton(
    @DrawableRes iconRes: Int,
    description: String,
    item: PlayableItem?,
    onClick: (PlayableItem) -> Unit
) {
    IconButton(onClick = { item?.let(onClick) }, enabled = item != null) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = description,
            tint = Color.White.copy(alpha = if (item != null) 1f else 0.3f)
        )
    }
}

/** Giữ vị trí phát trong composable riêng để nhịp cập nhật 500ms không vẽ lại cả màn hình. */
@Composable
private fun SeekBar(
    playerManager: PlayerManager,
    onScrubbingChange: (Boolean) -> Unit
) {
    var positionSec by remember { mutableIntStateOf(0) }
    var durationSec by remember { mutableIntStateOf(0) }
    var scrubFraction by remember { mutableStateOf<Float?>(null) }

    LaunchedEffect(playerManager) {
        while (true) {
            positionSec = playerManager.currentPositionSeconds()
            durationSec = playerManager.durationSeconds() ?: 0
            delay(500)
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = formatTime(scrubFraction?.let { (it * durationSec).toInt() } ?: positionSec),
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )

        Slider(
            value = scrubFraction
                ?: if (durationSec > 0) (positionSec.toFloat() / durationSec).coerceIn(0f, 1f) else 0f,
            enabled = durationSec > 0,
            onValueChange = {
                scrubFraction = it
                onScrubbingChange(true)
            },
            // Chỉ seek khi thả tay: seek theo từng pixel khiến HLS tải lại liên tục.
            onValueChangeFinished = {
                scrubFraction?.let {
                    positionSec = (it * durationSec).toInt()
                    playerManager.seekTo(positionSec * 1000L)
                }
                scrubFraction = null
                onScrubbingChange(false)
            },
            colors = SliderDefaults.colors(
                thumbColor = PrimaryCoral,
                activeTrackColor = PrimaryCoral,
                inactiveTrackColor = Color.White.copy(alpha = 0.3f)
            ),
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 8.dp)
                .semantics { contentDescription = "Vị trí phát" }
        )

        Text(
            text = formatTime(durationSec),
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> OptionSheet(
    title: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelected: (T) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = DarkSurface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
        ) {
            item {
                Text(
                    text = title,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimaryDark,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
            }
            items(options) { option ->
                Text(
                    text = label(option),
                    color = if (option == selected) PrimaryCoral else TextPrimaryDark,
                    fontWeight = if (option == selected) FontWeight.Bold else FontWeight.Normal,
                    fontSize = 16.sp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectable(selected = option == selected) {
                            onSelected(option)
                            onDismiss()
                        }
                        .padding(vertical = 12.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EpisodesSelectionSheet(
    playableItems: List<PlayableItem>,
    currentPlayableId: String,
    onEpisodeSelected: (PlayableItem) -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = DarkSurface,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Text(
                text = "Danh sách tập phim",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = TextPrimaryDark,
                modifier = Modifier.padding(bottom = 12.dp)
            )
            LazyColumn(
                state = rememberLazyListState(
                    initialFirstVisibleItemIndex = playableItems.indexOfFirst { it.id == currentPlayableId }.coerceAtLeast(0)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(280.dp)
            ) {
                items(playableItems) { item ->
                    val isCurrent = item.id == currentPlayableId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onEpisodeSelected(item) }
                            .background(
                                if (isCurrent) PrimaryCoral.copy(alpha = 0.15f) else Color.Transparent,
                                RoundedCornerShape(8.dp)
                            )
                            .padding(horizontal = 12.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = item.displayLabel,
                            color = if (isCurrent) PrimaryCoral else TextPrimaryDark,
                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                            fontSize = 15.sp
                        )
                        if (isCurrent) {
                            Text(
                                text = "Đang phát",
                                color = PrimaryCoral,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }
        }
    }
}

// Helper function to convert seconds to MM:SS or HH:MM:SS
private fun formatTime(seconds: Int): String {
    if (seconds <= 0) return "00:00"
    val hrs = seconds / 3600
    val mins = (seconds % 3600) / 60
    val secs = seconds % 60
    return if (hrs > 0) {
        String.format("%02d:%02d:%02d", hrs, mins, secs)
    } else {
        String.format("%02d:%02d", mins, secs)
    }
}

// Helper function to find Activity from Context
private fun Context.findActivity(): Activity? {
    var ctx = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}
