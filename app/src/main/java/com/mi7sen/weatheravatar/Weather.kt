package com.mi7sen.weatheravatar

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Alert thresholds. Change them here. */
object Rules {
    const val COOL_BELOW = 13.0      // °C
    const val COLD_BELOW = 8.0       // °C
    const val HUMID_AT = 75.0        // %
    const val WIND_OVER = 40.0       // km/h, steady wind
    const val RAIN_OVER = 50.0       // % chance
    const val HOT_ABOVE = 28.0       // °C, outfit only
    const val HUMID_OUTFIT_MIN_TEMP = 24.0
    const val MORNING_HOUR = 7
    const val QUIET_FROM = 23        // no alert pop-ups 23:00 to 06:59
    const val QUIET_TO = 7
}

data class Hour(
    val time: LocalDateTime,
    val temp: Double,
    val humidity: Double,
    val wind: Double,
    val gust: Double,
    val rain: Double,
)

data class Forecast(
    val nowTemp: Double,
    val nowHumidity: Double,
    val nowWind: Double,
    val hours: List<Hour>,
    val now: LocalDateTime,
) {
    /** Hours from the current hour onward, for [count] hours. */
    fun next(count: Int): List<Hour> {
        val start = now.withMinute(0).withSecond(0).withNano(0)
        return hours.filter { !it.time.isBefore(start) }.take(count)
    }

    /** "Today" for the outfit: now until midnight, at least 12 hours. */
    fun today(): List<Hour> {
        val rest = next(24).filter { it.time.toLocalDate() == now.toLocalDate() }
        return if (rest.size >= 12) rest else next(12)
    }
}

data class Alert(val key: String, val title: String, val text: String, val strong: Boolean = false)

enum class Outfit(val key: String, val title: String, val wear: String) {
    HOT("hot", "Hot", "T-shirt, shorts and sunglasses"),
    MILD("mild", "Mild", "Long sleeve and jeans"),
    COOL("cool", "Cool", "Light jacket over a tee"),
    COLD("cold", "Cold", "Puffer, scarf, beanie and gloves"),
    RAIN("rain", "Rain", "Raincoat and umbrella"),
    WIND("wind", "Windy", "Windbreaker"),
    HUMID("humid", "Humid", "Linen shirt and shorts");

    companion object {
        fun of(key: String?): Outfit = values().firstOrNull { it.key == key } ?: MILD
    }
}

object Weather {
    private val TF = DateTimeFormatter.ofPattern("HH:mm")

    fun url(lat: Double, lon: Double): String =
        "https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
            "&current=temperature_2m,relative_humidity_2m,wind_speed_10m" +
            "&hourly=temperature_2m,relative_humidity_2m,wind_speed_10m,wind_gusts_10m,precipitation_probability" +
            "&timezone=auto&forecast_days=2&wind_speed_unit=kmh"

