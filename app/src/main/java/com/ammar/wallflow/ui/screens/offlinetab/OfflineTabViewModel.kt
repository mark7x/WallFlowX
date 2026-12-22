package com.ammar.wallflow.ui.screens.offlinetab

import android.content.Context
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ammar.wallflow.data.offline.OfflineFavoritesStore
import com.ammar.wallflow.data.offline.toOfflineLocalWallpaper
import com.ammar.wallflow.data.rating.DEFAULT_LIMITS
import com.ammar.wallflow.data.rating.RecentSet
import com.ammar.wallflow.data.rating.WallpaperRatingStore
import com.ammar.wallflow.data.rating.ratingKey
import com.ammar.wallflow.data.repository.FavoritesRepository
import com.ammar.wallflow.model.Source
import com.ammar.wallflow.model.Wallpaper
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One offline copy, with the favorite it belongs to and its rating. */
data class OfflineItem(
    val wallpaper: Wallpaper,
    val source: Source,
    val originalId: String,
    val stars: Int,
)

data class OfflineTabState(
    val items: List<OfflineItem> = emptyList(),
    val recent: List<RecentSet> = emptyList(),
    val ratings: Map<String, Int> = emptyMap(),
    val limits: Map<Int, Int> = DEFAULT_LIMITS,
    val bytes: Long = 0L,
    val running: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val message: String? = null,
    /**
     * Chance (0 to 1) that auto wallpaper picks each wallpaper when it uses Favorites, keyed by
     * rating key. Offline copies are picked first, each weighted by its stars (unrated counts as 1).
     */
    val chances: Map<String, Double> = emptyMap(),
    /** Stars and set counts, keyed by rating key, for the sets-left line. */
    val entries: Map<String, com.ammar.wallflow.data.rating.RatingEntry> = emptyMap(),
    /** How many favorites without an offline copy share the odds (0 when offline copies only). */
    val onlineInPool: Int = 0,
)

