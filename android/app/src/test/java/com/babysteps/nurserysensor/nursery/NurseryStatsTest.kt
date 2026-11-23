package com.babysteps.nurserysensor.nursery

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NurseryStatsTest {
    @Test fun readsTheAnalyzersLiveReport() {
        val s=NurseryStats.parse(JSONObject("""{"state":"asleep","video":"ok","report_age":2,"in_bed":5400,"asleep":3600,"settle":900,
            "settling":false,"crying":false,"fussing":false,"last_cry_ago":null,"moves_per_min":0,"window_hours":12,
            "total_asleep":7200,"longest_sleep":3600,"wakes":1,"cries":2}"""))
        assertEquals("Asleep",s.headline)
        assertEquals(3600L,s.asleep); assertNull(s.lastCryAgo); assertEquals(2,s.cries)
        assertEquals("Crying",s.copy(crying=true).headline)
        assertEquals("Not in bed",s.copy(state="absent").headline)
    }

    @Test fun formatsDurations() {
        assertEquals("—",NurseryStats.duration(null))
        assertEquals("45s",NurseryStats.duration(45))
        assertEquals("12m",NurseryStats.duration(720))
        assertEquals("1h 13m",NurseryStats.duration(4380))
        assertEquals("10h 05m",NurseryStats.duration(36300))
    }

    @Test fun soundLevelsMapToBarHeights() {
        assertEquals(0f,LevelMeter.level(0.0))
        assertEquals(0f,LevelMeter.level(0.0005))       // below -60 dBFS
        assertEquals(1f,LevelMeter.level(0.5))          // above -10 dBFS
        assertEquals(0.8f,LevelMeter.level(0.1),0.01f)  // -20 dBFS
    }
}
