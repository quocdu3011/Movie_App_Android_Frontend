package com.example.movieapp.feature.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.movieapp.core.common.Result
import com.example.movieapp.domain.model.Movie
import com.example.movieapp.domain.store.CurrentProfileStore
import com.example.movieapp.domain.usecase.BrowseMoviesUseCase
import com.example.movieapp.domain.usecase.SearchMoviesUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(FlowPreview::class)
@HiltViewModel
class SearchViewModel @Inject constructor(
    private val searchMoviesUseCase: SearchMoviesUseCase,
    private val browseMoviesUseCase: BrowseMoviesUseCase,
    private val currentProfileStore: CurrentProfileStore,
    private val searchHistoryStorage: SearchHistoryStorage
) : ViewModel() {

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _filter = MutableStateFlow(SearchFilter())
    val filter: StateFlow<SearchFilter> = _filter.asStateFlow()

    private val _uiState = MutableStateFlow<SearchUiState>(SearchUiState.Idle)
    val uiState: StateFlow<SearchUiState> = _uiState.asStateFlow()

    val searchHistory: StateFlow<List<String>> = searchHistoryStorage.getHistory()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private var searchJob: Job? = null

    init {
        _query
            .debounce(300)
            .distinctUntilChanged()
            .onEach { q ->
                if (q.isNotBlank()) searchHistoryStorage.addQuery(q)
                loadFirstPage()
            }
            .launchIn(viewModelScope)

        searchHistory.onEach { history ->
            if (_query.value.isBlank() && !_filter.value.isActive) {
                _uiState.value = SearchUiState.History(history)
            }
        }.launchIn(viewModelScope)
    }

    fun onQueryChanged(newQuery: String) {
        _query.value = newQuery
        if (newQuery.isBlank() && !_filter.value.isActive) loadFirstPage()
    }

    fun onFilterChanged(newFilter: SearchFilter) {
        _filter.value = newFilter
        loadFirstPage()
    }

    fun retry() = loadFirstPage()

    fun onHistoryItemClick(historyQuery: String) = onQueryChanged(historyQuery)

    fun onRemoveHistoryItem(historyQuery: String) {
        viewModelScope.launch {
            searchHistoryStorage.removeQuery(historyQuery)
        }
    }

    fun onClearHistory() {
        viewModelScope.launch {
            searchHistoryStorage.clearHistory()
        }
    }

    fun loadMore() {
        val currentState = _uiState.value
        if (currentState !is SearchUiState.Success || !currentState.canLoadMore || currentState.isLoadingMore) {
            return
        }

        _uiState.value = currentState.copy(isLoadingMore = true)
        // Dùng chung searchJob: đổi từ khóa sẽ hủy trang đang tải, tránh kết quả cũ ghi đè kết quả mới.
        searchJob = viewModelScope.launch {
            val nextPage = currentState.page + 1
            _uiState.value = when (val result = fetch(nextPage)) {
                is Result.Success -> currentState.copy(
                    // Danh mục có thể đổi giữa hai lần gọi; id trùng sẽ làm LazyGrid crash.
                    movies = (currentState.movies + result.data).distinctBy { it.id },
                    page = nextPage,
                    canLoadMore = result.data.size >= PAGE_SIZE
                )
                is Result.Error -> currentState
            }
        }
    }

    private fun loadFirstPage() {
        searchJob?.cancel()
        val browse = _filter.value.isActive
        if (_query.value.isBlank() && !browse) {
            _uiState.value = SearchUiState.History(searchHistory.value)
            return
        }
        searchJob = viewModelScope.launch {
            _uiState.value = SearchUiState.Loading
            _uiState.value = when (val result = fetch(page = 1)) {
                is Result.Success -> SearchUiState.Success(
                    movies = result.data.distinctBy { it.id },
                    page = 1,
                    canLoadMore = result.data.size >= PAGE_SIZE,
                    isBrowseMode = browse
                )
                is Result.Error -> SearchUiState.Error(
                    message = result.message,
                    code = result.code,
                    requestId = result.requestId
                )
            }
        }
    }

    private suspend fun fetch(page: Int): Result<List<Movie>> {
        val profileId = currentProfileStore.currentProfileId.value
        val q = _query.value.trim()
        val f = _filter.value
        if (!f.isActive) {
            return searchMoviesUseCase(q = q, page = page, pageSize = PAGE_SIZE, profileId = profileId)
        }
        return browseMoviesUseCase(
            page = page,
            pageSize = PAGE_SIZE,
            q = q.ifBlank { null },
            genre = f.genre,
            country = f.country,
            year = f.year,
            type = f.type,
            contentKind = f.contentKind,
            sourceType = f.sourceType,
            provider = f.provider,
            sort = f.sort,
            profileId = profileId
        )
    }

    private companion object {
        const val PAGE_SIZE = 24
    }
}
