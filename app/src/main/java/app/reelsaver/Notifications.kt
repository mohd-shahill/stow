package app.reelsaver

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import java.util.UUID

object Notifications {
    private const val ACCENT = 0xFFD93A12.toInt()
    private const val CHANNEL_PROGRESS = "progress"
    private const val CHANNEL_RESULT = "result"

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PROGRESS, "Download progress", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULT, "Finished downloads", NotificationManager.IMPORTANCE_DEFAULT)
        )
    }

    fun canPost(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun show(context: Context, id: Int, notification: Notification) {
        if (canPost(context)) NotificationManagerCompat.from(context).notify(id, notification)
    }

    fun cancel(context: Context, id: Int) = NotificationManagerCompat.from(context).cancel(id)

    fun progress(context: Context, jobId: UUID, title: String, text: String, percent: Int?): Notification =
        NotificationCompat.Builder(context, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, percent ?: 0, percent == null)
            .setColor(ACCENT)
            .addAction(0, "Cancel", WorkManager.getInstance(context).createCancelPendingIntent(jobId))
            .setContentIntent(openApp(context))
            .build()

    fun foregroundInfo(id: Int, notification: Notification): ForegroundInfo =
        ForegroundInfo(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

    fun done(context: Context, title: String, message: String, saved: List<GallerySaver.Saved>): Notification {
        val first = saved.firstOrNull()
        val tap = if (first != null) {
            val view = Intent(Intent.ACTION_VIEW)
                .setDataAndType(first.uri, first.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            PendingIntent.getActivity(
                context, first.uri.hashCode(), view,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        } else {
            openApp(context)
        }
        return NotificationCompat.Builder(context, CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setColor(ACCENT)
            .setAutoCancel(true)
            .setContentIntent(tap)
            .apply { if (saved.isNotEmpty()) addAction(0, "Share", share(context, saved)) }
            .build()
    }

    fun failed(context: Context, title: String, message: String): Notification =
        NotificationCompat.Builder(context, CHANNEL_RESULT)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Couldn't save: $title")
            .setColor(ACCENT)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
            .build()

    private fun share(context: Context, saved: List<GallerySaver.Saved>): PendingIntent {
        val chooser = Intent.createChooser(shareIntent(saved.map { it.uri to it.mime }), null)
        return PendingIntent.getActivity(
            context, saved.first().uri.hashCode() + 1, chooser,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    }

    /** Sends saved files to another app. */
    fun shareIntent(files: List<Pair<Uri, String>>): Intent {
        val kinds = files.map { it.second.substringBefore('/') }.distinct()
        val intent = if (files.size == 1) {
            Intent(Intent.ACTION_SEND).setType(files[0].second).putExtra(Intent.EXTRA_STREAM, files[0].first)
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).setType(if (kinds.size == 1) "${kinds[0]}/*" else "*/*")
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(files.map { it.first }))
        }
        intent.clipData = ClipData.newRawUri(null, files[0].first).apply {
            files.drop(1).forEach { addItem(ClipData.Item(it.first)) }
        }
        return intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private fun openApp(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
}
