package com.example.movieapp.feature.search

import kotlinx.coroutines.delay
import com.example.movieapp.core.common.Result
import com.example.movieapp.domain.model.Movie
import com.example.movieapp.domain.store.CurrentProfileStore
import com.example.movieapp.domain.usecase.BrowseMoviesUseCase
import com.example.movieapp.domain.usecase.SearchMoviesUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private val searchMoviesUseCase = mockk<SearchMoviesUseCase>()
    private val browseMoviesUseCase = mockk<BrowseMoviesUseCase>()
    private val currentProfileStore = mockk<CurrentProfileStore>()
    private val searchHistoryStorage = mockk<SearchHistoryStorage>(relaxed = true)

    private val profileIdFlow = MutableStateFlow<String?>("p1")
    private lateinit var viewModel: SearchViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        every { currentProfileStore.currentProfileId } returns profileIdFlow
        every { searchHistoryStorage.getHistory() } returns flowOf(listOf("Action", "Comedy"))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `onQueryChanged debounces and calls SearchMoviesUseCase`() = runTest {
        val movies = listOf(
            Movie(
                id = "m1", title = "Action Movie", originTitle = "Action Movie",
                description = "", posterUrl = "", backdropUrl = "", releaseYear = 2024,
                type = "movie", contentKind = "movie", status = "published",
                accessTier = "free", isKidsSafe = true, averageRating = 8.5,
                publishedAt = "", version = "1", createdAt = "", updatedAt = ""
            )
        )
        coEvery { searchMoviesUseCase("Action", 1, 24, "p1") } returns Result.Success(movies)

        viewModel = SearchViewModel(
            searchMoviesUseCase, browseMoviesUseCase, currentProfileStore, searchHistoryStorage
        )
        testDispatcher.scheduler.runCurrent()

        viewModel.onQueryChanged("Action")
        advanceTimeBy(100)
        testDispatcher.scheduler.runCurrent()

        advanceTimeBy(250)
        testDispatcher.scheduler.runCurrent()

        assertTrue(viewModel.uiState.value is SearchUiState.Success)
        val state = viewModel.uiState.value as SearchUiState.Success
        assertEquals("m1", state.movies.first().id)
        coVerify { searchHistoryStorage.addQuery("Action") }
    }

    @Test
    fun `onFilterChanged calls BrowseMoviesUseCase`() = runTest {
        val movies = listOf(
            Movie(
                id = "m2", title = "Filter Movie", originTitle = "Filter Movie",
                description = "", posterUrl = "", backdropUrl = "", releaseYear = 2024,
                type = "series", contentKind = "series", status = "published",
                accessTier = "free", isKidsSafe = true, averageRating = 8.0,
                publishedAt = "", version = "1", createdAt = "", updatedAt = ""
            )
        )
        coEvery { browseMoviesUseCase(page = 1, pageSize = 24, type = "series", profileId = "p1") } returns Result.Success(movies)

        viewModel = SearchViewModel(
            searchMoviesUseCase, browseMoviesUseCase, currentProfileStore, searchHistoryStorage
        )
        testDispatcher.scheduler.runCurrent()

        viewModel.onFilterChanged(SearchFilter(type = "series"))
        testDispatcher.scheduler.runCurrent()

        assertTrue(viewModel.uiState.value is SearchUiState.Success)
        val state = viewModel.uiState.value as SearchUiState.Success
        assertTrue(state.isBrowseMode)
        assertEquals("m2", state.movies.first().id)
    }

    @Test
    fun `onClearHistory delegates to storage`() = runTest {
        viewModel = SearchViewModel(
            searchMoviesUseCase, browseMoviesUseCase, currentProfileStore, searchHistoryStorage
        )
        testDispatcher.scheduler.runCurrent()

        viewModel.onClearHistory()
        testDispatcher.scheduler.runCurrent()

        coVerify { searchHistoryStorage.clearHistory() }
    }

    private fun movies(range: IntRange) = range.map {
        Movie(
            id = "m$it", title = "", type = "movie", contentKind = "film", status = "published", accessTier = "free",
            isKidsSafe = true, averageRating = 0.0, version = "1", createdAt = "", updatedAt = ""
        )
    }

    @Test
    fun `loadMore drops duplicate ids and is cancelled by a new search`() = runTest {
        coEvery { searchMoviesUseCase("a", 1, 24, "p1") } returns Result.Success(movies(1..24))
        coEvery { searchMoviesUseCase("a", 2, 24, "p1") } returns Result.Success(movies(24..47))
        coEvery { searchMoviesUseCase("a", 3, 24, "p1") } coAnswers {
            delay(5_000)
            Result.Success(movies(100..123))
        }
        coEvery { searchMoviesUseCase("b", 1, 24, "p1") } returns Result.Success(movies(200..201))
        viewModel = SearchViewModel(
            searchMoviesUseCase, browseMoviesUseCase, currentProfileStore, searchHistoryStorage
        )

        viewModel.onQueryChanged("a")
        testDispatcher.scheduler.advanceUntilIdle()
        viewModel.loadMore()
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(47, (viewModel.uiState.value as SearchUiState.Success).movies.size)

        viewModel.loadMore()
        testDispatcher.scheduler.runCurrent()
        viewModel.onQueryChanged("b")
        testDispatcher.scheduler.advanceUntilIdle()
        assertEquals(listOf("m200", "m201"), (viewModel.uiState.value as SearchUiState.Success).movies.map { it.id })
    }

    @Test
    fun `retry repeats a failed search`() = runTest {
        coEvery { searchMoviesUseCase("a", 1, 24, "p1") } returnsMany listOf(
            Result.Error(code = "CLIENT_ERROR", message = ""),
            Result.Success(movies(1..1))
        )
        viewModel = SearchViewModel(
            searchMoviesUseCase, browseMoviesUseCase, currentProfileStore, searchHistoryStorage
        )
        viewModel.onQueryChanged("a")
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value is SearchUiState.Error)

        viewModel.retry()
        testDispatcher.scheduler.advanceUntilIdle()
        assertTrue(viewModel.uiState.value is SearchUiState.Success)
    }
}