    /** Network call. Run off the main thread. */
    fun download(lat: Double, lon: Double): String {
        val c = URL(url(lat, lon)).openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 15000
        try {
            if (c.responseCode != 200) throw RuntimeException("HTTP ${c.responseCode}")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }

    fun parse(json: String): Forecast {
        val o = JSONObject(json)
        val cur = o.getJSONObject("current")
        val h = o.getJSONObject("hourly")
        val times = h.getJSONArray("time")
        val t = h.getJSONArray("temperature_2m")
        val rh = h.getJSONArray("relative_humidity_2m")
        val w = h.getJSONArray("wind_speed_10m")
        val g = h.getJSONArray("wind_gusts_10m")
        val p = h.getJSONArray("precipitation_probability")
        val hours = (0 until times.length()).map { i ->
            Hour(
                LocalDateTime.parse(times.getString(i)),
                t.optDouble(i, 0.0),
                rh.optDouble(i, 0.0),
                w.optDouble(i, 0.0),
                g.optDouble(i, 0.0),
                p.optDouble(i, 0.0),
            )
        }
        return Forecast(
            cur.optDouble("temperature_2m", 0.0),
            cur.optDouble("relative_humidity_2m", 0.0),
            cur.optDouble("wind_speed_10m", 0.0),
            hours,
            LocalDateTime.parse(cur.getString("time")),
        )
    }

    /** Alerts active within the next 24 hours. */
    fun alerts(f: Forecast): List<Alert> {
        val hs = f.next(24)
        if (hs.isEmpty()) return emptyList()
        val out = mutableListOf<Alert>()
        val minH = hs.minBy { it.temp }

        val firstCold = hs.firstOrNull { it.temp < Rules.COLD_BELOW }
        val firstCool = hs.firstOrNull { it.temp < Rules.COOL_BELOW }
        if (firstCold != null) {
            out += Alert("cold", "Cold: below 8 °C",
                "From ${firstCold.time.format(TF)}. Low ${r(minH.temp)} °C at ${minH.time.format(TF)}. Wear the puffer, scarf and gloves.", strong = true)
        } else if (firstCool != null) {
            out += Alert("cool", "Cool: below 13 °C",
                "From ${firstCool.time.format(TF)}. Low ${r(minH.temp)} °C at ${minH.time.format(TF)}. Take a light jacket.")
        }
        val hum = hs.maxBy { it.humidity }
        if (hum.humidity >= Rules.HUMID_AT) {
            val first = hs.first { it.humidity >= Rules.HUMID_AT }
            out += Alert("humid", "Humidity ${r(hum.humidity)}%",
                "75% or more from ${first.time.format(TF)}. Peak at ${hum.time.format(TF)}.")
        }
        val wind = hs.maxBy { it.wind }
        if (wind.wind > Rules.WIND_OVER) {
            val first = hs.first { it.wind > Rules.WIND_OVER }
            out += Alert("wind", "Wind ${r(wind.wind)} km/h",
                "Over 40 km/h from ${first.time.format(TF)}. Strongest at ${wind.time.format(TF)}.", strong = true)
        }
        val rain = hs.maxBy { it.rain }
        if (rain.rain > Rules.RAIN_OVER) {
            val first = hs.first { it.rain > Rules.RAIN_OVER }
            out += Alert("rain", "Rain ${r(rain.rain)}% chance",
                "Over 50% from ${first.time.format(TF)}. Take the umbrella.", strong = true)
        }
        return out
    }

    /** Outfit for the rest of today. Order: rain, cold, cool, wind, humid, hot, mild. */
    fun outfit(f: Forecast): Outfit {
        val hs = f.today()
        if (hs.isEmpty()) return Outfit.MILD
        val min = hs.minOf { it.temp }
        val max = hs.maxOf { it.temp }
        return when {
            hs.any { it.rain > Rules.RAIN_OVER } -> Outfit.RAIN
            min < Rules.COLD_BELOW -> Outfit.COLD
            min < Rules.COOL_BELOW -> Outfit.COOL
            hs.any { it.wind > Rules.WIND_OVER } -> Outfit.WIND
            hs.any { it.humidity >= Rules.HUMID_AT } && max >= Rules.HUMID_OUTFIT_MIN_TEMP -> Outfit.HUMID
            max > Rules.HOT_ABOVE -> Outfit.HOT
            else -> Outfit.MILD
        }
    }

    /** One line saying why this outfit. */
    fun reason(f: Forecast, o: Outfit): String {
        val hs = f.today()
        if (hs.isEmpty()) return ""
        val minH = hs.minBy { it.temp }
        val maxH = hs.maxBy { it.temp }
        return when (o) {
            Outfit.RAIN -> "Rain chance up to ${r(hs.maxOf { it.rain })}% today."
            Outfit.COLD, Outfit.COOL -> "Low ${r(minH.temp)} °C at ${minH.time.format(TF)}. High ${r(maxH.temp)} °C."
            Outfit.WIND -> "Wind up to ${r(hs.maxOf { it.wind })} km/h today."
            Outfit.HUMID -> "Humidity up to ${r(hs.maxOf { it.humidity })}%. High ${r(maxH.temp)} °C."
            Outfit.HOT -> "High ${r(maxH.temp)} °C at ${maxH.time.format(TF)}."
            Outfit.MILD -> "Between ${r(minH.temp)} and ${r(maxH.temp)} °C today."
        }
    }

    fun r(d: Double): Int = Math.round(d).toInt()
}
