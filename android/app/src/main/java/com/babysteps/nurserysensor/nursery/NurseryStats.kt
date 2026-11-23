package com.babysteps.nurserysensor.nursery

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * What the home server's nursery analyzer sees right now (HomeLab
 * `cameras/analyzer`, GET /live on home Wi-Fi): durations in seconds, for the
 * live view's KPIs. Nothing here goes through BabySteps.
 */
data class NurseryStats(
    val state: String,
    val video: String,
    /** How far the analysis lags the camera, in seconds. */
    val reportAge: Long?,
    val inBed: Long?,
    val asleep: Long?,
    /** Asleep: how long this sleep took to come. In bed and awake: how long so far. */
    val settle: Long?,
    val settling: Boolean,
    val crying: Boolean,
    val fussing: Boolean,
    val lastCryAgo: Long?,
    val movesPerMinute: Int,
    val windowHours: Int,
    val totalAsleep: Long,
    val longestSleep: Long,
    val wakes: Int,
    val cries: Int,
) {
    /** The headline, e.g. "Asleep", "Crying", "Settling", "Not in bed". */
    val headline get() = when {
        crying -> "Crying"
        fussing -> "Fussing"
        state == "asleep" -> "Asleep"
        state == "settling" -> "Settling"
        state == "awake" -> "Awake in bed"
        state == "absent" -> "Not in bed"
        state == "paused" -> "Analysis paused"
        else -> state.replaceFirstChar { it.uppercase() }
    }

    companion object {
        fun parse(o: JSONObject) = NurseryStats(
            state = o.optString("state", "unknown"),
            video = o.optString("video", "none"),
            reportAge = o.long("report_age"),
            inBed = o.long("in_bed"),
            asleep = o.long("asleep"),
            settle = o.long("settle"),
            settling = o.optBoolean("settling"),
            crying = o.optBoolean("crying"),
            fussing = o.optBoolean("fussing"),
            lastCryAgo = o.long("last_cry_ago"),
            movesPerMinute = o.optInt("moves_per_min"),
            windowHours = o.optInt("window_hours", 12),
            totalAsleep = o.optLong("total_asleep"),
            longestSleep = o.optLong("longest_sleep"),
            wakes = o.optInt("wakes"),
            cries = o.optInt("cries"),
        )

        private fun JSONObject.long(name: String): Long? = if (isNull(name)) null else optLong(name)

        /** GET [address]/live; null when the server can't be reached (away from home, or it's down). */
        suspend fun fetch(address: String): NurseryStats? = withContext(Dispatchers.IO) {
            runCatching {
                val c = URL(address.trimEnd('/') + "/live").openConnection() as HttpURLConnection
                c.connectTimeout = 3_000; c.readTimeout = 3_000
                try {
                    if (c.responseCode != 200) null else parse(JSONObject(c.inputStream.bufferedReader().readText()))
                } finally { c.disconnect() }
            }.getOrNull()
        }

        /** 45 → "45s", 720 → "12m", 4380 → "1h 13m"; null → "—". */
        fun duration(seconds: Long?): String = when {
            seconds == null || seconds < 0 -> "—"
            seconds < 60 -> "${seconds}s"
            seconds < 3600 -> "${seconds / 60}m"
            else -> "${seconds / 3600}h ${(seconds % 3600 / 60).toString().padStart(2, '0')}m"
        }
    }
}
