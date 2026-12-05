package com.ammar.wallflow.data.rating

import android.content.Context
import com.ammar.wallflow.data.offline.OfflineFavoritesStore
import com.ammar.wallflow.data.repository.FavoritesRepository
import com.ammar.wallflow.model.Source
import com.ammar.wallflow.model.Wallpaper
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val MAX_STARS = 5
const val RECENT_LIMIT = 10
/** Sets before a rated favorite is removed. 5 stars have no limit. */
val DEFAULT_LIMITS: Map<Int, Int> = mapOf(1 to 2, 2 to 3, 3 to 5, 4 to 10)

fun ratingKey(source: Source, id: String) = "${source.name}:$id"

/**
 * When true, auto wallpaper picks only offline copies while any exist. When false (default),
 * it picks from every favorite, using the offline copy when there is one.
 */
fun offlineOnly(context: Context): Boolean =
    context.getSharedPreferences("auto_wallpaper_extra", Context.MODE_PRIVATE).getBoolean("offline_only", false)

fun setOfflineOnly(context: Context, enabled: Boolean) {
    context.getSharedPreferences("auto_wallpaper_extra", Context.MODE_PRIVATE)
        .edit().putBoolean("offline_only", enabled).apply()
}

/** How many more sets a wallpaper survives: null when it is never removed (5 stars or unrated). */
fun setsLeft(entry: RatingEntry?, limits: Map<Int, Int>): Int? {
    val stars = entry?.stars ?: 0
    val limit = limits[stars] ?: return null
    return (limit - (entry?.sets ?: 0)).coerceAtLeast(0)
}

@Serializable
data class RatingEntry(val stars: Int = 0, val sets: Int = 0)

@Serializable
data class RecentSet(
    val source: String,
    val id: String,
    val preview: String? = null,
    val setAt: Long = 0L,
)

@Serializable
data class RatingFile(
    val ratings: Map<String, RatingEntry> = emptyMap(),
    val recent: List<RecentSet> = emptyList(),
    val limits: Map<Int, Int> = DEFAULT_LIMITS,
)

/**
 * Star ratings from 1 to 5 and the last [RECENT_LIMIT] set wallpapers. A 1-star favorite is
 * removed from favorites and from its offline copy once it has been set enough times for its stars
 * (see [RatingFile.limits]). 5 stars are never removed.
 */
