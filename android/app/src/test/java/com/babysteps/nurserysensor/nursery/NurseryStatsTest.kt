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

class NurseryZoomTest {
    @Test fun centredBoxNeedsNoMoveOnlyScale() {
        val z=NurseryStats.zoom(1600f,900f,16f/9,NurseryStats.View(listOf(0.4f,0.4f,0.6f,0.6f),0))
        assertEquals(0f,z.x,0.01f); assertEquals(0f,z.y,0.01f)
        assertEquals(1/(0.2f*1.4f),z.scale,0.01f)
    }

    @Test fun boxCentreLandsOnTheScreenCentreAfterTurning() {
        val w=1080f; val h=2400f
        for(turn in listOf(0,90,180,270)) {
            val v=NurseryStats.View(listOf(0.5f,0.4f,0.7f,0.8f),turn)
            val z=NurseryStats.zoom(w,h,16f/9,v)
            // Where the box centre ends up: R·S·(p - c) + c + move.
            val vh=w*9/16; val top=(h-vh)/2
            val px=(0.6f*w)-w/2; val py=(top+0.6f*vh)-h/2
            val a=Math.toRadians(turn.toDouble())
            val ex=(px*z.scale*Math.cos(a)-py*z.scale*Math.sin(a)).toFloat()+z.x
            val ey=(px*z.scale*Math.sin(a)+py*z.scale*Math.cos(a)).toFloat()+z.y
            assertEquals(0f,ex,0.5f); assertEquals(0f,ey,0.5f)
        }
    }

    @Test fun readsViewAndPosition() {
        val s=NurseryStats.parse(org.json.JSONObject("""{"state":"asleep","view":{"box":[0.5,0.4,0.6,0.7],"turn":180,"at":"x"},
            "position":{"at":"2026-11-23T00:50:00+00:00","baby_present":true,"position":"back","face_visible":true,"face_covered":"no","head_at":"bottom"}}"""))
        assertEquals(180,s.view!!.turn)
        assertEquals("AI check (test): on back · face visible · 5m ago",s.position!!.summary(java.time.Instant.parse("2026-11-23T00:55:00Z").toEpochMilli()))
        assertNull(NurseryStats.parse(org.json.JSONObject("""{"state":"asleep","position":{"at":"2026-11-23T00:50:00+00:00","error":"x"}}""")).position)
    }
}
