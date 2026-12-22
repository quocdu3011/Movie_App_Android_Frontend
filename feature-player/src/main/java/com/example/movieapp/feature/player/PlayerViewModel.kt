package com.example.movieapp.feature.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.movieapp.core.common.IdempotencyKeyGenerator
import com.example.movieapp.core.common.Result
import com.example.movieapp.core.player.PlayerManager
import com.example.movieapp.core.player.PlayerState
import com.example.movieapp.domain.model.MediaAuth
import com.example.movieapp.domain.model.MovieDetail
import com.example.movieapp.domain.model.PlayableItem
import com.example.movieapp.domain.model.PlaybackSession
import com.example.movieapp.domain.model.displayLabel
import com.example.movieapp.domain.model.sourcesFor
import com.example.movieapp.domain.store.CurrentProfileStore
import com.example.movieapp.domain.usecase.CreatePlaybackSessionUseCase
import com.example.movieapp.domain.usecase.GetMovieDetailUseCase
import com.example.movieapp.domain.usecase.GetProfilesUseCase
import com.example.movieapp.domain.usecase.RenewMediaAuthUseCase
import com.example.movieapp.domain.usecase.SendHeartbeatUseCase
import com.example.movieapp.domain.usecase.SendPlaybackEventUseCase
import com.example.movieapp.domain.usecase.SendProgressUseCase
import com.example.movieapp.feature.player.di.PlaybackCompletionScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

private data class PlaybackRequest(
    val movieId: String,
    val playableId: String,
    val sourceItemId: String,
    val profileId: String
)

