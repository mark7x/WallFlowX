package com.ammar.wallflow.receivers

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import com.ammar.wallflow.R
import com.ammar.wallflow.data.rating.MAX_STARS
import com.ammar.wallflow.data.rating.wallpaperRatingStore
import com.ammar.wallflow.extensions.goAsync
import com.ammar.wallflow.model.Source

/**
 * Buttons on the "new wallpaper" notification: lower or raise the stars, or remove the
 * wallpaper from favorites. The notification is updated in place to show the result.
 */
class WallpaperActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val ctx = context ?: return
        val action = intent?.action ?: return
        val source = intent.getStringExtra(EXTRA_SOURCE)
            ?.let { name -> Source.values().firstOrNull { it.name == name } } ?: return
        val id = intent.getStringExtra(EXTRA_ID) ?: return
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0)
        goAsync {
            try {
                val store = wallpaperRatingStore(ctx)
                when (action) {
                    ACTION_STAR_UP, ACTION_STAR_DOWN -> {
                        val (src, sid) = store.originalOf(source, id)
                        val current = store.allRatings()[com.ammar.wallflow.data.rating.ratingKey(src, sid)] ?: 0
                        val next = (current + if (action == ACTION_STAR_UP) 1 else -1).coerceIn(0, MAX_STARS)
                        store.setStars(src, sid, next)
                        updateNotification(ctx, notificationId, starsText(ctx, next), source, id, keepActions = true)
                    }
                    ACTION_UNFAVORITE -> {
                        val removed = store.removeFromFavorites(source, id)
                        updateNotification(
                            ctx,
                            notificationId,
                            ctx.getString(if (removed) R.string.notif_removed_from_favorites else R.string.notif_not_in_favorites),
                            source,
                            id,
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

    private fun updateNotification(
        context: Context,
        notificationId: Int,
        text: String,
        source: Source,
        id: String,
        keepActions: Boolean,
    ) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val active = manager.activeNotifications.firstOrNull { it.id == notificationId }?.notification ?: return
        val builder = Notification.Builder.recoverBuilder(context, active)
            .setContentText(text)
            .setOnlyAlertOnce(true)
        builder.setActions(
            *if (keepActions) {
                notificationActions(context, source, id, notificationId).map { (label, intent) ->
                    Notification.Action.Builder(null as android.graphics.drawable.Icon?, label, intent).build()
                }.toTypedArray()
            } else {
                emptyArray()
            },
        )
        manager.notify(notificationId, builder.build())
    }

    companion object {
        const val ACTION_STAR_UP = "com.ammar.wallflow.ACTION_STAR_UP"
        const val ACTION_STAR_DOWN = "com.ammar.wallflow.ACTION_STAR_DOWN"
        const val ACTION_UNFAVORITE = "com.ammar.wallflow.ACTION_UNFAVORITE"
        private const val EXTRA_SOURCE = "source"
        private const val EXTRA_ID = "id"
        private const val EXTRA_NOTIFICATION_ID = "notification_id"

        fun starsText(context: Context, stars: Int): String = if (stars <= 0) {
            context.getString(R.string.notif_unrated)
        } else {
            context.getString(R.string.notif_rated, "★".repeat(stars) + "☆".repeat(MAX_STARS - stars))
        }

        /** Label and intent for each button: ★ −1, ★ +1, remove from favorites. */
        fun notificationActions(
            context: Context,
            source: Source,
            id: String,
            notificationId: Int,
        ): List<Pair<String, PendingIntent>> = listOf(
            ACTION_STAR_DOWN to context.getString(R.string.notif_star_down),
            ACTION_STAR_UP to context.getString(R.string.notif_star_up),
            ACTION_UNFAVORITE to context.getString(R.string.remove_from_favorites),
        ).mapIndexed { index, (action, label) ->
            val intent = Intent(context, WallpaperActionReceiver::class.java).apply {
                this.action = action
                putExtra(EXTRA_SOURCE, source.name)
                putExtra(EXTRA_ID, id)
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
            }
            label to PendingIntent.getBroadcast(
                context,
                notificationId * 10 + index,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        fun addTo(builder: NotificationCompat.Builder, context: Context, source: Source, id: String, notificationId: Int) {
            notificationActions(context, source, id, notificationId).forEach { (label, intent) ->
                builder.addAction(0, label, intent)
            }
        }
    }
}
