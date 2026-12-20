package com.agustingigena.jumpvoice.session

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import com.agustingigena.jumpvoice.MainActivity
import com.agustingigena.jumpvoice.R

object SessionNotifications {
    const val CHANNEL_SESSION = "session_ongoing"
    const val CHANNEL_ALERTS = "session_alerts"
    const val ID_FOREGROUND = 1001
    const val ID_CONFIRMATION = 1002
    const val ID_SETUP = 1003
    const val ID_BOOT_REMINDER = 1004
    const val ID_STOPPED = 1005

    fun ensureChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SESSION,
                context.getString(R.string.notif_channel_session_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                setShowBadge(false)
                setSound(null, null)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ALERTS,
                context.getString(R.string.notif_channel_alerts_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )
    }

    fun armed(context: Context): Notification = base(context, CHANNEL_SESSION)
        .setOngoing(true)
        .setContentTitle(context.getString(R.string.notif_armed_title))
        .setContentText(context.getString(R.string.notif_armed_text))
        .setContentIntent(openApp(context, requestCode = 1))
        .addAction(action(context, R.string.action_disarm, SessionService.ACTION_DISARM, requestCode = 2))
        .build()

    fun active(context: Context, handsFree: Boolean, muted: Boolean, groupId: String?): Notification {
        val text = when {
            muted -> context.getString(R.string.notif_active_text_muted)
            groupId != null -> context.getString(R.string.notif_active_text, groupId.take(8))
            else -> context.getString(R.string.notif_active_text_unknown)
        }
        return base(context, CHANNEL_SESSION)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentTitle(context.getString(R.string.notif_active_title))
            .setContentText(text)
            .setContentIntent(openApp(context, requestCode = 1))
            .addAction(
                action(
                    context,
                    if (muted) R.string.action_unmute else R.string.action_mute,
                    SessionService.ACTION_TOGGLE_MUTE,
                    requestCode = 3,
                ),
            )
            .addAction(
                action(context, R.string.action_stop_session, SessionService.ACTION_STOP_SESSION, requestCode = 4),
            )
            .build()
    }

    fun confirmation(context: Context, trigger: BluetoothTrigger): Notification = base(context, CHANNEL_ALERTS)
        .setAutoCancel(true)
        .setContentTitle(context.getString(R.string.notif_confirm_title))
        .setContentText(context.getString(R.string.notif_confirm_text, trigger.deviceName))
        .setContentIntent(openApp(context, requestCode = 5, confirmTriggerAddress = trigger.deviceAddress))
        .addAction(
            Notification.Action.Builder(
                Icon.createWithResource(context, R.drawable.ic_notification),
                context.getString(R.string.action_start),
                openApp(context, requestCode = 5, confirmTriggerAddress = trigger.deviceAddress),
            ).build(),
        )
        .build()

    fun setupNeeded(context: Context, trigger: BluetoothTrigger): Notification = base(context, CHANNEL_ALERTS)
        .setAutoCancel(true)
        .setContentTitle(context.getString(R.string.notif_setup_title))
        .setContentText(context.getString(R.string.notif_setup_text, trigger.deviceName))
        .setContentIntent(openApp(context, requestCode = 6))
        .build()

    fun bootReminder(context: Context): Notification = base(context, CHANNEL_ALERTS)
        .setAutoCancel(true)
        .setContentTitle(context.getString(R.string.notif_boot_title))
        .setContentText(context.getString(R.string.notif_boot_text))
        .setContentIntent(openApp(context, requestCode = 7))
        .build()

    fun sessionStopped(
        context: Context,
        reason: SessionEndReason,
        reportUrl: String? = null,
    ): Notification {
        val text = when (reason) {
            SessionEndReason.TRIGGER_DISCONNECTED -> context.getString(R.string.notif_stopped_disconnected)
            SessionEndReason.SCO_LOST -> context.getString(R.string.notif_stopped_sco_lost)
            SessionEndReason.START_FAILED -> context.getString(R.string.notif_stopped_start_failed)
            SessionEndReason.USER_LEFT -> context.getString(R.string.notif_stopped_disconnected)
        }
        val builder = base(context, CHANNEL_ALERTS)
            .setAutoCancel(true)
            .setContentTitle(context.getString(R.string.notif_stopped_title))
            .setContentText(text)
            .setContentIntent(openApp(context, requestCode = 8))
        if (reportUrl != null) {
            builder.addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(context, R.drawable.ic_notification),
                    context.getString(R.string.action_report_error),
                    reportPendingIntent(context, reportUrl, requestCode = 9),
                ).build(),
            )
        }
        return builder.build()
    }

    private fun base(context: Context, channel: String): Notification.Builder =
        Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setOnlyAlertOnce(true)

    private fun action(
        context: Context,
        titleRes: Int,
        action: String,
        requestCode: Int,
    ): Notification.Action =
        Notification.Action.Builder(
            Icon.createWithResource(context, R.drawable.ic_notification),
            context.getString(titleRes),
            servicePendingIntent(context, action, requestCode),
        ).build()

    private fun servicePendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, SessionService::class.java).setAction(action)
        return PendingIntent.getService(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun reportPendingIntent(
        context: Context,
        reportUrl: String,
        requestCode: Int,
    ): PendingIntent = PendingIntent.getActivity(
        context,
        requestCode,
        Intent(Intent.ACTION_VIEW, Uri.parse(reportUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun openApp(
        context: Context,
        requestCode: Int,
        confirmTriggerAddress: String? = null,
    ): PendingIntent = PendingIntent.getActivity(
        context,
        requestCode,
        MainActivity.intent(context, confirmTriggerAddress),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
