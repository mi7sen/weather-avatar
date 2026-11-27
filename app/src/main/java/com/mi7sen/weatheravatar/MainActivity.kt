package com.mi7sen.weatheravatar

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.AnimationDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var store: Store
    private var shownOutfit: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        store = Store(this)
        Notifier.channels(this)
        Scheduler.ensure(this)

        findViewById<Button>(R.id.refresh).setOnClickListener { refresh(true) }
        findViewById<Button>(R.id.battery).setOnClickListener { askBattery() }
        render()
        renderSettings()
        askPermissions()
        checkUpdate()
    }

    override fun onResume() {
        super.onResume()
        updateBanner()
        updateBatteryButton()
        val stale = System.currentTimeMillis() - store.updatedAt > 30 * 60 * 1000
        if (Locator.hasFine(this) && stale) refresh(false)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // ---------------------------------------------------------------- data

    private fun refresh(userAsked: Boolean) {
        findViewById<TextView>(R.id.sub).text = "Updating…"
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    CheckWorker.refresh(this@MainActivity); true
                } catch (e: Exception) {
                    false
                }
            }
            if (!ok && userAsked) Toast.makeText(this@MainActivity, "Update failed. Check the internet.", Toast.LENGTH_SHORT).show()
            if (!store.hasLocation() && userAsked) Toast.makeText(this@MainActivity, "Location is off or not allowed.", Toast.LENGTH_SHORT).show()
            render()
        }
    }

    // ---------------------------------------------------------------- UI

    private fun render() {
        val f = store.forecast()
        val sub = findViewById<TextView>(R.id.sub)
        if (f == null) {
            sub.text = if (store.hasLocation()) "No data yet. Tap Refresh now." else "Waiting for location permission"
            showAvatar(Outfit.MILD, false)
            return
        }
        val upd = SimpleDateFormat("EEE d MMM · HH:mm", Locale.US).format(Date(store.updatedAt))
        sub.text = "Current location · updated $upd"

        val o = Weather.outfit(f)
        val dust = Weather.dustToday(f)
        showAvatar(o, dust)
        findViewById<TextView>(R.id.wear).text = o.wear + if (dust) ", plus a mask" else ""
        findViewById<TextView>(R.id.reason).text = Weather.reason(f, o) + if (dust) " Dust in the air today." else ""
        renderKids(f)

        renderStats(f)
        renderHourly(f)
        renderAlerts(f)
    }

    private fun showAvatar(o: Outfit, dust: Boolean) {
        val tag = o.key + dust
        if (shownOutfit == tag) return
        shownOutfit = tag
        val anim = AnimationDrawable()
        for (i in 0 until FRAMES) anim.addFrame(getDrawable(frameId(this, o, i, dust))!!, 180)
        anim.isOneShot = false
        val iv = findViewById<ImageView>(R.id.avatar)
        iv.setImageDrawable(anim)
        iv.post { anim.start() }
    }

    private fun renderStats(f: Forecast) {
        val box = findViewById<LinearLayout>(R.id.stats)
        box.removeAllViews()
        val hs = f.next(24)
        val lo = Weather.r(hs.minOf { it.temp })
        val hi = Weather.r(hs.maxOf { it.temp })
        val hum = hs.maxBy { it.humidity }
        val wind = hs.maxBy { it.wind }
        val rain = hs.maxBy { it.rain }
        val tf = DateTimeFormatter.ofPattern("HH:mm")
        val cells = listOf(
            Triple("Temperature (24 h)", "$lo–$hi °C", "Now ${Weather.r(f.nowTemp)} °C"),
            Triple("Humidity", "${Weather.r(hum.humidity)}%", "Peak at ${hum.time.format(tf)} · now ${Weather.r(f.nowHumidity)}%"),
            Triple("Wind", "${Weather.r(wind.wind)} km/h", "Gusts ${Weather.r(hs.maxOf { it.gust })} km/h"),
            Triple("Rain chance", "${Weather.r(rain.rain)}%", if (rain.rain > 0) "Highest at ${rain.time.format(tf)}" else "Dry"),
        )
        cells.chunked(2).forEachIndexed { ri, row ->
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.forEachIndexed { ci, (label, value, sub) ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.card)
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                }
                card.addView(text(label, 12f, R.color.muted))
                card.addView(text(value, 22f, R.color.text, bold = true).apply { setPadding(0, dp(4), 0, dp(2)) })
                card.addView(text(sub, 12f, R.color.muted))
                val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                if (ci == 1) lp.marginStart = dp(12)
                line.addView(card, lp)
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            if (ri == 1) lp.topMargin = dp(12)
            box.addView(line, lp)
        }
    }

    private fun renderHourly(f: Forecast) {
        val box = findViewById<LinearLayout>(R.id.hourly)
        box.removeAllViews()
        val hs = f.next(24).filterIndexed { i, _ -> i % 2 == 0 }
        if (hs.isEmpty()) return
        val min = hs.minOf { it.temp }
        val max = hs.maxOf { it.temp }
        val tf = DateTimeFormatter.ofPattern("HH")
        hs.forEach { h ->
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
            }
            col.addView(text(h.time.format(tf), 12f, R.color.muted))
            val bar = View(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = dp(4).toFloat()
                    setColor(if (h.temp < Rules.COOL_BELOW) getColor(R.color.amber) else Color.parseColor("#3A4A62"))
                }
            }
            val frac = if (max > min) (h.temp - min) / (max - min) else 0.5
            col.addView(bar, LinearLayout.LayoutParams(dp(8), dp(16 + (frac * 44).toInt())).apply {
                topMargin = dp(6); bottomMargin = dp(6)
            })
            col.addView(text("${Weather.r(h.temp)}°", 14f, R.color.text, bold = true))
            if (h.rain > Rules.RAIN_OVER) col.addView(text("${Weather.r(h.rain)}%", 11f, R.color.blue))
            box.addView(col, LinearLayout.LayoutParams(dp(44), LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun renderAlerts(f: Forecast) {
        val box = findViewById<LinearLayout>(R.id.alerts)
        box.removeAllViews()
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(text("Alerts", 16f, R.color.text, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(text("Next 24 hours", 12f, R.color.muted))
        box.addView(head, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        val active = Weather.alerts(f).filter { store.isOn(it.key) }.associateBy { it.key }
        val rows = listOf(
            Triple("Cool", "Below 13 °C", active["cool"] ?: active["cold"]),
            Triple("Cold", "Below 8 °C", active["cold"]),
            Triple("Humidity", "75% or more", active["humid"]),
            Triple("Wind", "Steady over 40 km/h", active["wind"]),
            Triple("Rain", "Chance over 50%", active["rain"]),
            Triple("Heat", "45 °C or more", active["heat"]),
            Triple("Dust / poor air", "PM10 150 µg/m³ or more", active["dust"]),
        )
        rows.forEach { (name, rule, a) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
            }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(text(name, 14f, R.color.text, bold = true))
            col.addView(text(if (a != null) a.text else rule, 12f, R.color.muted))
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            val pill = text(if (a != null) "Active" else "No", 12f, if (a != null) R.color.bg else R.color.soft, bold = true).apply {
                setBackgroundResource(if (a == null) R.drawable.chip_off else if (a.strong) R.drawable.chip_strong else R.drawable.chip_info)
                setPadding(dp(10), dp(4), dp(10), dp(4))
            }
            row.addView(pill, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
            box.addView(View(this).apply { setBackgroundColor(getColor(R.color.line)) }, LinearLayout.LayoutParams(-1, dp(1)))
            box.addView(row)
        }
    }

    private fun renderKids(f: Forecast) {
        val box = findViewById<LinearLayout>(R.id.kids)
        box.removeAllViews()
        val k = Weather.kids(f)
        if (!store.isOn("kids") || k == null) {
            box.visibility = View.GONE
            return
        }
        box.visibility = View.VISIBLE
        val day = if (k.date == f.now.toLocalDate()) "Today" else
            k.date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.US)
        box.addView(text("KIDS · SCHOOL MORNING", 12f, R.color.amber, bold = true).apply { letterSpacing = 0.06f })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        listOf("girl", "boy").forEach { g ->
            val iv = ImageView(this).apply {
                setImageResource(resources.getIdentifier("kid_${g}_${k.outfit.key}", "drawable", packageName))
                scaleType = ImageView.ScaleType.FIT_END
                contentDescription = "Kid outfit"
            }
            row.addView(iv, LinearLayout.LayoutParams(dp(56), dp(98)).apply { marginEnd = dp(6) })
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(k.outfit.wear, 18f, R.color.text, bold = true))
        col.addView(text("$day 07:00 · ${Weather.r(k.temp)} °C", 13f, R.color.soft).apply { setPadding(0, dp(4), 0, 0) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(10) })
        box.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }

    private fun renderSettings() {
        val box = findViewById<LinearLayout>(R.id.settings)
        box.removeAllViews()
        box.addView(text("Notifications", 16f, R.color.text, bold = true), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        val items = ALERT_TYPES + listOf(
            "summary" to "Morning summary at 07:00",
            "kids" to "Kids' school outfit",
        )
        items.forEach { (key, label) ->
            val sw = Switch(this).apply {
                text = label
                textSize = 14f
                setTextColor(getColor(R.color.text))
                isChecked = store.isOn(key)
                minHeight = dp(48)
                setOnCheckedChangeListener { _, on ->
                    store.setOn(key, on)
                    render()
                    Widgets.updateAll(this@MainActivity)
                }
            }
            box.addView(sw, LinearLayout.LayoutParams(-1, -2))
        }
    }

    // ---------------------------------------------------------------- updates

    private fun currentVersion(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "0"
    } catch (e: Exception) {
        "0"
    }

    private fun checkUpdate() {
        scope.launch {
            val latest = withContext(Dispatchers.IO) {
                try {
                    val c = URL("https://api.github.com/repos/mi7sen/weather-avatar/releases/latest").openConnection() as HttpURLConnection
                    c.connectTimeout = 10000
                    c.readTimeout = 10000
                    c.setRequestProperty("Accept", "application/vnd.github+json")
                    val body = c.inputStream.bufferedReader().use { it.readText() }
                    c.disconnect()
                    JSONObject(body).getString("tag_name").removePrefix("v")
                } catch (e: Exception) {
                    null
                }
            } ?: return@launch
            if (newer(latest, currentVersion())) {
                findViewById<LinearLayout>(R.id.update).visibility = View.VISIBLE
                findViewById<TextView>(R.id.updateText).text = "New version $latest is ready."
                findViewById<Button>(R.id.updateBtn).setOnClickListener {
                    startActivity(Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://github.com/mi7sen/weather-avatar/releases/latest/download/WeatherAvatar.apk")))
                }
            }
        }
    }

    private fun newer(a: String, b: String): Boolean {
        val x = a.split(".").map { it.toIntOrNull() ?: 0 }
        val y = b.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(i) { 0 }
            val q = y.getOrElse(i) { 0 }
            if (p != q) return p > q
        }
        return false
    }

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = sp
        setTextColor(getColor(color))
        if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------------------------------------------------------------- permissions

    private fun askPermissions() {
        val need = mutableListOf<String>()
        if (!Locator.hasFine(this)) {
            need += Manifest.permission.ACCESS_FINE_LOCATION
            need += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) need += Manifest.permission.POST_NOTIFICATIONS
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        updateBanner()
        if (Locator.hasFine(this)) refresh(false)
    }

    private fun updateBanner() {
        val banner = findViewById<LinearLayout>(R.id.banner)
        val txt = findViewById<TextView>(R.id.bannerText)
        val btn = findViewById<Button>(R.id.bannerBtn)
        when {
            !Locator.hasFine(this) -> {
                banner.visibility = View.VISIBLE
                txt.text = "Location is needed to check the weather where you are."
                btn.text = "Allow location"
                btn.setOnClickListener { askPermissions() }
            }
            !Locator.hasBackground(this) -> {
                banner.visibility = View.VISIBLE
                txt.text = "For hourly checks while the app is closed, set location to \"Allow all the time\"."
                btn.text = "Open settings"
                btn.setOnClickListener {
                    if (Build.VERSION.SDK_INT >= 30) {
                        requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2)
                    } else {
                        openAppSettings()
                    }
                }
            }
            else -> banner.visibility = View.GONE
        }
    }

    private fun openAppSettings() {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
    }

    private fun updateBatteryButton() {
        val pm = getSystemService(PowerManager::class.java)
        val ok = pm.isIgnoringBatteryOptimizations(packageName)
        findViewById<Button>(R.id.battery).text = if (ok) "Battery: unrestricted ✓" else "Set battery: unrestricted"
    }

    @android.annotation.SuppressLint("BatteryLife")
    private fun askBattery() {
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            openAppSettings()
        } else {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }
}
