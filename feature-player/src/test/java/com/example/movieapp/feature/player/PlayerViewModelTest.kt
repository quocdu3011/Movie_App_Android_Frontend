package com.example.movieapp.feature.player

import com.example.movieapp.domain.model.Movie
import com.example.movieapp.domain.model.MovieDetail
import com.example.movieapp.domain.model.PlayableItem
import com.example.movieapp.domain.model.SourceItem
import java.io.IOException
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import androidx.lifecycle.ViewModelStore
import com.example.movieapp.core.common.Result
import com.example.movieapp.core.player.PlayerManager
import com.example.movieapp.core.player.PlayerState
import com.example.movieapp.domain.model.MediaAuth
import com.example.movieapp.domain.model.PlaybackEventAck
import com.example.movieapp.domain.model.PlaybackHeartbeat
import com.example.movieapp.domain.model.PlaybackProgressAck
import com.example.movieapp.domain.model.PlaybackSession
import com.example.movieapp.domain.store.CurrentProfileStore
import com.example.movieapp.domain.usecase.CreatePlaybackSessionUseCase
import com.example.movieapp.domain.usecase.GetMovieDetailUseCase
import com.example.movieapp.domain.usecase.GetProfilesUseCase
import com.example.movieapp.domain.usecase.RenewMediaAuthUseCase
import com.example.movieapp.domain.usecase.SendHeartbeatUseCase
import com.example.movieapp.domain.usecase.SendPlaybackEventUseCase
import com.example.movieapp.domain.usecase.SendProgressUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var playbackCompletionScope: CoroutineScope
    private val playerStateFlow = MutableStateFlow<PlayerState>(PlayerState.Idle)
    private val playerManager = mockk<PlayerManager>(relaxed = true) {
        every { playerState } returns playerStateFlow
        every { currentPositionSeconds() } returns 10
        every { durationSeconds() } returns 100
    }

    private val createSessionUseCase = mockk<CreatePlaybackSessionUseCase>()
    private val heartbeatUseCase = mockk<SendHeartbeatUseCase>()
    private val progressUseCase = mockk<SendProgressUseCase>()
    private val eventUseCase = mockk<SendPlaybackEventUseCase>()
    private val renewMediaAuthUseCase = mockk<RenewMediaAuthUseCase>()
    private val currentProfileStore = mockk<CurrentProfileStore>(relaxed = true) {
        every { currentProfileId } returns MutableStateFlow("550e8400-e29b-41d4-a716-446655440000")
    }
    private val getProfilesUseCase = mockk<GetProfilesUseCase>(relaxed = true)
    private val getMovieDetailUseCase = mockk<GetMovieDetailUseCase>(relaxed = true)

    private lateinit var viewModel: PlayerViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        playbackCompletionScope = CoroutineScope(SupervisorJob() + testDispatcher)
        coEvery { progressUseCase(any(), any(), any(), any()) } returns Result.Success(
            PlaybackProgressAck(sessionId = "s1", accepted = true, applied = true)
        )
        coEvery { eventUseCase(any(), any(), any(), any(), any()) } returns Result.Success(
            PlaybackEventAck(sessionId = "s1", eventId = "e1", duplicate = false, state = "playing", qualified = false)
        )
        coEvery { heartbeatUseCase(any()) } returns Result.Success(
            PlaybackHeartbeat(sessionId = "s1", leaseExpiresAt = "2026-12-31T23:59:59Z")
        )
    }

    @After
    fun tearDown() {
        playbackCompletionScope.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `startPlayback handles resumeNeedsConfirmation`() = runTest {
        val session = PlaybackSession(
            sessionId = "sess-1", playableId = "p1", sourceItemId = "src1", sourceType = "owned",
            protocol = "hls", playbackUrl = "http://stream.m3u8", leaseExpiresAt = "2026-12-31T23:59:59Z",
            resumePositionSeconds = 120, resumeNeedsConfirmation = true, urlExpiresAt = ""
        )
        coEvery { createSessionUseCase(any(), any(), any(), any(), any()) } returns Result.Success(session)

        viewModel = PlayerViewModel(
            playerManager, createSessionUseCase,
            heartbeatUseCase, progressUseCase, eventUseCase, renewMediaAuthUseCase,
            currentProfileStore, getProfilesUseCase, getMovieDetailUseCase, playbackCompletionScope
        )
        viewModel.startPlayback("m1", "p1", "src1", "550e8400-e29b-41d4-a716-446655440000")
        testDispatcher.scheduler.runCurrent()

        assertTrue(viewModel.uiState.value.showResumeDialog)
        assertEquals(120, viewModel.uiState.value.resumePositionSeconds)
    }

    @Test
    fun `finishSession is idempotent and sends progress before stopped event`() = runTest {
        val session = PlaybackSession(
            sessionId = "sess-1", playableId = "p1", sourceItemId = "src1", sourceType = "third_party",
            protocol = "hls", playbackUrl = "http://stream.m3u8", leaseExpiresAt = "2026-12-31T23:59:59Z",
            resumePositionSeconds = 0, resumeNeedsConfirmation = false, urlExpiresAt = ""
        )
        coEvery { createSessionUseCase(any(), any(), any(), any(), any()) } returns Result.Success(session)

        viewModel = PlayerViewModel(
            playerManager, createSessionUseCase,
            heartbeatUseCase, progressUseCase, eventUseCase, renewMediaAuthUseCase,
            currentProfileStore, getProfilesUseCase, getMovieDetailUseCase, playbackCompletionScope
        )
        viewModel.startPlayback("m1", "p1", "src1", "550e8400-e29b-41d4-a716-446655440000")
        testDispatcher.scheduler.runCurrent()

        viewModel.finishSession(StopReason.NormalStop)
        testDispatcher.scheduler.runCurrent()

        assertTrue(viewModel.terminalSent)

        // Verify progress is called BEFORE stopped event
        coVerifyOrder {
            progressUseCase("sess-1", seq = "1", positionSeconds = 10, durationSeconds = 100)
            eventUseCase("sess-1", any(), type = "stopped", playedSeconds = any(), reasonCode = null)
        }

        // Call again to verify idempotency
        viewModel.finishSession(StopReason.NormalStop)
        testDispatcher.scheduler.runCurrent()

        // seq should not increase further
        assertEquals(1L, viewModel.seq)
    }

    @Test
    fun `heartbeat rejection triggers finishSession with LeaseRejected`() = runTest {
        val session = PlaybackSession(
            sessionId = "sess-1", playableId = "p1", sourceItemId = "src1", sourceType = "third_party",
            protocol = "hls", playbackUrl = "http://stream.m3u8", leaseExpiresAt = "2026-12-31T23:59:59Z",
            resumePositionSeconds = 0, resumeNeedsConfirmation = false, urlExpiresAt = ""
        )
        coEvery { createSessionUseCase(any(), any(), any(), any(), any()) } returns Result.Success(session)
        coEvery { heartbeatUseCase("sess-1") } returns Result.Error(code = "401", message = "Lease expired")

        viewModel = PlayerViewModel(
            playerManager, createSessionUseCase,
            heartbeatUseCase, progressUseCase, eventUseCase, renewMediaAuthUseCase,
            currentProfileStore, getProfilesUseCase, getMovieDetailUseCase, playbackCompletionScope
        )
        viewModel.startPlayback("m1", "p1", "src1", "550e8400-e29b-41d4-a716-446655440000")
        testDispatcher.scheduler.runCurrent()

        // Fast-forward 30 seconds for heartbeat loop
        testDispatcher.scheduler.advanceTimeBy(30_000)
        testDispatcher.scheduler.runCurrent()

        assertTrue(viewModel.terminalSent)
    }

    @Test
    fun `ViewModel clearing still sends stopped event`() = runTest {
        val session = PlaybackSession(
            sessionId = "sess-1", playableId = "p1", sourceItemId = "src1", sourceType = "third_party",
            protocol = "hls", playbackUrl = "http://stream.m3u8", leaseExpiresAt = "2026-12-31T23:59:59Z",
            resumePositionSeconds = 0, resumeNeedsConfirmation = false, urlExpiresAt = ""
        )
        coEvery { createSessionUseCase(any(), any(), any(), any(), any()) } returns Result.Success(session)
        viewModel = PlayerViewModel(
            playerManager, createSessionUseCase,
            heartbeatUseCase, progressUseCase, eventUseCase, renewMediaAuthUseCase,
            currentProfileStore, getProfilesUseCase, getMovieDetailUseCase, playbackCompletionScope
        )
        val store = ViewModelStore().apply { put("player", viewModel) }

        viewModel.startPlayback("m1", "p1", "src1", "550e8400-e29b-41d4-a716-446655440000")
        testDispatcher.scheduler.runCurrent()
        store.clear()
        testDispatcher.scheduler.runCurrent()

        assertTrue(viewModel.terminalSent)
        coVerifyOrder {
            progressUseCase("sess-1", seq = "1", positionSeconds = 10, durationSeconds = 100)
            eventUseCase("sess-1", any(), type = "stopped", playedSeconds = any(), reasonCode = null)
        }
    }

    @Test
    fun `progress failure does not prevent terminal event`() = runTest {
        val session = PlaybackSession(
            sessionId = "sess-1", playableId = "p1", sourceItemId = "src1", sourceType = "third_party",
            protocol = "hls", playbackUrl = "http://stream.m3u8", leaseExpiresAt = "2026-12-31T23:59:59Z",
            resumePositionSeconds = 0, resumeNeedsConfirmation = false, urlExpiresAt = ""
        )
        coEvery { createSessionUseCase(any(), any(), any(), any(), any()) } returns Result.Success(session)
        coEvery { progressUseCase("sess-1", any(), any(), any()) } throws IllegalStateException("offline")
        viewModel = PlayerViewModel(
            playerManager, createSessionUseCase,
            heartbeatUseCase, progressUseCase, eventUseCase, renewMediaAuthUseCase,
            currentProfileStore, getProfilesUseCase, getMovieDetailUseCase, playbackCompletionScope
        )

        viewModel.startPlayback("m1", "p1", "src1", "550e8400-e29b-41d4-a716-446655440000")
        testDispatcher.scheduler.runCurrent()
        viewModel.finishSession(StopReason.NormalStop)
        testDispatcher.scheduler.runCurrent()

        coVerify { eventUseCase.invoke("sess-1", any(), type = "stopped", playedSeconds = any(), reasonCode = null) }
    }

    private fun session(id: String) = PlaybackSession(
        sessionId = id, playableId = "p", sourceItemId = "src", sourceType = "third_party",
        protocol = "hls", playbackUrl = "http://stream.m3u8", leaseExpiresAt = "2026-12-31T23:59:59Z",
        resumePositionSeconds = 0, resumeNeedsConfirmation = false, urlExpiresAt = ""
    )

    /** Hai tập, mỗi tập có nguồn riêng trên server A và B; bắt đầu phát tập 1 ở server B. */
    private fun startSeries() {
        val movie = Movie(
            id = "m1", title = "Series", type = "series", contentKind = "film", status = "published",
            accessTier = "free", isKidsSafe = true, averageRating = 0.0, version = "1", createdAt = "", updatedAt = ""
        )
        fun source(item: String, playable: String, server: String) = SourceItem(
            id = "content-source", sourceType = "third_party", sourceStatus = "available",
            sourceItemId = item, playableId = playable, serverKey = server
        )
        coEvery { getMovieDetailUseCase(any(), any()) } returns Result.Success(
            MovieDetail(
                movie = movie,
                playableItems = listOf(
                    PlayableItem(id = "p1", kind = "episode", label = "Tập 1", sortOrder = 1),
                    PlayableItem(id = "p2", kind = "episode", label = "Tập 2", sortOrder = 2)
                ),
                sources = listOf(
                    source("a1", "p1", "A"), source("b1", "p1", "B"),
                    source("a2", "p2", "A"), source("b2", "p2", "B")
                )
            )
        )
        coEvery { createSessionUseCase(any(), any(), "p1", any(), any()) } returns Result.Success(session("sess-1"))
        coEvery { createSessionUseCase(any(), any(), "p2", any(), any()) } returns Result.Success(session("sess-2"))
        viewModel = PlayerViewModel(
            playerManager, createSessionUseCase, heartbeatUseCase, progressUseCase, eventUseCase,
            renewMediaAuthUseCase, currentProfileStore, getProfilesUseCase, getMovieDetailUseCase,
            playbackCompletionScope
        )
        viewModel.startPlayback("m1", "p1", "b1", "550e8400-e29b-41d4-a716-446655440000")
        testDispatcher.scheduler.runCurrent()
    }

    @Test
    fun `playEpisode closes old session then opens new one with the episode's own source`() = runTest {
        startSeries()

        viewModel.playEpisode(viewModel.uiState.value.nextPlayableItem!!)
        testDispatcher.scheduler.runCurrent()

        coVerifyOrder {
            eventUseCase("sess-1", any(), type = "stopped", playedSeconds = any(), reasonCode = null)
            createSessionUseCase(any(), "m1", "p2", "b2", any())
        }
        assertFalse(viewModel.terminalSent)

        testDispatcher.scheduler.advanceTimeBy(30_000)
        testDispatcher.scheduler.runCurrent()
        coVerify { heartbeatUseCase("sess-2") }
        viewModel.finishSession(StopReason.NormalStop)
    }

    @Test
    fun `playback end plays next episode and finishes after the last one`() = runTest {
        startSeries()

        playerStateFlow.value = PlayerState.Ended
        testDispatcher.scheduler.runCurrent()
        playerStateFlow.value = PlayerState.Idle
        coVerify { createSessionUseCase(any(), "m1", "p2", "b2", any()) }

        testDispatcher.scheduler.runCurrent()
        playerStateFlow.value = PlayerState.Ended
        testDispatcher.scheduler.runCurrent()
        assertTrue(viewModel.uiState.value.isFinished)
    }

    @Test
    fun `transient heartbeat error keeps session alive`() = runTest {
        startSeries()
        coEvery { heartbeatUseCase("sess-1") } returns
                Result.Error(code = "CLIENT_ERROR", message = "", throwable = IOException())

        testDispatcher.scheduler.advanceTimeBy(65_000)
        testDispatcher.scheduler.runCurrent()

        assertFalse(viewModel.terminalSent)
        coVerify(exactly = 2) { heartbeatUseCase("sess-1") }
        viewModel.finishSession(StopReason.NormalStop)
    }

    @Test
    fun `player error is shown and can be retried`() = runTest {
        startSeries()

        playerStateFlow.value = PlayerState.Error()
        testDispatcher.scheduler.runCurrent()
        assertNotNull(viewModel.uiState.value.errorMessage)

        playerStateFlow.value = PlayerState.Idle
        viewModel.retry()
        testDispatcher.scheduler.runCurrent()
        assertNull(viewModel.uiState.value.errorMessage)
        coVerify(exactly = 2) { createSessionUseCase(any(), "m1", "p1", "b1", any()) }
        viewModel.finishSession(StopReason.NormalStop)
    }

    @Test
    fun `leaving app for 90s closes session but a short absence does not`() = runTest {
        startSeries()

        viewModel.onBackground()
        testDispatcher.scheduler.advanceTimeBy(80_000)
        viewModel.onForeground()
        testDispatcher.scheduler.advanceTimeBy(20_000)
        testDispatcher.scheduler.runCurrent()
        assertFalse(viewModel.terminalSent)

        viewModel.onBackground()
        testDispatcher.scheduler.advanceTimeBy(90_001)
        testDispatcher.scheduler.runCurrent()
        assertTrue(viewModel.terminalSent)
        assertTrue(viewModel.uiState.value.isFinished)
    }
}
