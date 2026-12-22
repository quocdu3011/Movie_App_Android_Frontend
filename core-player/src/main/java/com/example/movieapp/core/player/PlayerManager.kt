package com.example.movieapp.core.player

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import com.example.movieapp.core.network.di.MediaClient
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * PlayerManager wraps Media3 ExoPlayer for HLS and media playback.
 *
 * IMPORTANT SECURITY REQUIREMENT:
 * PlayerManager MUST receive a qualified `@MediaClient` OkHttpClient injected from outside.
 * This client has NO AuthInterceptor or TokenAuthenticator attached, ensuring that:
 * 1. Bearer JWT tokens are NEVER leaked to third-party CDN or media servers.
 * 2. Media 401 Unauthorized responses do NOT trigger refresh token rotation API calls.
 * 3. It shares the exact same CookieJar instance with BackendApiClient to handle HttpOnly session cookies for owned HLS streams.
 */
@Singleton
class PlayerManager @Inject constructor(
    @ApplicationContext private val context: Context,
    @param:MediaClient val mediaHttpClient: OkHttpClient
) {
    private var exoPlayer: ExoPlayer? = null

    private val _playerState = MutableStateFlow<PlayerState>(PlayerState.Idle)
    val playerState: StateFlow<PlayerState> = _playerState.asStateFlow()

    private val _videoHeights = MutableStateFlow<List<Int>>(emptyList())

    /** Các độ phân giải (chiều cao) mà luồng đang phát thực sự có, cao nhất trước. */
    val videoHeights: StateFlow<List<Int>> = _videoHeights.asStateFlow()

    private val listener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            updatePlayerState()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            updatePlayerState()
        }

        override fun onTracksChanged(tracks: Tracks) {
            _videoHeights.value = tracks.groups
                .filter { it.type == C.TRACK_TYPE_VIDEO }
                .flatMap { group ->
                    (0 until group.length).filter(group::isTrackSupported).map { group.getTrackFormat(it).height }
                }
                .filter { it > 0 }
                .distinct()
                .sortedDescending()
        }

        override fun onPlayerError(error: PlaybackException) {
            _playerState.value = PlayerState.Error(error)
        }
    }

    @OptIn(UnstableApi::class)
    fun prepare(playbackUrl: String, startPositionMs: Long = 0L) {
        val player = getOrCreatePlayer()

        val dataSourceFactory = OkHttpDataSource.Factory(mediaHttpClient)
        val mediaSource = HlsMediaSource.Factory(dataSourceFactory)
            .createMediaSource(MediaItem.fromUri(playbackUrl))

        player.setMediaSource(mediaSource)
        player.prepare()
        if (startPositionMs > 0) {
            player.seekTo(startPositionMs)
        }
    }

    fun play() {
        exoPlayer?.play()
    }

    fun pause() {
        exoPlayer?.pause()
    }

    fun seekTo(positionMs: Long) {
        exoPlayer?.seekTo(positionMs)
    }

    fun seekBy(deltaMs: Long) {
        val player = exoPlayer ?: return
        val maxPos = player.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        val newPos = (player.currentPosition + deltaMs).coerceIn(0L, maxPos)
        player.seekTo(newPos)
    }

    fun setPlaybackSpeed(speed: Float) {
        exoPlayer?.playbackParameters = androidx.media3.common.PlaybackParameters(speed)
    }

    /** null = tự động theo băng thông. */
    fun setVideoHeight(height: Int?) {
        val player = exoPlayer ?: return
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearVideoSizeConstraints()
            .apply {
                if (height != null) {
                    setMinVideoSize(0, height)
                    setMaxVideoSize(Int.MAX_VALUE, height)
                }
            }
            .build()
    }

    fun release() {
        exoPlayer?.removeListener(listener)
        exoPlayer?.release()
        exoPlayer = null
        _playerState.value = PlayerState.Idle
        _videoHeights.value = emptyList()
    }

    fun currentPositionSeconds(): Int {
        val currentMs = exoPlayer?.currentPosition ?: 0L
        return (currentMs / 1000).toInt()
    }

    fun durationSeconds(): Int? {
        val durationMs = exoPlayer?.duration ?: return null
        if (durationMs <= 0 || durationMs == C.TIME_UNSET) return null
        return (durationMs / 1000).toInt()
    }

    fun getPlayer(): Player? = exoPlayer

    private fun getOrCreatePlayer(): ExoPlayer {
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        return exoPlayer ?: ExoPlayer.Builder(context)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { newPlayer ->
                newPlayer.addListener(listener)
                exoPlayer = newPlayer
            }
    }

    private fun updatePlayerState() {
        val player = exoPlayer ?: run {
            _playerState.value = PlayerState.Idle
            return
        }

        if (player.playerError != null) {
            _playerState.value = PlayerState.Error(player.playerError)
            return
        }

        _playerState.value = when (player.playbackState) {
            Player.STATE_IDLE -> PlayerState.Idle
            Player.STATE_BUFFERING -> PlayerState.Buffering
            Player.STATE_ENDED -> PlayerState.Ended
            Player.STATE_READY -> if (player.isPlaying) PlayerState.Playing else PlayerState.Paused
            else -> PlayerState.Idle
        }
    }
}