@Singleton
class WallpaperRatingStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val favoritesRepository: FavoritesRepository,
    private val offlineFavoritesStore: OfflineFavoritesStore,
) {
    private val file = File(context.filesDir, "wallpaper_ratings.json")
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    private fun read(): RatingFile = runCatching {
        json.decodeFromString<RatingFile>(file.readText())
    }.getOrDefault(RatingFile())

    private suspend fun <T> locked(block: (RatingFile) -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock { block(read()) }
    }

    private suspend fun update(block: (RatingFile) -> RatingFile) {
        withContext(Dispatchers.IO) {
            mutex.withLock { file.writeText(json.encodeToString(RatingFile.serializer(), block(read()))) }
        }
    }

    suspend fun allRatings(): Map<String, Int> =
        locked { data -> data.ratings.mapValues { it.value.stars } }

    suspend fun recent(): List<RecentSet> = locked { it.recent }

    suspend fun limits(): Map<Int, Int> = locked { it.limits }

    /** Stars and set counts for every rated or set wallpaper. */
    suspend fun entries(): Map<String, RatingEntry> = locked { it.ratings }

    /**
     * Saves the image file of a wallpaper that was just set as its offline copy, and makes it a
     * favorite, so it can be rated, picked and removed like other offline copies.
     */
    suspend fun saveOffline(source: Source, id: String, fileUri: android.net.Uri, fileName: String): Boolean {
        val saved = withContext(Dispatchers.IO) {
            runCatching {
                val target = File(offlineFavoritesStore.directory(context), fileName)
                if (!(target.exists() && target.length() > 0)) {
                    context.contentResolver.openInputStream(fileUri)?.use { input ->
                        target.outputStream().use { input.copyTo(it) }
                    } ?: return@runCatching false
                }
                offlineFavoritesStore.writeSource(target, source, id)
                target.length() > 0
            }.getOrDefault(false)
        }
        if (saved && source != Source.LOCAL) favoritesRepository.addFavorite(sourceId = id, source = source)
        return saved
    }

    /** Everything rated, for backups. */
    suspend fun export(): RatingFile = locked { it }

    /** Merges a backup into the current ratings. Backup values win for the same wallpaper. */
    suspend fun importData(data: RatingFile) {
        update { current ->
            current.copy(
                ratings = current.ratings + data.ratings,
                limits = current.limits + data.limits,
                recent = (data.recent + current.recent)
                    .distinctBy { it.source to it.id }
                    .sortedByDescending { it.setAt }
                    .take(RECENT_LIMIT),
            )
        }
    }

    suspend fun setLimit(stars: Int, sets: Int) {
        if (stars !in 1..4) return
        update { it.copy(limits = it.limits + (stars to sets.coerceAtLeast(1))) }
    }

    suspend fun setStars(source: Source, id: String, stars: Int) {
        val clamped = stars.coerceIn(0, MAX_STARS)
        update { data ->
            val key = ratingKey(source, id)
            val entry = data.ratings[key] ?: RatingEntry()
            data.copy(ratings = data.ratings + (key to entry.copy(stars = clamped)))
        }
        pruneIfNeeded(source, id)
    }

    /**
     * Removes a wallpaper from favorites and deletes its offline copy. An offline copy maps back
     * to the favorite it came from. Returns true when a favorite or a copy was removed.
     */
    suspend fun removeFromFavorites(source: Source, id: String): Boolean {
        val (src, sid) = withContext(Dispatchers.IO) { originalOf(source, id) }
        val wasFavorite = favoritesRepository.isFavorite(sourceId = sid, source = src)
        favoritesRepository.removeFavorite(sourceId = sid, source = src)
        val removedCopy = withContext(Dispatchers.IO) {
            val byOriginal = offlineFavoritesStore.removeByOriginal(context, src, sid)
            val direct = offlineFavoritesStore.files(context)
                .firstOrNull { android.net.Uri.fromFile(it).toString().let { u -> u == id || u == sid } }
                ?.let { offlineFavoritesStore.deleteCopy(it); true } ?: false
            byOriginal || direct
        }
        return wasFavorite || removedCopy
    }

    /** Removes one wallpaper from the recent list. */
    suspend fun removeRecent(source: Source, id: String) {
        update { data -> data.copy(recent = data.recent.filterNot { it.source == source.name && it.id == id }) }
    }

    /** The favorite behind a wallpaper: an offline copy maps back to the favorite it was saved from. */
    fun originalOf(source: Source, id: String): Pair<Source, String> {
        if (source == Source.LOCAL) {
            val path = runCatching { android.net.Uri.parse(id).path }.getOrNull()
            if (path != null) offlineFavoritesStore.originalOf(File(path))?.let { return it }
        }
        return source to id
    }

    /** Call when a wallpaper gets set. Counts the set and keeps the last [RECENT_LIMIT]. */
    suspend fun recordSet(wallpaper: Wallpaper) {
        // Offline copies count for the favorite they came from, so ratings and removal follow it.
        val (source, id) = withContext(Dispatchers.IO) { originalOf(wallpaper.source, wallpaper.id) }
        update { data ->
            val key = ratingKey(source, id)
            val entry = data.ratings[key] ?: RatingEntry()
            val set = RecentSet(
                source = source.name,
                id = id,
                preview = (wallpaper.thumbData ?: wallpaper.data).toString(),
                setAt = System.currentTimeMillis(),
            )
            val recent = (
                listOf(set) +
                    data.recent.filterNot { it.source == source.name && it.id == id }
                ).take(RECENT_LIMIT)
            data.copy(
                ratings = data.ratings + (key to entry.copy(sets = entry.sets + 1)),
                recent = recent,
            )
        }
        pruneIfNeeded(source, id)
    }

    private suspend fun pruneIfNeeded(source: Source, id: String) {
        val (sets, limit) = locked { data ->
            val entry = data.ratings[ratingKey(source, id)] ?: RatingEntry()
            entry.sets to data.limits[entry.stars]
        }
        if (limit == null || sets < limit) return
        favoritesRepository.removeFavorite(sourceId = id, source = source)
        withContext(Dispatchers.IO) { offlineFavoritesStore.removeByOriginal(context, source, id) }
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WallpaperRatingEntryPoint {
    fun ratingStore(): WallpaperRatingStore
}

fun wallpaperRatingStore(context: Context): WallpaperRatingStore =
    EntryPointAccessors.fromApplication(
        context.applicationContext,
        WallpaperRatingEntryPoint::class.java,
    ).ratingStore()
