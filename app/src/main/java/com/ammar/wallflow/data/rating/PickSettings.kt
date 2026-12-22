package com.ammar.wallflow.data.rating

import android.content.Context

/**
 * How auto wallpaper picks among favorites, set with the sliders in Settings:
 * a weight for each star rating, and how often offline copies come up against online favorites.
 * The worker, the offline tab percentages and the sliders all read these, so they agree.
 */
object PickSettings {
    private const val PREFS = "auto_wallpaper_extra"

    /** Default weight by stars, index 0 = unrated. A 5★ comes up five times as often as a 1★. */
    val DEFAULT_WEIGHTS = listOf(1, 1, 2, 3, 4, 5)
    const val MAX_WEIGHT = 10

    /** Offline share value meaning "no split": every favorite competes on its weight alone. */
    const val MIX_BY_WEIGHT = -1

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun weights(context: Context): List<Int> =
        (0..MAX_STARS).map { prefs(context).getInt("weight_$it", DEFAULT_WEIGHTS[it]) }

    fun setWeight(context: Context, stars: Int, weight: Int) {
        prefs(context).edit().putInt("weight_$stars", weight.coerceIn(0, MAX_WEIGHT)).apply()
    }

    fun resetWeights(context: Context) {
        prefs(context).edit().apply { (0..MAX_STARS).forEach { remove("weight_$it") } }.apply()
    }

    fun weightOf(weights: List<Int>, stars: Int?): Int = weights[(stars ?: 0).coerceIn(0, MAX_STARS)]

    /**
     * Percent of picks that come from offline copies (0 to 100), or [MIX_BY_WEIGHT].
     * The old "Only offline copies" switch becomes 100.
     */
    fun offlineShare(context: Context): Int {
        val p = prefs(context)
        if (p.contains("offline_share")) return p.getInt("offline_share", MIX_BY_WEIGHT)
        return if (p.getBoolean("offline_only", false)) 100 else MIX_BY_WEIGHT
    }

    fun setOfflineShare(context: Context, share: Int) {
        prefs(context).edit()
            .putInt("offline_share", if (share < 0) MIX_BY_WEIGHT else share.coerceIn(0, 100))
            .remove("offline_only")
            .apply()
    }

    /** One wallpaper in the pool: its rating key, stars and whether it has an offline copy. */
    data class Entry(val key: String, val stars: Int?, val offline: Boolean)

    /**
     * Picks which group to draw from: all, only offline copies, or only online favorites.
     * When one group is empty the other is used whatever the share.
     */
    fun <T> chooseGroup(pool: List<T>, isOffline: (T) -> Boolean, share: Int, roll: Int): List<T> {
        val offline = pool.filter(isOffline)
        val online = pool.filterNot(isOffline)
        return when {
            offline.isEmpty() || online.isEmpty() || share == MIX_BY_WEIGHT -> pool
            roll < share -> offline
            else -> online
        }
    }

    /** Chance (0 to 1) of each key being picked, the same way the worker picks. */
    fun chances(entries: List<Entry>, weights: List<Int>, share: Int): Map<String, Double> {
        val result = mutableMapOf<String, Double>()
        fun spread(group: List<Entry>, groupChance: Double) {
            if (group.isEmpty() || groupChance <= 0) return
            val w = group.map { weightOf(weights, it.stars) }
            val total = w.sum()
            group.forEachIndexed { i, e ->
                // All weights zero: the worker then picks evenly.
                val c = if (total > 0) w[i].toDouble() / total else 1.0 / group.size
                result[e.key] = (result[e.key] ?: 0.0) + c * groupChance
            }
        }
        val offline = entries.filter { it.offline }
        val online = entries.filterNot { it.offline }
        if (offline.isEmpty() || online.isEmpty() || share == MIX_BY_WEIGHT) {
            spread(entries, 1.0)
        } else {
            spread(offline, share / 100.0)
            spread(online, 1 - share / 100.0)
        }
        return result
    }
}
