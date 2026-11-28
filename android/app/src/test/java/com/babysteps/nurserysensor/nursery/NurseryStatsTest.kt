package com.babysteps.nurserysensor.nursery

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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

    @Test fun barsStayFlatOnTheBackgroundAndRiseForASoundOverIt() {
        val bars=Background()
        val hiss=0.03                                           // white noise machine, about -30 dBFS
        val r=java.util.Random(1)
        // Ten seconds of the machine, wobbling a dB or two either way: nothing shows.
        val settled=(0 until 200).map { bars.level(hiss*(1+0.2*(r.nextDouble()-0.5))) }
        assertEquals(0f,settled.drop(20).maxOrNull()!!,0f)
        // A cry 20 dB over it shows; one 40 dB over fills the bar.
        assertEquals((20-Background.MARGIN)/Background.RANGE,bars.level(hiss*10).toDouble(),0.02)
        assertEquals(1f,bars.level(hiss*100))
        // A minute of crying barely moves the background, so the bars keep showing it.
        repeat(1200) { bars.level(hiss*10) }
        assertTrue(bars.level(hiss*10)>0.2f)
        // And a quieter room is learned quickly.
        repeat(100) { bars.level(hiss/4) }
        assertEquals(0f,bars.level(hiss/4))
        assertTrue(bars.level(hiss)>0f)
    }

    @Test fun parsesThePoseForTheOverlay() {
        val points=org.json.JSONArray((0 until 17).map { org.json.JSONArray(listOf(0.5+it/100.0,0.3,if(it<3) 0.6 else 0.1)) })
        val o=org.json.JSONObject().put("state","asleep").put("pose",org.json.JSONObject().put("present",true).put("score",0.41)
            .put("position_guess","back").put("keypoints",points))
        val pose=NurseryStats.parse(o).pose!!
        org.junit.Assert.assertTrue(pose.present)
        org.junit.Assert.assertEquals("on back",pose.positionLabel)
        org.junit.Assert.assertEquals(0.51f,pose.points[1].first,1e-4f)
        org.junit.Assert.assertNull(NurseryStats.parse(org.json.JSONObject().put("state","asleep")).pose)
    }
}
