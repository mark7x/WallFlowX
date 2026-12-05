package com.ammar.wallflow.receivers

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.app.NotificationCompat
import com.ammar.wallflow.R
import com.ammar.wallflow.data.rating.MAX_STARS
import com.ammar.wallflow.data.rating.RatingEntry
import com.ammar.wallflow.data.rating.ratingKey
import com.ammar.wallflow.data.rating.setsLeft
import com.ammar.wallflow.data.rating.wallpaperRatingStore
import com.ammar.wallflow.extensions.goAsync
import com.ammar.wallflow.model.Source

/**
 * Buttons on the "new wallpaper" notification: change the stars (each tap moves 1 to 5, then
 * back to 1), save the image as an offline copy, or remove it from favorites. The notification
 * is updated in place to show the result.
 */
class WallpaperActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        val action = intent?.action ?: return
        val source = intent.getStringExtra(EXTRA_SOURCE)
            ?.let { name -> Source.values().firstOrNull { it.name == name } } ?: return
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0)
        val fileUri = intent.getStringExtra(EXTRA_FILE_URI)?.let(Uri::parse)
        val offlineName = intent.getStringExtra(EXTRA_OFFLINE_NAME)
        goAsync {
            try {
                val store = wallpaperRatingStore(ctx)
                val (src, sid) = store.originalOf(source, id)
                suspend fun status() = statusText(ctx, store.entries()[ratingKey(src, sid)], store.limits())
                when (action) {
                    ACTION_RATE -> {
                        val current = store.allRatings()[ratingKey(src, sid)] ?: 0
                        val next = if (current >= MAX_STARS) 1 else current + 1
                        store.setStars(src, sid, next)
                        update(ctx, notificationId, status(), source, id, fileUri, offlineName, keepActions = true)
                    }
                    ACTION_SAVE_OFFLINE -> {
                        val saved = fileUri != null && offlineName != null &&
                            store.saveOffline(src, sid, fileUri, offlineName)
                        val text = if (saved) {
                            ctx.getString(R.string.notif_saved_offline, status())
                        } else {
                            ctx.getString(R.string.notif_save_failed)
                        }
                        // Once saved, the Save offline button is no longer needed.
                        update(
                            ctx, notificationId, text, source, id,
                            if (saved) null else fileUri, if (saved) null else offlineName, keepActions = true,
                        )
                    }
                    ACTION_UNFAVORITE -> {
                        val removed = store.removeFromFavorites(source, id)
                        update(
                            ctx,
                            notificationId,
                            ctx.getString(if (removed) R.string.notif_removed_from_favorites else R.string.notif_not_in_favorites),
                            source,
                            id,
                            null,
                            null,
                            keepActions = false,
                        )
                    }
                    else -> Unit
                }
            } catch (e: Exception) {
                Log.e("WallpaperActionReceiver", "onReceive: ", e)
            }
        }
    }

    private fun update(
        context: Context,
        notificationId: Int,
        text: String,
        source: Source,
        id: String,
        fileUri: Uri?,
        offlineName: String?,
        keepActions: Boolean,
    ) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val active = manager.activeNotifications.firstOrNull { it.id == notificationId }?.notification ?: return
        val builder = Notification.Builder.recoverBuilder(context, active)
            .setContentText(text)
            .setOnlyAlertOnce(true)
        val actions = if (keepActions) {
            notificationActions(context, source, id, notificationId, fileUri, offlineName).map { (label, intent) ->
                Notification.Action.Builder(null as android.graphics.drawable.Icon?, label, intent).build()
            }
        } else {
            emptyList()
        }
        builder.setActions(*actions.toTypedArray())
        manager.notify(notificationId, builder.build())
    }

    companion object {
        const val ACTION_RATE = "com.ammar.wallflow.ACTION_RATE"
        const val ACTION_SAVE_OFFLINE = "com.ammar.wallflow.ACTION_SAVE_OFFLINE"
        const val ACTION_UNFAVORITE = "com.ammar.wallflow.ACTION_UNFAVORITE"
        private const val EXTRA_SOURCE = "source"
        private const val EXTRA_ID = "id"
        private const val EXTRA_NOTIFICATION_ID = "notification_id"
        private const val EXTRA_FILE_URI = "file_uri"
        private const val EXTRA_OFFLINE_NAME = "offline_name"

        /** "Rating: ★★★☆☆ · removed after 3 more sets", or kept forever, or not rated. */
        fun statusText(context: Context, entry: RatingEntry?, limits: Map<Int, Int>): String {
            val stars = entry?.stars ?: 0
            val rating = if (stars <= 0) {
                context.getString(R.string.notif_unrated)
            } else {
                context.getString(R.string.notif_rated, "★".repeat(stars) + "☆".repeat(MAX_STARS - stars))
            }
            return "$rating · " + setsLeftText(context, entry, limits)
        }

        fun setsLeftText(context: Context, entry: RatingEntry?, limits: Map<Int, Int>): String {
            val left = setsLeft(entry, limits)
            return when {
                left != null -> context.resources.getQuantityString(R.plurals.sets_left, left, left)
                (entry?.stars ?: 0) >= MAX_STARS -> context.getString(R.string.kept_forever)
                else -> context.getString(R.string.never_removed_unrated)
            }
        }

        /** Label and intent for each button. Save offline only when there is a file to save. */
        fun notificationActions(
            context: Context,
            source: Source,
            id: String,
            notificationId: Int,
            fileUri: Uri?,
            offlineName: String?,
        ): List<Pair<String, PendingIntent>> = listOfNotNull(
            ACTION_RATE to context.getString(R.string.notif_rate),
            if (fileUri != null && offlineName != null) ACTION_SAVE_OFFLINE to context.getString(R.string.notif_save_offline) else null,
            ACTION_UNFAVORITE to context.getString(R.string.remove_from_favorites),
        ).mapIndexed { index, (action, label) ->
            val intent = Intent(context, WallpaperActionReceiver::class.java).apply {
                this.action = action
                putExtra(EXTRA_SOURCE, source.name)
                putExtra(EXTRA_ID, id)
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                fileUri?.let { putExtra(EXTRA_FILE_URI, it.toString()) }
                offlineName?.let { putExtra(EXTRA_OFFLINE_NAME, it) }
            }
            label to PendingIntent.getBroadcast(
                context,
                notificationId * 10 + index,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        fun addTo(
            builder: NotificationCompat.Builder,
            context: Context,
            source: Source,
            id: String,
            notificationId: Int,
            fileUri: Uri? = null,
            offlineName: String? = null,
        ) {
            notificationActions(context, source, id, notificationId, fileUri, offlineName).forEach { (label, intent) ->
                builder.addAction(0, label, intent)
            }
        }
    }
}