@HiltViewModel
class OfflineTabViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val offlineFavoritesStore: OfflineFavoritesStore,
    private val favoritesRepository: FavoritesRepository,
    private val ratingStore: WallpaperRatingStore,
) : ViewModel() {
    private val _state = MutableStateFlow(OfflineTabState())
    val state: StateFlow<OfflineTabState> = _state.asStateFlow()

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            val built = withContext(Dispatchers.IO) {
                val files = offlineFavoritesStore.files(context)
                val ratings = ratingStore.allRatings()
                val items = files.map { file ->
                        val wallpaper = file.toOfflineLocalWallpaper()
                        val original = offlineFavoritesStore.originalOf(file)
                        val source = original?.first ?: Source.LOCAL
                        val id = original?.second ?: wallpaper.id
                        OfflineItem(
                            wallpaper = wallpaper,
                            source = source,
                            originalId = id,
                            stars = ratings[ratingKey(source, id)] ?: 0,
                        )
                    }
                // Same pool, sliders and split as the auto wallpaper worker.
                val copyKeys = items.map { ratingKey(it.source, it.originalId) }.toSet()
                val online = runCatching { favoritesRepository.getAllWallpapers(context) }
                    .getOrDefault(emptyList())
                    .map { ratingKey(it.source, it.id) }
                    .filter { it !in copyKeys }
                    .distinct()
                val share = com.ammar.wallflow.data.rating.PickSettings.offlineShare(context)
                val pool = items.map {
                    com.ammar.wallflow.data.rating.PickSettings.Entry(ratingKey(it.source, it.originalId), it.stars, true)
                } + online.map { com.ammar.wallflow.data.rating.PickSettings.Entry(it, ratings[it], false) }
                val chances = com.ammar.wallflow.data.rating.PickSettings.chances(
                    pool,
                    com.ammar.wallflow.data.rating.PickSettings.weights(context),
                    share,
                ).toMutableMap()
                items.forEach { item ->
                    chances[ratingKey(Source.LOCAL, item.wallpaper.id)] =
                        chances[ratingKey(item.source, item.originalId)] ?: 0.0
                }
                OfflineTabState(
                    items = items,
                    chances = chances,
                    entries = ratingStore.entries(),
                    onlineInPool = if (share == 100 && items.isNotEmpty()) 0 else online.size,
                    recent = ratingStore.recent(),
                    ratings = ratings,
                    limits = ratingStore.limits(),
                    bytes = files.sumOf { it.length() },
                )
            }
            _state.update { current ->
                built.copy(
                    running = current.running,
                    done = current.done,
                    total = current.total,
                    message = current.message,
                )
            }
        }
    }

    fun rate(source: Source, id: String, stars: Int) {
        viewModelScope.launch {
            val (src, sid) = withContext(Dispatchers.IO) { ratingStore.originalOf(source, id) }
            ratingStore.setStars(src, sid, stars)
            refresh()
        }
    }

    /** Removes the favorite and its offline copy. Works for offline copies and recent wallpapers. */
    fun removeFromFavorites(source: Source, id: String) {
        viewModelScope.launch {
            val (src, sid) = withContext(Dispatchers.IO) { ratingStore.originalOf(source, id) }
            val wasFavorite = favoritesRepository.isFavorite(sourceId = sid, source = src)
            favoritesRepository.removeFavorite(sourceId = sid, source = src)
            val removedCopy = withContext(Dispatchers.IO) {
                val byOriginal = offlineFavoritesStore.removeByOriginal(context, src, sid)
                // An offline copy saved before copies were linked to their favorite: delete the file itself.
                val direct = offlineFavoritesStore.files(context)
                    .firstOrNull { android.net.Uri.fromFile(it).toString() == id || android.net.Uri.fromFile(it).toString() == sid }
                    ?.let { offlineFavoritesStore.deleteCopy(it); true } ?: false
                byOriginal || direct
            }
            val text = when {
                wasFavorite && removedCopy -> "Removed from favorites and from this phone"
                wasFavorite -> "Removed from favorites"
                removedCopy -> "Offline copy removed"
                else -> "This wallpaper is not in favorites"
            }
            _state.update { it.copy(message = text) }
            refresh()
        }
    }

    /**
     * Copies every offline copy (with the note of which favorite it came from) into a folder the
     * user picked, for example Download/WallFlowX. Files already there are skipped. Such a folder
     * survives uninstalling the app.
     */
    fun exportTo(tree: android.net.Uri) {
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = context.contentResolver
                    val docId = android.provider.DocumentsContract.getTreeDocumentId(tree)
                    val parent = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, docId)
                    val existing = childNames(tree).keys
                    var copied = 0
                    offlineFavoritesStore.directory(context).listFiles()
                        ?.filter { it.isFile && it.name != ".nomedia" && it.name !in existing }
                        ?.forEach { file ->
                            val doc = android.provider.DocumentsContract.createDocument(
                                resolver, parent, "application/octet-stream", file.name,
                            ) ?: return@forEach
                            resolver.openOutputStream(doc)?.use { out -> file.inputStream().use { it.copyTo(out) } }
                            copied++
                        }
                    "Exported $copied files. ${existing.size} were already in the folder."
                }.getOrElse { "Export failed: ${it.message}" }
            }
            _state.update { it.copy(message = text) }
        }
    }

    /** Brings offline copies back from an exported folder and makes them favorites again. */
    fun importFrom(tree: android.net.Uri) {
        viewModelScope.launch {
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    val resolver = context.contentResolver
                    val dir = offlineFavoritesStore.directory(context)
                    var copied = 0
                    childNames(tree).forEach { (name, uri) ->
                        if (name == ".nomedia") return@forEach
                        val target = java.io.File(dir, name)
                        if (target.exists() && target.length() > 0) return@forEach
                        resolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it) } }
                        copied++
                    }
                    var favorites = 0
                    offlineFavoritesStore.files(context).forEach { file ->
                        val (src, sid) = offlineFavoritesStore.originalOf(file) ?: return@forEach
                        if (src == Source.LOCAL) return@forEach
                        if (!favoritesRepository.isFavorite(sourceId = sid, source = src)) {
                            favoritesRepository.addFavorite(sourceId = sid, source = src)
                            favorites++
                        }
                    }
                    "Imported $copied files, $favorites favorites added back."
                }.getOrElse { "Import failed: ${it.message}" }
            }
            _state.update { it.copy(message = text) }
            refresh()
        }
    }

    /** Name to document address of each file in a picked folder. */
    private fun childNames(tree: android.net.Uri): Map<String, android.net.Uri> {
        val docId = android.provider.DocumentsContract.getTreeDocumentId(tree)
        val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val result = mutableMapOf<String, android.net.Uri>()
        context.contentResolver.query(
            children,
            arrayOf(
                android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(1) ?: continue
                result[name] = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0))
            }
        }
        return result
    }

    fun removeFromRecent(source: Source, id: String) {
        viewModelScope.launch {
            ratingStore.removeRecent(source, id)
            refresh()
        }
    }

    /** Removes the offline copy only. The favorite stays in Collections. */
    fun delete(item: OfflineItem) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                item.wallpaper.id.toUri().path?.let { offlineFavoritesStore.deleteCopy(File(it)) }
            }
            refresh()
        }
    }

    /** Saves every favorite, booru included, that isn't already on this phone. */
    fun downloadFavorites() {
        if (_state.value.running) return
        viewModelScope.launch {
            _state.update { it.copy(running = true, done = 0, total = 0, message = null) }
            val wallpapers = withContext(Dispatchers.IO) {
                favoritesRepository.getDownloadableWallpapers(context)
            }
            _state.update { it.copy(total = wallpapers.size) }
            val summary = offlineFavoritesStore.downloadAll(context, wallpapers) { done, total ->
                _state.update { it.copy(done = done, total = total) }
            }
            _state.update {
                it.copy(
                    running = false,
                    message = "Saved ${summary.saved}, already saved ${summary.skipped}, " +
                        "failed ${summary.failed}",
                )
            }
            refresh()
        }
    }

    fun deleteAll() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { offlineFavoritesStore.deleteAll(context) }
            refresh()
        }
    }
}
