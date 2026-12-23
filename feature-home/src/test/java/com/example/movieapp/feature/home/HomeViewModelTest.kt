package com.example.movieapp.feature.home

import com.example.movieapp.core.common.Result
import com.example.movieapp.domain.model.CatalogHome
import com.example.movieapp.domain.model.HistoryItem
import com.example.movieapp.domain.model.HomeSection
import com.example.movieapp.domain.model.Movie
import com.example.movieapp.domain.model.PersonalizedHome
import com.example.movieapp.domain.store.CurrentProfileStore
import com.example.movieapp.domain.usecase.GetPersonalizedHomeUseCase
import com.example.movieapp.domain.usecase.GetPublicHomeUseCase
import com.example.movieapp.domain.usecase.GetProfilesUseCase
import com.example.movieapp.domain.model.Profile
import io.mockk.coEvery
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModelTest {

    private val testDispatcher = StandardTestDispatcher()
    private val profileIdFlow = MutableStateFlow<String?>(null)
    private val currentProfileStore = mockk<CurrentProfileStore> {
        coEvery { currentProfileId } returns profileIdFlow
    }
    private val getPublicHomeUseCase = mockk<GetPublicHomeUseCase>()
    private val getPersonalizedHomeUseCase = mockk<GetPersonalizedHomeUseCase>()
    private val getProfilesUseCase = mockk<GetProfilesUseCase>()

    private lateinit var viewModel: HomeViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `when profileId is null loads public home catalog`() = runTest {
        val sampleMovie = Movie(
            id = "m1", title = "Public Movie", type = "movie", contentKind = "film",
            status = "published", accessTier = "free", isKidsSafe = true, averageRating = 8.0,
            version = "1", createdAt = "", updatedAt = ""
        )
        coEvery { getPublicHomeUseCase() } returns Result.Success(
            CatalogHome(listOf(HomeSection.Other("new_releases", listOf(sampleMovie))))
        )

        viewModel = HomeViewModel(currentProfileStore, getPublicHomeUseCase, getPersonalizedHomeUseCase, getProfilesUseCase)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is HomeUiState.Public)
        val publicState = state as HomeUiState.Public
        val section = publicState.catalogHome.sections.single() as HomeSection.Other
        assertEquals("m1", section.items.single().id)
    }

    @Test
    fun `when profileId is present loads personalized home catalog`() = runTest {
        profileIdFlow.value = "profile-123"
        val historyItem = HistoryItem(
            movieId = "m2", playableId = "p1", sourceItemId = "s1",
            positionSeconds = 50, durationSeconds = 100, updatedAt = ""
        )
        // Lỗi khi lấy danh mục không được làm mất trang chủ theo hồ sơ.
        coEvery { getPublicHomeUseCase() } returns Result.Error(code = "HTTP_500", message = "x")
        coEvery { getProfilesUseCase() } returns Result.Error(code = "HTTP_500", message = "x")
        coEvery { getPersonalizedHomeUseCase("profile-123") } returns Result.Success(
            PersonalizedHome(
                profileId = "profile-123",
                sections = listOf(HomeSection.ContinueWatching(listOf(historyItem)))
            )
        )

        viewModel = HomeViewModel(currentProfileStore, getPublicHomeUseCase, getPersonalizedHomeUseCase, getProfilesUseCase)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is HomeUiState.Personalized)
        val personalizedState = state as HomeUiState.Personalized
        assertEquals("profile-123", personalizedState.personalizedHome.profileId)
        assertEquals(1, personalizedState.personalizedHome.sections.size)
        val section = personalizedState.personalizedHome.sections[0] as HomeSection.ContinueWatching
        assertEquals("m2", section.items[0].movieId)
    }

    private fun movie(id: String, kids: Boolean) = Movie(
        id = id, title = id, type = "movie", contentKind = "film", status = "published", accessTier = "free",
        isKidsSafe = kids, averageRating = 8.0, version = "1", createdAt = "", updatedAt = ""
    )

    /** Trả về các mục dạng "loại: phim,phim" hiển thị cho hồ sơ. */
    private fun sectionsFor(profiles: Result<List<Profile>>): List<String> {
        profileIdFlow.value = "p1"
        coEvery { getProfilesUseCase() } returns profiles
        coEvery { getPersonalizedHomeUseCase("p1") } returns Result.Success(
            PersonalizedHome("p1", listOf(HomeSection.CatalogNewReleases(listOf(movie("new", true)))))
        )
        coEvery { getPublicHomeUseCase() } returns Result.Success(
            CatalogHome(
                listOf(
                    HomeSection.Other("new_releases", listOf(movie("new", true))),
                    HomeSection.Other("genre:hai", listOf(movie("adult", false), movie("safe", true)))
                )
            )
        )
        viewModel = HomeViewModel(currentProfileStore, getPublicHomeUseCase, getPersonalizedHomeUseCase, getProfilesUseCase)
        testDispatcher.scheduler.advanceUntilIdle()
        return (viewModel.uiState.value as HomeUiState.Personalized).personalizedHome.sections.map {
            when (it) {
                is HomeSection.CatalogNewReleases -> "personal: " + it.items.joinToString { m -> m.id }
                is HomeSection.Other -> it.type + ": " + it.items.joinToString { m -> m.id }
                else -> "?"
            }
        }
    }

    private fun profile(isKids: Boolean) = Result.Success(listOf(Profile("p1", "A", null, isKids, "", "")))

    @Test
    fun `personalized home appends public categories without repeating new releases`() = runTest {
        assertEquals(listOf("personal: new", "genre:hai: adult, safe"), sectionsFor(profile(isKids = false)))
    }

    @Test
    fun `kids or unknown profile only gets kids safe movies`() = runTest {
        assertEquals(listOf("personal: new", "genre:hai: safe"), sectionsFor(profile(isKids = true)))
        assertEquals(listOf("personal: new", "genre:hai: safe"), sectionsFor(Result.Error(code = "X", message = "x")))
    }

    @Test
    fun `handles error gracefully`() = runTest {
        coEvery { getPublicHomeUseCase() } returns Result.Error(
            code = "HTTP_500",
            message = "Internal Server Error",
            requestId = "req-500"
        )

        viewModel = HomeViewModel(currentProfileStore, getPublicHomeUseCase, getPersonalizedHomeUseCase, getProfilesUseCase)
        testDispatcher.scheduler.advanceUntilIdle()

        val state = viewModel.uiState.value
        assertTrue(state is HomeUiState.Error)
        val errorState = state as HomeUiState.Error
        assertEquals("Internal Server Error", errorState.message)
        assertEquals("req-500", errorState.requestId)
    }
}
