package com.ammar.wallflow.sites

import javax.inject.Inject
import javax.inject.Singleton

/**
 * The posts of a taught site, newest first, for the home feed and the learning center.
 * Every feed starts with a fresh first page, so it always shows the newest posts. More
 * pages are added by clicking the learned Next button in the hidden browser (sites with a
 * Show more button) or by reading the next page over HTTP (sites with page links).
 */
@Singleton
class SiteFeed @Inject constructor(
    private val grabber: SiteGrabber,
    private val cache: SiteRenderedCache,
    private val hidden: SiteHiddenBrowser,
    private val siteLog: SiteLog,
) {
    /** The plain listing uses the site id; each search gets its own key. */
    fun key(siteId: String, query: String): String {
        val q = query.trim()
        return if (q.isEmpty()) siteId else "${siteId}_q${q.lowercase().hashCode().toUInt()}"
    }

    fun canClick(profile: SiteProfile) =
        profile.hiddenLoadMore && profile.nextPageSelector != null && profile.itemSelector != null

    /** Whether more pages can be read over HTTP: page links were learned or the address has {page}. */
    private fun canPageOverHttp(profile: SiteProfile) =
        profile.searchUrl.contains("{page}") || profile.nextPageSelector != null

    fun canLoadMore(profile: SiteProfile) = canClick(profile) || canPageOverHttp(profile)

    suspend fun saved(siteId: String, query: String): List<SiteItem> = cache.get(key(siteId, query))

    /** Throws away what was saved and reads the first page again. */
    suspend fun refresh(profile: SiteProfile, query: String): Result<List<SiteItem>> {
        val q = query.trim()
        val key = key(profile.id, q)
        cache.clear(key)
        hidden.close("fresh first page for ${profile.name} '$q'")
        siteLog.log("feed", "${profile.name}: fresh first page, query '$q'")
        var error: Throwable? = null
        // The hidden browser reads the page the way the learning page shows it, and stays open
        // on it, so the next Show more click continues from here.
        if (profile.hiddenLoadMore && profile.itemSelector != null) {
            hidden.loadNextPage(profile, q, key, click = false)
        }
        if (cache.get(key).isEmpty()) {
            val result = grabber.search(profile, q, 1)
            val items = result.getOrNull().orEmpty()
            siteLog.log(
                "feed",
                "${profile.name}: first page over HTTP gave ${items.size} posts" +
                    (result.exceptionOrNull()?.let { ", error: ${it.message}" } ?: ""),
            )
            if (items.isNotEmpty()) cache.add(key, items) else error = result.exceptionOrNull()
        }
        val saved = cache.get(key)
        siteLog.log("feed", "${profile.name}: first page has ${saved.size} posts")
        return if (saved.isEmpty() && error != null) Result.failure(error) else Result.success(saved)
    }

    /**
     * Adds the next page. [page] is the page number wanted, used when paging over HTTP.
     * Returns how many new posts were saved.
     */
    suspend fun loadMore(profile: SiteProfile, query: String, page: Int): Int {
        val q = query.trim()
        val key = key(profile.id, q)
        if (canClick(profile)) return hidden.loadNextPage(profile, q, key)
        if (!canPageOverHttp(profile)) return 0
        val before = cache.get(key).size
        val items = grabber.search(profile, q, page).getOrNull().orEmpty()
        cache.add(key, items)
        val added = cache.get(key).size - before
        siteLog.log("feed", "${profile.name}: page $page over HTTP gave ${items.size} posts, $added new")
        return added
    }
}