@HiltViewModel
class PlayerViewModel @Inject constructor(
    val playerManager: PlayerManager,
    private val createSessionUseCase: CreatePlaybackSessionUseCase,
    private val heartbeatUseCase: SendHeartbeatUseCase,
    private val progressUseCase: SendProgressUseCase,
    private val eventUseCase: SendPlaybackEventUseCase,
    private val renewMediaAuthUseCase: RenewMediaAuthUseCase,
    private val currentProfileStore: CurrentProfileStore,
    private val getProfilesUseCase: GetProfilesUseCase,
    private val getMovieDetailUseCase: GetMovieDetailUseCase,
    @PlaybackCompletionScope private val playbackCompletionScope: CoroutineScope
) : ViewModel() {

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    var session: PlaybackSession? = null
        private set

    var seq: Long = 0L
        private set

    var playedMillis: Long = 0L
        private set

    var qualifiedSent: Boolean = false
        private set

    var startedSent: Boolean = false
        private set

    var terminalSent: Boolean = false
        private set

    private var heartbeatJob: Job? = null
    private var progressJob: Job? = null
    private var playerStateJob: Job? = null
    private var mediaAuthRenewJob: Job? = null
    private var startJob: Job? = null
    private var completionJob: Job? = null
    private var backgroundJob: Job? = null

    private var request: PlaybackRequest? = null
    private var movieDetail: MovieDetail? = null

    private var lastPlayingTimestamp: Long = 0L

    fun startPlayback(movieId: String, playableId: String, sourceItemId: String, profileId: String) {
        if (session != null) finishSession(StopReason.NormalStop)
        startJob?.cancel()
        resetSession()
        request = PlaybackRequest(movieId, playableId, sourceItemId, profileId)

        startJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isLoading = true,
                    session = null,
                    showResumeDialog = false,
                    errorMessage = null,
                    isFinished = false
                )
            }

            // Phiên cũ phải được giải phóng trước, nếu không server báo CONCURRENT_STREAM_LIMIT.
            withTimeoutOrNull(5_000) { completionJob?.join() }

            var resolvedProfileId = profileId
            if (resolvedProfileId.isBlank() || resolvedProfileId == "active" || !isValidUuid(resolvedProfileId)) {
                resolvedProfileId = currentProfileStore.currentProfileId.value ?: ""
            }
            if (resolvedProfileId.isBlank() || !isValidUuid(resolvedProfileId)) {
                when (val profResult = getProfilesUseCase()) {
                    is Result.Success -> {
                        val firstProf = profResult.data.firstOrNull()
                        if (firstProf != null) {
                            resolvedProfileId = firstProf.id
                            currentProfileStore.setProfileId(firstProf.id)
                        }
                    }
                    else -> {}
                }
            }

            fetchMovieMetadata(movieId, playableId, resolvedProfileId)

            val idempotencyKey = IdempotencyKeyGenerator.generate()

            when (val result = createSessionUseCase(resolvedProfileId, movieId, playableId, sourceItemId, idempotencyKey)) {
                is Result.Success -> {
                    session = result.data
                    _uiState.update { it.copy(isLoading = false, session = result.data) }

                    if (result.data.resumeNeedsConfirmation) {
                        _uiState.update {
                            it.copy(
                                showResumeDialog = true,
                                resumePositionSeconds = result.data.resumePositionSeconds
                            )
                        }
                    } else {
                        preparePlayer(result.data, seekTo = result.data.resumePositionSeconds)
                    }
                }
                is Result.Error -> {
                    handlePlaybackError(result)
                }
            }
        }
    }

    private fun resetSession() {
        session = null
        seq = 0L
        playedMillis = 0L
        lastPlayingTimestamp = 0L
        qualifiedSent = false
        startedSent = false
        terminalSent = false
    }

    fun retry() {
        val r = request ?: return
        startPlayback(r.movieId, r.playableId, r.sourceItemId, r.profileId)
    }

    /** Mỗi tập có sourceItemId riêng, nên phải chọn lại nguồn; ưu tiên giữ nguyên server đang xem. */
    fun playEpisode(item: PlayableItem) {
        val current = request ?: return
        val detail = movieDetail ?: return
        val currentServer = detail.sources.firstOrNull { it.sourceItemId == current.sourceItemId }?.serverKey
        val sources = detail.sourcesFor(item.id)
        val sourceItemId = (sources.firstOrNull { it.serverKey == currentServer } ?: sources.firstOrNull())?.sourceItemId
        if (sourceItemId == null) {
            finishSession(StopReason.NormalStop)
            _uiState.update { it.copy(isLoading = false, errorMessage = "Tập này chưa có nguồn phát khả dụng.") }
            return
        }
        startPlayback(current.movieId, item.id, sourceItemId, current.profileId)
    }

    fun onBackground() {
        playerManager.pause()
        if (backgroundJob?.isActive == true) return
        backgroundJob = viewModelScope.launch {
            delay(BACKGROUND_TIMEOUT_MS)
            finishSession(StopReason.NormalStop)
            _uiState.update { it.copy(isFinished = true) }
        }
    }

    fun onForeground() {
        backgroundJob?.cancel()
    }

    private fun isValidUuid(string: String): Boolean {
        return try {
            UUID.fromString(string)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun onResumeConfirmed(resume: Boolean) {
        val currentSession = session ?: return
        _uiState.update { it.copy(showResumeDialog = false) }
        val seekTo = if (resume) currentSession.resumePositionSeconds else 0
        preparePlayer(currentSession, seekTo)
    }

    private fun preparePlayer(session: PlaybackSession, seekTo: Int) {
        playerManager.prepare(session.playbackUrl, startPositionMs = seekTo * 1000L)
        // ExoPlayer được tạo mới cho mỗi phiên nên phải áp lại lựa chọn của người dùng.
        playerManager.setPlaybackSpeed(_uiState.value.currentSpeed)
        playerManager.setVideoHeight(_uiState.value.currentQuality)
        playerManager.play()

        observePlayerState()
        startHeartbeatLoop()
        startProgressLoop()

        val auth = session.mediaAuth
        if (session.sourceType == "owned" && auth != null) {
            startMediaAuthRenewLoop(auth)
        }
    }

    private fun observePlayerState() {
        playerStateJob?.cancel()
        playerStateJob = viewModelScope.launch {
            playerManager.playerState.collectLatest { state ->
                when (state) {
                    is PlayerState.Playing -> {
                        if (!startedSent) {
                            startedSent = true
                            sendEvent("started")
                        }
                        if (lastPlayingTimestamp == 0L) {
                            lastPlayingTimestamp = System.currentTimeMillis()
                        }
                    }
                    is PlayerState.Paused, is PlayerState.Buffering, is PlayerState.Idle -> {
                        updatePlayedMillis()
                    }
                    is PlayerState.Ended -> {
                        updatePlayedMillis()
                        finishSession(StopReason.PlaybackEnded)
                        val next = _uiState.value.nextPlayableItem
                        if (next != null) playEpisode(next) else _uiState.update { it.copy(isFinished = true) }
                    }
                    is PlayerState.Error -> {
                        updatePlayedMillis()
                        finishSession(StopReason.PlayerError(state.throwable?.message ?: "Player error"))
                    }
                }
            }
        }
    }

    fun updatePlayedMillis() {
        if (lastPlayingTimestamp > 0L) {
            val now = System.currentTimeMillis()
            playedMillis += (now - lastPlayingTimestamp)
            lastPlayingTimestamp = if (playerManager.playerState.value is PlayerState.Playing) now else 0L
        }
    }

    private fun startHeartbeatLoop() {
        heartbeatJob?.cancel()
        heartbeatJob = viewModelScope.launch {
            while (!terminalSent) {
                delay(30_000)
                val s = session ?: break
                val result = heartbeatUseCase(s.sessionId)
                // Mất mạng thoáng qua thì thử lại ở nhịp sau; chỉ dừng khi server thực sự từ chối.
                if (result is Result.Error && !result.isTransient) {
                    finishSession(StopReason.LeaseRejected)
                    break
                }
            }
        }
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = viewModelScope.launch {
            while (!terminalSent) {
                delay(12_000)
                val s = session ?: break
                val pos = playerManager.currentPositionSeconds()
                val dur = playerManager.durationSeconds()

                progressUseCase(s.sessionId, seq = (++seq).toString(), positionSeconds = pos, durationSeconds = dur)

                updatePlayedMillis()
                val playedSeconds = (playedMillis / 1000L).toInt()
                if (!qualifiedSent && playedSeconds >= 30) {
                    qualifiedSent = true
                    sendEvent("qualified", playedSeconds = playedSeconds)
                }
            }
        }
    }

    private fun startMediaAuthRenewLoop(mediaAuth: MediaAuth) {
        mediaAuthRenewJob?.cancel()
        mediaAuthRenewJob = viewModelScope.launch {
            var currentMediaAuth = mediaAuth
            while (!terminalSent) {
                val expiresAtMs = try {
                    Instant.parse(currentMediaAuth.expiresAt).toEpochMilli()
                } catch (_: Exception) {
                    System.currentTimeMillis() + 300_000
                }
                val delayMs = (expiresAtMs - System.currentTimeMillis() - 60_000).coerceAtLeast(10_000)
                delay(delayMs)

                val s = session ?: break
                when (val result = renewMediaAuthUseCase(s.sessionId)) {
                    is Result.Success -> {
                        currentMediaAuth = result.data
                    }
                    is Result.Error -> {
                        if (!result.isTransient) {
                            finishSession(StopReason.LeaseRejected)
                            break
                        }
                    }
                }
            }
        }
    }

    fun finishSession(reason: StopReason) {
        if (terminalSent) return
        terminalSent = true

        startJob?.cancel()
        heartbeatJob?.cancel()
        progressJob?.cancel()
        mediaAuthRenewJob?.cancel()
        playerStateJob?.cancel()

        updatePlayedMillis()
        val s = session
        val pos = playerManager.currentPositionSeconds()
        val dur = playerManager.durationSeconds()
        val finalSeq = (++seq).toString()
        val playedSeconds = (playedMillis / 1000L).toInt()
        val eventId = UUID.randomUUID().toString()
        playerManager.pause()
        playerManager.release()

        // This scope survives ViewModel.onCleared(), which otherwise cancels the terminal request.
        completionJob = playbackCompletionScope.launch {
            if (s != null) {
                // Final progress is best effort; a progress failure must not prevent lease release.
                runCatching { progressUseCase(s.sessionId, seq = finalSeq, positionSeconds = pos, durationSeconds = dur) }
                runCatching {
                    eventUseCase(
                        sessionId = s.sessionId,
                        eventId = eventId,
                        type = if (reason.isFailure) "failed" else "stopped",
                        playedSeconds = playedSeconds,
                        reasonCode = reason.code
                    )
                }
            }
        }

        val failureMessage = when (reason) {
            is StopReason.LeaseRejected -> "Phiên phát đã hết hạn. Vui lòng thử lại."
            is StopReason.PlayerError -> "Không thể phát video này. Vui lòng thử lại hoặc chọn nguồn khác."
            else -> return
        }
        _uiState.update { it.copy(isLoading = false, errorMessage = failureMessage) }
    }

    private fun sendEvent(type: String, playedSeconds: Int? = null, reasonCode: String? = null) {
        val s = session ?: return
        viewModelScope.launch {
            eventUseCase(
                sessionId = s.sessionId,
                eventId = UUID.randomUUID().toString(),
                type = type,
                playedSeconds = playedSeconds,
                reasonCode = reasonCode
            )
        }
    }

    private fun handlePlaybackError(error: Result.Error) {
        val message = when (error.code) {
            "CONCURRENT_STREAM_LIMIT" -> "Bạn đang phát tối đa số thiết bị cho phép. Vui lòng dừng một thiết bị khác trước."
            "PLAYBACK_MODE_UNSUPPORTED" -> "Nguồn này hiện chưa hỗ trợ phát trong app."
            "IDEMPOTENCY_KEY_REUSED" -> "Có lỗi khi khởi tạo phiên phát, vui lòng thử lại."
            else -> error.message
        }
        _uiState.update { it.copy(isLoading = false, errorMessage = message) }
    }

    private fun fetchMovieMetadata(movieId: String, playableId: String, profileId: String) {
        movieDetail?.takeIf { it.movie.id == movieId }?.let {
            showEpisode(it, playableId)
            return
        }
        viewModelScope.launch {
            val result = getMovieDetailUseCase(movieId, profileId)
            if (result is Result.Success) {
                movieDetail = result.data
                showEpisode(result.data, playableId)
            }
        }
    }

    private fun showEpisode(detail: MovieDetail, playableId: String) {
        // sortOrder có thể đếm lại từ đầu ở mỗi mùa
        val items = detail.playableItems.sortedWith(compareBy({ it.seasonNumber ?: 0 }, { it.sortOrder }))
        val idx = items.indexOfFirst { it.id == playableId }

        _uiState.update {
            it.copy(
                movieTitle = detail.movie.title,
                episodeTitle = items.getOrNull(idx)?.displayLabel ?: "",
                playableItems = items,
                currentPlayableId = playableId,
                previousPlayableItem = items.getOrNull(idx - 1),
                nextPlayableItem = if (idx >= 0) items.getOrNull(idx + 1) else null
            )
        }
    }

    fun setSpeed(speed: Float) {
        playerManager.setPlaybackSpeed(speed)
        _uiState.update { it.copy(currentSpeed = speed) }
    }

    /** null = tự động. */
    fun setQuality(quality: Int?) {
        playerManager.setVideoHeight(quality)
        _uiState.update { it.copy(currentQuality = quality) }
    }

    fun seekRelative(deltaMs: Long) {
        playerManager.seekBy(deltaMs)
    }

    override fun onCleared() {
        finishSession(StopReason.NormalStop)
        super.onCleared()
    }

    private companion object {
        const val BACKGROUND_TIMEOUT_MS = 90_000L
    }
}
