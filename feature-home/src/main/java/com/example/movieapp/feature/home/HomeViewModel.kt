package com.example.movieapp.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.movieapp.core.common.Result
import com.example.movieapp.domain.store.CurrentProfileStore
import com.example.movieapp.domain.model.HomeSection
import com.example.movieapp.domain.usecase.GetPersonalizedHomeUseCase
import com.example.movieapp.domain.usecase.GetProfilesUseCase
import com.example.movieapp.domain.usecase.GetPublicHomeUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val currentProfileStore: CurrentProfileStore,
    private val getPublicHomeUseCase: GetPublicHomeUseCase,
    private val getPersonalizedHomeUseCase: GetPersonalizedHomeUseCase,
    private val getProfilesUseCase: GetProfilesUseCase
) : ViewModel() {

    private val _uiState = MutableStateFlow<HomeUiState>(HomeUiState.Loading)
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    private var loadJob: Job? = null

    init {
        observeCurrentProfile()
    }

    private fun observeCurrentProfile() {
        viewModelScope.launch {
            currentProfileStore.currentProfileId.collectLatest { profileId ->
                loadHomeData(profileId)
            }
        }
    }

    fun refresh() {
        loadHomeData(currentProfileStore.currentProfileId.value)
    }

    /** Làm mới ngầm khi quay lại màn hình, để "Tiếp tục xem" khớp với tiến độ vừa xem. */
    fun onScreenShown() {
        val state = _uiState.value
        if (state is HomeUiState.Public || state is HomeUiState.Personalized) {
            loadHomeData(currentProfileStore.currentProfileId.value, silent = true)
        }
    }

    private fun loadHomeData(profileId: String?, silent: Boolean = false) {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            if (!silent) _uiState.value = HomeUiState.Loading
            if (profileId == null) {
                when (val result = getPublicHomeUseCase()) {
                    is Result.Success -> {
                        _uiState.value = HomeUiState.Public(result.data)
                    }
                    is Result.Error -> if (!silent) {
                        _uiState.value = HomeUiState.Error(result.message, result.requestId)
                    }
                }
            } else {
                val categories = async { loadCategories(profileId) }
                when (val result = getPersonalizedHomeUseCase(profileId)) {
                    is Result.Success -> {
                        val sections = mergeSections(result.data.sections, categories.await())
                        _uiState.value = HomeUiState.Personalized(result.data.copy(sections = sections))
                    }
                    is Result.Error -> if (!silent) {
                        _uiState.value = HomeUiState.Error(result.message, result.requestId)
                    }
                }
            }
        }
    }

    /** /home không trả danh mục, nên lấy từ trang chủ công khai. Lỗi ở đây không được làm hỏng trang chủ. */
    private suspend fun loadCategories(profileId: String): List<HomeSection> = coroutineScope {
        val profiles = async { (getProfilesUseCase() as? Result.Success)?.data }
        val sections = (getPublicHomeUseCase() as? Result.Success)?.data?.sections.orEmpty()
        // Trang chủ công khai không lọc theo hồ sơ; chưa biết chắc là người lớn thì coi như trẻ em.
        val isKids = profiles.await()?.firstOrNull { it.id == profileId }?.isKids ?: true
        if (!isKids) {
            sections
        } else {
            sections.filterIsInstance<HomeSection.Other>()
                .map { section -> section.copy(items = section.items.filter { it.isKidsSafe }) }
        }
    }

    private fun mergeSections(personal: List<HomeSection>, categories: List<HomeSection>): List<HomeSection> {
        val hasNewReleases = personal.any { it is HomeSection.CatalogNewReleases && it.items.isNotEmpty() }
        val shownTypes = personal.filterIsInstance<HomeSection.Other>().filter { it.items.isNotEmpty() }.map { it.type }
        return personal + categories.filterNot {
            it is HomeSection.Other && (it.type in shownTypes || (hasNewReleases && it.type == "new_releases"))
        }
    }
}
