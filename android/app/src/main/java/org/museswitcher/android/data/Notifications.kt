package org.museswitcher.android.data

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import org.museswitcher.android.MainActivity
import org.museswitcher.android.R
import org.museswitcher.android.ui.AppLang

/**
 * Posts lightweight Android notifications when a background or non-active Muse account
 * finishes generating a reply or needs tool permission approval.
 */
object MuseNotificationHelper {
    const val CHANNEL_ID = "muse_status_alerts"
    const val EXTRA_ACCOUNT_ID = "extra_account_id"

    fun ensureChannel(context: Context, isEn: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val name = AppLang.bi(isEn, "Muse 回复完成与权限提醒", "Muse Task & Approval Alerts")
        val desc = AppLang.bi(
            isEn,
            "后台 Muse 账号回答完成或需要批准工具权限时发送提醒",
            "Notifies when a Muse account finishes responding or needs tool approval.",
        )
        val ch = NotificationChannel(CHANNEL_ID, name, NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = desc
        }
        nm.createNotificationChannel(ch)
    }

    fun hasNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun notifyAccountEvent(
        context: Context,
        accountId: String,
        alias: String,
        isApproval: Boolean,
        isEn: Boolean,
    ) {
        if (!hasNotificationPermission(context)) return
        ensureChannel(context, isEn)
        val title = if (isApproval) {
            AppLang.bi(isEn, "「$alias」等待批准工具权限", "$alias needs permission approval")
        } else {
            AppLang.bi(isEn, "「$alias」已回复完成", "$alias finished replying")
        }
        val body = if (isApproval) {
            AppLang.bi(isEn, "点击直达该账号查看并确认授权", "Tap to open Muse Switcher and review the request.")
        } else {
            AppLang.bi(isEn, "点击直接切回该账号查看最新回复", "Tap to return to this account's conversation.")
        }
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_ACCOUNT_ID, accountId)
        }
        val reqCode = (accountId.hashCode() and 0x7FFFFFFF)
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pendingIntent = PendingIntent.getActivity(context, reqCode, intent, piFlags)

        val notif = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_muse)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .build()

        try {
            NotificationManagerCompat.from(context).notify(reqCode, notif)
        } catch (_: SecurityException) {
            // Permission revoked at runtime
        }
    }
}
