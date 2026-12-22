package com.example.movieapp.domain.model

data class GenreRef(
    val id: String,
    val name: String
)

data class CountryRef(
    val isoCode: String,
    val name: String
)

data class Movie(
    val id: String,
    val title: String,
    val originTitle: String? = null,
    val description: String? = null,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val releaseYear: Int? = null,
    val type: String,
    val contentKind: String,
    val status: String,
    val accessTier: String,
    val isKidsSafe: Boolean,
    val averageRating: Double,
    val publishedAt: String? = null,
    val version: String,
    val createdAt: String,
    val updatedAt: String
)

data class PlayableItem(
    val id: String,
    val kind: String,
    val seasonId: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val label: String,
    val sortOrder: Int,
    val durationSeconds: Int? = null,
    val archivedAt: String? = null
)

data class SourceItem(
    val id: String,
    val sourceType: String,
    val provider: String? = null,
    val sourceStatus: String,
    val sourceItemId: String? = null,
    val playableId: String? = null,
    val serverKey: String? = null,
    val serverLabel: String? = null,
    val playbackMode: String? = null
)

data class MovieDetail(
    val movie: Movie,
    val genres: List<GenreRef> = emptyList(),
    val countries: List<CountryRef> = emptyList(),
    val playableItems: List<PlayableItem> = emptyList(),
    val sources: List<SourceItem> = emptyList()
)


val PlayableItem.displayLabel: String
    get() = label.ifBlank { "Tập ${episodeNumber ?: sortOrder}" }

/** Nguồn phát dùng được cho một tập; nếu không nguồn nào khớp tập thì trả về mọi nguồn hợp lệ. */
fun MovieDetail.sourcesFor(playableId: String?): List<SourceItem> {
    val valid = sources.filter { source ->
        !source.sourceItemId.isNullOrBlank() &&
                (source.sourceStatus in listOf("available", "unknown", "active") || source.sourceStatus.isBlank())
    }
    if (playableId == null) return valid
    return valid
        .filter { it.playableId == playableId || it.playableId.isNullOrBlank() }
        .ifEmpty { valid }
}
