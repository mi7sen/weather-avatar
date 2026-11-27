package com.mi7sen.weatheravatar

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

const val FRAMES = 6

fun frameId(ctx: Context, outfit: Outfit, i: Int, dust: Boolean = false): Int =
    ctx.resources.getIdentifier("av_${outfit.key}_${if (dust) "dust_" else ""}$i", "drawable", ctx.packageName)

class LargeWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        Widgets.updateAll(ctx)
        Scheduler.ensure(ctx)
        if (Store(ctx).forecast() == null) Scheduler.refreshNow(ctx)
    }
}

class SmallWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        Widgets.updateAll(ctx)
        Scheduler.ensure(ctx)
        if (Store(ctx).forecast() == null) Scheduler.refreshNow(ctx)
    }
}

object Widgets {
    private val frameViews = intArrayOf(R.id.f0, R.id.f1, R.id.f2, R.id.f3, R.id.f4, R.id.f5)

    fun updateAll(ctx: Context) {
        val mgr = AppWidgetManager.getInstance(ctx)
        val store = Store(ctx)
        val f = store.forecast()
        val outfit = f?.let { Weather.outfit(it) } ?: Outfit.MILD
        val alerts = f?.let { Weather.alerts(it).filter { a -> store.isOn(a.key) } } ?: emptyList()
        val dust = f?.let { Weather.dustToday(it) } ?: false
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val updated = if (store.updatedAt > 0)
            SimpleDateFormat("HH:mm", Locale.US).format(Date(store.updatedAt)) else "--:--"

        val hs = f?.today().orEmpty()
        val temp = f?.let { "${Weather.r(it.nowTemp)}°" } ?: "--°"
        val lo = if (hs.isNotEmpty()) Weather.r(hs.minOf { it.temp }) else null
        val hi = if (hs.isNotEmpty()) Weather.r(hs.maxOf { it.temp }) else null

        // Large 4x2
        mgr.getAppWidgetIds(ComponentName(ctx, LargeWidget::class.java)).forEach { id ->
            val v = RemoteViews(ctx.packageName, R.layout.widget_large)
            setFrames(ctx, v, outfit, dust)
            v.setTextViewText(R.id.temp, temp)
            v.setTextViewText(R.id.hilo, if (hi != null) "H $hi° · L $lo°" else "Open the app once")
            v.setTextViewText(R.id.wear, "Wear: " + outfit.wear.lowercase() + if (dust) ", mask" else "")
            v.setTextViewText(R.id.updated, "Updated $updated")
            chip(v, R.id.chip1, alerts.getOrNull(0))
            chip(v, R.id.chip2, alerts.getOrNull(1))
            v.setOnClickPendingIntent(R.id.root, open)
            mgr.updateAppWidget(id, v)
        }
        // Small 2x2
        mgr.getAppWidgetIds(ComponentName(ctx, SmallWidget::class.java)).forEach { id ->
            val v = RemoteViews(ctx.packageName, R.layout.widget_small)
            setFrames(ctx, v, outfit, dust)
            v.setTextViewText(R.id.temp, temp)
            v.setTextViewText(R.id.lo, if (lo != null) "L $lo°" else "")
            v.setViewVisibility(R.id.dot, if (alerts.isNotEmpty()) View.VISIBLE else View.INVISIBLE)
            v.setOnClickPendingIntent(R.id.root, open)
            mgr.updateAppWidget(id, v)
        }
    }

    private fun setFrames(ctx: Context, v: RemoteViews, o: Outfit, dust: Boolean) {
        for (i in 0 until FRAMES) v.setImageViewResource(frameViews[i], frameId(ctx, o, i, dust))
    }

    private fun chip(v: RemoteViews, id: Int, a: Alert?) {
        if (a == null) {
            v.setViewVisibility(id, View.GONE)
        } else {
            v.setViewVisibility(id, View.VISIBLE)
            v.setTextViewText(id, a.title)
            v.setInt(id, "setBackgroundResource", if (a.strong) R.drawable.chip_strong else R.drawable.chip_info)
        }
    }
}
