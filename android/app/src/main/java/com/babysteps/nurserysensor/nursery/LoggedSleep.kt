package com.babysteps.nurserysensor.nursery

import java.time.Duration
import java.time.Instant

/**
 * What the log says about sleep right now, next to what the nursery camera sees, for the
 * live view. When they disagree for a while, [suggest] names the entry the camera would
 * make — the live view offers it as the usual sleep form, filled in, for someone to save.
 * The camera never writes anything itself (AGENTS.md: camera sleeps are suggestions).
 */
data class LoggedSleep(
    /** A running timer or an open sleep entry: asleep since then. */
    val asleepSince: Instant?,
    /** Otherwise, when the last logged sleep ended. */
    val wokeAt: Instant?,
) {
    sealed interface Suggestion
    /** The camera has him asleep since [start]; the log has him awake. */
    data class LogSleep(val start: Instant) : Suggestion
    /** The camera has him awake since [end]; the log has him asleep. */
    data class LogWake(val end: Instant) : Suggestion

    fun suggest(stats: NurseryStats,now: Instant): Suggestion? {
        if(stats.video!="ok" || stats.state=="paused") return null   // the camera can't see: no opinion
        val asleep=stats.asleep
        if(asleep!=null) {
            if(asleepSince!=null || asleep<SETTLE.seconds) return null
            val start=now.minusSeconds(asleep)
            // A wake logged after the camera's start is someone's record of this very sleep ending: leave it.
            if(wokeAt!=null && !wokeAt.isBefore(start)) return null
            return LogSleep(start)
        }
        if(asleepSince==null) return null
        val woke=stats.wokeAgo?.let { now.minusSeconds(it) }?.takeIf { it.isAfter(asleepSince) }
        // Out of bed counts as awake straight away; awake in bed only once it has lasted.
        if(stats.state!="absent" && (woke==null || Duration.between(woke,now)<SETTLE)) return null
        return LogWake(woke ?: now)
    }

    companion object {
        /** How long the camera must disagree before the live view offers a change. */
        val SETTLE: Duration=Duration.ofMinutes(5)
    }
}
