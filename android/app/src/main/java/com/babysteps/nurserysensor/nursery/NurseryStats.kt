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
    /** Not asleep: seconds since the camera saw the last sleep end. */
    val wokeAgo: Long?=null,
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
    /** Where the analyzer last found him, for zooming; null when he's not in bed. */
    val view: View?=null,
    /** The experimental position check's last answer (log-only on the server; shown as a test here). */
    val position: Position?=null,
    /** The analyzer's latest pose (MoveNet), for the optional overlay; null when it's older than 30 s or off. */
    val pose: Pose?=null,
    /** The analyzer's crib area (left, top, right, bottom frame fractions): what the pose and movement look at. */
    val crib: List<Float>?=null,
) {
    /** [points] are 17 MoveNet keypoints as x, y frame fractions and a score; [guess] the experimental sleep position. */
    data class Pose(val present: Boolean,val score: Float,val guess: String,val points: List<Triple<Float,Float,Float>>) {
        val positionLabel get()=when(guess) { "back" -> "on back"; "side" -> "on side"; "stomach?" -> "on stomach?"; else -> "position unclear" }
        companion object {
            /** MoveNet's skeleton: pairs of keypoint indexes. */
            val EDGES=listOf(0 to 1,0 to 2,1 to 3,2 to 4,5 to 6,5 to 7,7 to 9,6 to 8,8 to 10,5 to 11,6 to 12,11 to 12,11 to 13,13 to 15,12 to 14,14 to 16)
            /** Limbs by side (MoveNet's own left/right, i.e. his): upper arm, forearm, thigh, shin. */
            val LEFT_LIMBS=listOf(5 to 7,7 to 9,11 to 13,13 to 15)
            val RIGHT_LIMBS=listOf(6 to 8,8 to 10,12 to 14,14 to 16)
            /** Shoulders and hips, in order round the torso. */
            val TORSO=listOf(5,6,12,11)
            /** Nose, eyes, ears. */
            val HEAD=0..4
        }
    }

    /** [box] is left, top, right, bottom as fractions of the frame; [turn] the clockwise degrees that put his head at the top. */
    data class View(val box: List<Float>,val turn: Int)

    data class Position(val at: java.time.Instant?,val babyPresent: Boolean,val position: String,val faceVisible: Boolean,val faceCovered: String,val headAt: String) {
        fun summary(nowMs: Long): String {
            val ago=at?.let { duration((nowMs-it.toEpochMilli())/1000) }
            val where=when(position) { "back" -> "on back"; "stomach" -> "on stomach?"; "side" -> "on side"; else -> "position unclear" }
            val face=when { faceCovered=="yes" -> "face covered?"; faceVisible -> "face visible"; else -> "face not seen" }
            return if(!babyPresent) "AI check (test): no baby seen${ago?.let { " · $it ago" } ?: ""}"
                   else "AI check (test): $where · $face${ago?.let { " · $it ago" } ?: ""}"
        }
    }

    /** A picture transform: scale about the centre, then [rotation] degrees clockwise, then move by [x], [y] pixels. */
    data class Zoom(val scale: Float,val x: Float,val y: Float,val rotation: Float) {
        companion object { val NONE=Zoom(1f,0f,0f,0f) }
    }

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
            wokeAgo = o.long("woke_ago"),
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
            view = o.optJSONObject("view")?.let { v -> v.optJSONArray("box")?.takeIf { it.length()==4 }?.let { b ->
                View(List(4) { b.getDouble(it).toFloat() }, v.optInt("turn")) } },
            position = o.optJSONObject("position")?.let { p -> Position(
                at = runCatching { java.time.OffsetDateTime.parse(p.getString("at")).toInstant() }.getOrNull(),
                babyPresent = p.optBoolean("baby_present", true), position = p.optString("position", "unclear"),
                faceVisible = p.optBoolean("face_visible"), faceCovered = p.optString("face_covered", "unclear"),
                headAt = p.optString("head_at", "unclear")) }?.takeIf { o.getJSONObject("position").has("position") },
            pose = o.optJSONObject("pose")?.let { p -> p.optJSONArray("keypoints")?.takeIf { it.length()==17 }?.let { k ->
                Pose(p.optBoolean("present"),p.optDouble("score",0.0).toFloat(),p.optString("position_guess","unclear"),
                    List(17) { i -> k.getJSONArray(i).let { Triple(it.getDouble(0).toFloat(),it.getDouble(1).toFloat(),it.getDouble(2).toFloat()) } }) } },
            crib = o.optJSONArray("crib")?.takeIf { it.length()==4 }?.let { b -> List(4) { b.getDouble(it).toFloat() } },
        )

        /**
         * The transform that fills a [width]×[height] screen with [view]'s box (plus a margin), head up, when the
         * video (aspect [videoAspect]) is shown fitted and centred. Scale and turn are about the screen's centre,
         * so the box's centre is moved there: move = -(turn · scale · (boxCentre - screenCentre)).
         */
        fun zoom(width: Float, height: Float, videoAspect: Float, view: View, margin: Float = 1.4f): Zoom {
            val (vw, vh) = if (width / height > videoAspect) height * videoAspect to height else width to width / videoAspect
            val left = (width - vw) / 2; val top = (height - vh) / 2
            val (l, t, r, b) = view.box
            val dx = left + (l + r) / 2 * vw - width / 2
            val dy = top + (t + b) / 2 * vh - height / 2
            val quarter = (view.turn / 90) % 2 != 0
            val bw = (r - l) * vw * margin; val bh = (b - t) * vh * margin
            val scale = minOf(width / (if (quarter) bh else bw), height / (if (quarter) bw else bh)).coerceIn(1f, 5f)
            val a = Math.toRadians(view.turn.toDouble())
            val sx = dx * scale; val sy = dy * scale
            val x = -(sx * Math.cos(a) - sy * Math.sin(a)).toFloat()
            val y = -(sx * Math.sin(a) + sy * Math.cos(a)).toFloat()
            return Zoom(scale, x, y, view.turn.toFloat())
        }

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
