package com.mi7sen.weatheravatar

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
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.time.Duration
import java.time.LocalDateTime
import java.util.concurrent.TimeUnit

/**
 * Hourly check, and the 07:00 morning summary.
 * Downloads the forecast, sends alerts for new conditions, refreshes the widgets.
 */
class CheckWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val store = Store(ctx)
        val morning = inputData.getBoolean(KEY_MORNING, false)
        val silent = inputData.getBoolean(KEY_SILENT, false)
        try {
            refresh(ctx)
        } catch (e: Exception) {
            if (morning) Scheduler.scheduleMorning(ctx)
            return if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
        val f = store.forecast() ?: return Result.success()
        val alerts = Weather.alerts(f).filter { store.isOn(it.key) }
        val keys = alerts.map { it.key }.toSet()

        if (morning) {
            if (store.isOn("summary")) Notifier.summary(ctx, f, alerts, store.isOn("kids"))
            store.heldKeys = emptySet()
            Scheduler.scheduleMorning(ctx)
        } else if (!silent) {
            val fresh = alerts.filter { it.key !in store.activeKeys }
            val hour = LocalDateTime.now().hour
            val quiet = hour >= Rules.QUIET_FROM || hour < Rules.QUIET_TO
            if (quiet) {
                store.heldKeys = store.heldKeys + fresh.map { it.key }
            } else {
                fresh.forEach { Notifier.alert(ctx, it) }
            }
        }
        store.activeKeys = keys
        return Result.success()
    }

    companion object {
        const val KEY_MORNING = "morning"
        const val KEY_SILENT = "silent"

        /** Location + download + save + widgets. Throws on network failure. */
        suspend fun refresh(ctx: Context) {
            val store = Store(ctx)
            Locator.locate(ctx)?.let {
                store.lat = it.latitude
                store.lon = it.longitude
            }
            if (!store.hasLocation()) return
            val json = Weather.download(store.lat, store.lon)
            Weather.parse(json) // validate before saving
            store.json = json
            try {
                store.airJson = Weather.downloadAir(store.lat, store.lon)
            } catch (_: Exception) {
            }
            store.updatedAt = System.currentTimeMillis()
            Widgets.updateAll(ctx)
        }
    }
}

object Scheduler {
    private val net = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun ensure(ctx: Context) {
        val wm = WorkManager.getInstance(ctx)
        wm.enqueueUniquePeriodicWork(
            "hourly", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<CheckWorker>(1, TimeUnit.HOURS).setConstraints(net).build()
        )
        scheduleMorning(ctx, ExistingWorkPolicy.KEEP)
    }

    fun scheduleMorning(ctx: Context, policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE) {
        val now = LocalDateTime.now()
        var next = now.withHour(Rules.MORNING_HOUR).withMinute(0).withSecond(0).withNano(0)
        if (!next.isAfter(now.plusMinutes(1))) next = next.plusDays(1)
        val delay = Duration.between(now, next).toMillis()
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            "morning", policy,
            OneTimeWorkRequestBuilder<CheckWorker>()
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .setInputData(workDataOf(CheckWorker.KEY_MORNING to true))
                .setConstraints(net)
                .build()
        )
    }

    /** Refresh now without pop-ups (app open, widget added). */
    fun refreshNow(ctx: Context) {
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            "now", ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<CheckWorker>()
                .setInputData(workDataOf(CheckWorker.KEY_SILENT to true))
                .setConstraints(net)
                .build()
        )
    }

}

object Notifier {
    private const val CH_ALERTS = "alerts"
    private const val CH_STRONG = "alerts_strong"
    private const val CH_SUMMARY = "summary"

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_STRONG, "Strong alerts (cold, wind, rain)", NotificationManager.IMPORTANCE_HIGH))
        nm.createNotificationChannel(NotificationChannel(CH_ALERTS, "Weather alerts", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(CH_SUMMARY, "Morning summary", NotificationManager.IMPORTANCE_DEFAULT))
    }

    private fun open(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun allowed(ctx: Context) = Build.VERSION.SDK_INT < 33 ||
        ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun alert(ctx: Context, a: Alert) {
        if (!allowed(ctx)) return
        channels(ctx)
        val n = NotificationCompat.Builder(ctx, if (a.strong) CH_STRONG else CH_ALERTS)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(a.title)
            .setContentText(a.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(a.text))
            .setContentIntent(open(ctx))
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(a.key.hashCode(), n)
        } catch (_: SecurityException) {
        }
    }

    fun summary(ctx: Context, f: Forecast, alerts: List<Alert>, kids: Boolean) {
        if (!allowed(ctx)) return
        channels(ctx)
        val o = Weather.outfit(f)
        val hs = f.today()
        val lo = Weather.r(hs.minOf { it.temp })
        val hi = Weather.r(hs.maxOf { it.temp })
        val title = "Today $lo–$hi °C · Wear: ${o.wear.lowercase()}"
        val body = buildString {
            append(Weather.reason(f, o))
            if (alerts.isEmpty()) append("\nNo alerts today.")
            alerts.forEach { append("\n• ").append(it.title).append(". ").append(it.text) }
            val k = if (kids) Weather.kids(f) else null
            if (k != null && k.date == f.now.toLocalDate()) {
                append("\nKids: ").append(k.outfit.wear.lowercase()).append(" (").append(Weather.r(k.temp)).append(" °C at 07:00).")
            }
        }
        val n = NotificationCompat.Builder(ctx, CH_SUMMARY)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(title)
            .setContentText(body.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(open(ctx))
            .setAutoCancel(true)
            .build()
        try {
            NotificationManagerCompat.from(ctx).notify(1, n)
        } catch (_: SecurityException) {
        }
    }
}
