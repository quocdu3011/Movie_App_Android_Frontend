package com.example.movieapp.feature.detail

import com.example.movieapp.core.common.Result
import com.example.movieapp.domain.model.HistoryItem
import com.example.movieapp.domain.model.Movie
import com.example.movieapp.domain.model.MovieDetail
import com.example.movieapp.domain.model.PlayableItem
import com.example.movieapp.domain.model.SourceItem
import com.example.movieapp.domain.store.CurrentProfileStore
import com.example.movieapp.domain.usecase.GetFavoritesUseCase
import com.example.movieapp.domain.usecase.GetMovieDetailUseCase
import com.example.movieapp.domain.usecase.GetWatchHistoryUseCase
import com.example.movieapp.domain.usecase.ToggleFavoriteUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MovieDetailViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val profileIdFlow = MutableStateFlow<String?>("profile-123")
    private val currentProfileStore = mockk<CurrentProfileStore> {
        coEvery { currentProfileId } returns profileIdFlow
    }
    private val getMovieDetailUseCase = mockk<GetMovieDetailUseCase>()
    private val toggleFavoriteUseCase = mockk<ToggleFavoriteUseCase>()
    private val getFavoritesUseCase = mockk<GetFavoritesUseCase>()
    private val getWatchHistoryUseCase = mockk<GetWatchHistoryUseCase>()

    private lateinit var viewModel: MovieDetailViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        coEvery { getFavoritesUseCase("profile-123") } returns Result.Success(emptyList())
        coEvery { getWatchHistoryUseCase("profile-123") } returns Result.Success(emptyList())
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `loadMovieDetail filters valid sources correctly`() = runTest {
        val movie = Movie(
            id = "m1", title = "Series 1", type = "series", contentKind = "film",
            status = "published", accessTier = "free", isKidsSafe = true, averageRating = 8.0,
            version = "1", createdAt = "", updatedAt = ""
        )
        val playables = listOf(
            PlayableItem(id = "p1", kind = "episode", seasonNumber = 1, episodeNumber = 1, label = "Ep 1", sortOrder = 1)
        )
        val sources = listOf(
            SourceItem(id = "s1", sourceType = "owned", sourceStatus = "available", sourceItemId = "src-item-123", playableId = "p1"),
            SourceItem(id = "s2", sourceType = "owned", sourceStatus = "unavailable", sourceItemId = "src-item-456", playableId = "p1"),
            SourceItem(id = "s3", sourceType = "owned", sourceStatus = "available", sourceItemId = null, playableId = "p1")
        )
        val detail = MovieDetail(movie = movie, playableItems = playables, sources = sources)

        coEvery { getMovieDetailUseCase("m1", "profile-123") } returns Result.Success(detail)

        viewModel = MovieDetailViewModel(
            getMovieDetailUseCase,
            toggleFavoriteUseCase,
            getFavoritesUseCase,
            getWatchHistoryUseCase,
            currentProfileStore
        )
        viewModel.loadMovieDetail("m1")
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals(1, state.availableSources.size)
        assertEquals("s1", state.availableSources[0].id)
        assertEquals("src-item-123", state.selectedSourceItem?.sourceItemId)
    }

    @Test
    fun `loadMovieDetail detects watch history and sets continuePlayableItem`() = runTest {
        val movie = Movie(
            id = "m1", title = "Series 1", type = "series", contentKind = "film",
            status = "published", accessTier = "free", isKidsSafe = true, averageRating = 8.0,
            version = "1", createdAt = "", updatedAt = ""
        )
        val playables = listOf(
            PlayableItem(id = "p1", kind = "episode", seasonNumber = 1, episodeNumber = 1, label = "Tập 1", sortOrder = 1),
            PlayableItem(id = "p2", kind = "episode", seasonNumber = 1, episodeNumber = 2, label = "Tập 2", sortOrder = 2)
        )
        val sources = listOf(
            SourceItem(id = "s1", sourceType = "owned", sourceStatus = "available", sourceItemId = "src-item-1", playableId = "p1"),
            SourceItem(id = "s2", sourceType = "owned", sourceStatus = "available", sourceItemId = "src-item-2", playableId = "p2")
        )
        val detail = MovieDetail(movie = movie, playableItems = playables, sources = sources)

        val historyItem = HistoryItem(
            movieId = "m1", playableId = "p2", sourceItemId = "src-item-2", positionSeconds = 300, durationSeconds = 1200, updatedAt = "2026-01-01T00:00:00Z"
        )
        coEvery { getWatchHistoryUseCase("profile-123") } returns Result.Success(listOf(historyItem))
        coEvery { getMovieDetailUseCase("m1", "profile-123") } returns Result.Success(detail)

        viewModel = MovieDetailViewModel(
            getMovieDetailUseCase,
            toggleFavoriteUseCase,
            getFavoritesUseCase,
            getWatchHistoryUseCase,
            currentProfileStore
        )
        viewModel.loadMovieDetail("m1")
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertNotNull(state.continuePlayableItem)
        assertEquals("p2", state.continuePlayableItem?.id)
        assertEquals("src-item-2", state.continueSourceItem?.sourceItemId)
    }

    @Test
    fun `toggleFavorite invokes ToggleFavoriteUseCase`() = runTest {
        val movie = Movie(
            id = "m1", title = "Movie 1", type = "movie", contentKind = "film",
            status = "published", accessTier = "free", isKidsSafe = true, averageRating = 8.0,
            version = "1", createdAt = "", updatedAt = ""
        )
        val detail = MovieDetail(movie = movie)
        coEvery { getMovieDetailUseCase("m1", "profile-123") } returns Result.Success(detail)
        coEvery { toggleFavoriteUseCase("profile-123", "m1", false) } returns Result.Success(Unit)

        viewModel = MovieDetailViewModel(
            getMovieDetailUseCase,
            toggleFavoriteUseCase,
            getFavoritesUseCase,
            getWatchHistoryUseCase,
            currentProfileStore
        )
        viewModel.loadMovieDetail("m1")
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.toggleFavorite()
        testDispatcher.scheduler.advanceUntilIdle()

        coVerify { toggleFavoriteUseCase("profile-123", "m1", false) }
        assertTrue(viewModel.uiState.value.isFavorite)
    }

    @Test
    fun `continue uses the server from history and reload keeps the user's selection`() = runTest {
        val movie = Movie(
            id = "m1", title = "Series 1", type = "series", contentKind = "film",
            status = "published", accessTier = "free", isKidsSafe = true, averageRating = 8.0,
            version = "1", createdAt = "", updatedAt = ""
        )
        // Nhiều server chung một content source id, chỉ sourceItemId là duy nhất
        fun source(item: String, playable: String) = SourceItem(
            id = "content-source", sourceType = "third_party", sourceStatus = "available",
            sourceItemId = item, playableId = playable
        )
        val episode2 = PlayableItem(id = "p2", kind = "episode", seasonNumber = 1, label = "Tập 2", sortOrder = 2)
        val detail = MovieDetail(
            movie = movie,
            playableItems = listOf(
                PlayableItem(id = "p1", kind = "episode", seasonNumber = 1, label = "Tập 1", sortOrder = 1),
                episode2
            ),
            sources = listOf(source("a1", "p1"), source("a2", "p2"), source("b2", "p2"))
        )
        coEvery { getMovieDetailUseCase("m1", "profile-123") } returns Result.Success(detail)
        coEvery { getWatchHistoryUseCase("profile-123") } returns Result.Success(
            listOf(HistoryItem("m1", "p2", "b2", positionSeconds = 1, durationSeconds = 2, updatedAt = ""))
        )
        viewModel = MovieDetailViewModel(
            getMovieDetailUseCase, toggleFavoriteUseCase, getFavoritesUseCase, getWatchHistoryUseCase,
            currentProfileStore
        )
        viewModel.loadMovieDetail("m1")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("b2", viewModel.uiState.value.continueSourceItem?.sourceItemId)
        assertEquals("p1", viewModel.uiState.value.selectedPlayableItem?.id)

        viewModel.selectPlayableItem(episode2)
        viewModel.selectSourceItem(source("b2", "p2"))
        viewModel.loadMovieDetail("m1")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals("p2", viewModel.uiState.value.selectedPlayableItem?.id)
        assertEquals("b2", viewModel.uiState.value.selectedSourceItem?.sourceItemId)
    }
}
