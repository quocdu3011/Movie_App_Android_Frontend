package com.example.movieapp.feature.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.movieapp.core.common.Result
import com.example.movieapp.domain.model.PlayableItem
import com.example.movieapp.domain.model.SourceItem
import com.example.movieapp.domain.model.sourcesFor
import com.example.movieapp.domain.store.CurrentProfileStore
import com.example.movieapp.domain.usecase.GetFavoritesUseCase
import com.example.movieapp.domain.usecase.GetMovieDetailUseCase
import com.example.movieapp.domain.usecase.GetWatchHistoryUseCase
import com.example.movieapp.domain.usecase.ToggleFavoriteUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class MovieDetailViewModel @Inject constructor(
    private val getMovieDetailUseCase: GetMovieDetailUseCase,
    private val toggleFavoriteUseCase: ToggleFavoriteUseCase,
    private val getFavoritesUseCase: GetFavoritesUseCase,
    private val getWatchHistoryUseCase: GetWatchHistoryUseCase,
    private val currentProfileStore: CurrentProfileStore
) : ViewModel() {

    private val _uiState = MutableStateFlow(MovieDetailUiState())
    val uiState: StateFlow<MovieDetailUiState> = _uiState.asStateFlow()

    private var currentMovieId: String? = null

    fun loadMovieDetail(movieId: String) {
        currentMovieId = movieId
        val profileId = currentProfileStore.currentProfileId.value

        // Quay lại từ player: giữ nội dung và lựa chọn cũ, chỉ làm mới ngầm.
        val previous = _uiState.value.takeIf { it.movieDetail?.movie?.id == movieId }

        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = previous == null, profileId = profileId, errorMessage = null) }

            // Ba request độc lập nên chạy song song
            val favorites = async { profileId?.let { getFavoritesUseCase(it) } }
            val history = async { profileId?.let { getWatchHistoryUseCase(it) } }
            val result = getMovieDetailUseCase(movieId, profileId)

            (favorites.await() as? Result.Success)?.let { fav ->
                _uiState.update { state -> state.copy(isFavorite = fav.data.any { it.id == movieId }) }
            }
            val lastHistory = (history.await() as? Result.Success)?.data?.firstOrNull { it.movieId == movieId }

            when (result) {
                is Result.Success -> {
                    val detail = result.data
                    val firstPlayable = detail.playableItems
                        .minWithOrNull(compareBy({ it.seasonNumber ?: 0 }, { it.sortOrder }))

                    // Đọc lại state sau khi tải: người dùng có thể đã đổi tập trong lúc chờ.
                    val selected = _uiState.value.takeIf { previous != null }
                    val playable = detail.playableItems.firstOrNull { it.id == selected?.selectedPlayableItem?.id }
                        ?: firstPlayable
                    val available = detail.sourcesFor(playable?.id)
                    val source = available.firstOrNull { it.sourceItemId == selected?.selectedSourceItem?.sourceItemId }
                        ?: available.firstOrNull()

                    val continuePlayable = detail.playableItems.firstOrNull { it.id == lastHistory?.playableId }
                    val continueSource = continuePlayable?.let { item ->
                        val sources = detail.sourcesFor(item.id)
                        sources.firstOrNull { it.sourceItemId == lastHistory?.sourceItemId } ?: sources.firstOrNull()
                    }

                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            movieDetail = detail,
                            selectedSeasonNumber = if (detail.movie.type == "series") playable?.seasonNumber else null,
                            selectedPlayableItem = playable,
                            availableSources = available,
                            selectedSourceItem = source,
                            lastHistoryItem = lastHistory,
                            continuePlayableItem = continuePlayable,
                            continueSourceItem = continueSource
                        )
                    }
                }
                is Result.Error -> if (previous == null) {
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            errorMessage = result.message,
                            requestId = result.requestId
                        )
                    }
                }
            }
        }
    }

    fun selectSeason(seasonNumber: Int) {
        val detail = _uiState.value.movieDetail ?: return
        val seasonPlayables = detail.playableItems
            .filter { it.seasonNumber == seasonNumber }
            .sortedBy { it.sortOrder }

        val firstPlayable = seasonPlayables.firstOrNull()
        val available = detail.sourcesFor(firstPlayable?.id)

        _uiState.update {
            it.copy(
                selectedSeasonNumber = seasonNumber,
                selectedPlayableItem = firstPlayable,
                availableSources = available,
                selectedSourceItem = available.firstOrNull()
            )
        }
    }

    fun selectPlayableItem(playableItem: PlayableItem) {
        val detail = _uiState.value.movieDetail ?: return
        val available = detail.sourcesFor(playableItem.id)

        _uiState.update {
            it.copy(
                selectedPlayableItem = playableItem,
                availableSources = available,
                selectedSourceItem = available.firstOrNull()
            )
        }
    }

    fun selectSourceItem(sourceItem: SourceItem) {
        _uiState.update { it.copy(selectedSourceItem = sourceItem) }
    }

    fun toggleFavorite() {
        val movieId = currentMovieId ?: return
        val profileId = currentProfileStore.currentProfileId.value ?: return
        val currentIsFav = _uiState.value.isFavorite

        // Phản hồi ngay, hoàn tác nếu server từ chối.
        _uiState.update { it.copy(isFavorite = !currentIsFav) }
        viewModelScope.launch {
            if (toggleFavoriteUseCase(profileId, movieId, currentIsFav) is Result.Error) {
                _uiState.update { it.copy(isFavorite = currentIsFav) }
            }
        }
    }
}
