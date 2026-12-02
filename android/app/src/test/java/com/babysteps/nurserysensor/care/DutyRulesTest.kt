package com.babysteps.nurserysensor.care

import com.babysteps.nurserysensor.care.domain.Dates
import com.babysteps.nurserysensor.care.duty.Duty
import com.babysteps.nurserysensor.care.model.CareEvent
import com.babysteps.nurserysensor.care.model.EventType
import com.babysteps.nurserysensor.nursery.NurseryStats
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.time.Instant
import java.util.Locale
import java.util.TimeZone

/** On duty: which alerts fire, once, at which edge of each care window. */
class DutyRulesTest {
    @Before fun setUp() { TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles")); Locale.setDefault(Locale.US) }

    private var n=0
    private fun event(type: String,at: Instant,vararg fields: Pair<String,Any>)=CareEvent(JSONObject().put("id","e${n++}").put("babyId","baby").put("type",type).put("startedAt",at.toString()).apply { fields.forEach { (k,v) -> put(k,v) } })
    private fun at(local: String)=java.time.LocalDateTime.parse(local).atZone(Dates.zone).toInstant()
    private fun stats(asleep: Long?=null,wokeAgo: Long?=null,crying: Boolean=false)=NurseryStats(state=if(asleep!=null) "asleep" else "awake",video="ok",reportAge=0,inBed=600,
        asleep=asleep,wokeAgo=wokeAgo,settle=null,settling=false,crying=crying,fussing=false,lastCryAgo=null,movesPerMinute=0,windowHours=12,totalAsleep=0,longestSleep=0,wakes=0,cries=0)

    private val fed=listOf(event("feed",at("2026-11-29T03:12"),"method" to "nursing"))
    private val on=Duty.Settings(onDuty=true,feed=Duty.At.START,diaper=Duty.At.OFF,sleep=Duty.At.OFF,bath=Duty.At.OFF)

    @Test fun feedAlertsEarlyOnceAndNotDuringAFeed() {
        // Fed 3:12: 100 minutes later is 4:52, before the app's 2-hour window (5:12).
        assertTrue(Duty.careAlerts(on,fed,emptyMap(),at("2026-11-29T04:51"),emptySet()).isEmpty())
        val open=Duty.careAlerts(on,fed,emptyMap(),at("2026-11-29T04:52"),emptySet(),"Theo").single()
        assertEquals("Feed soon",open.title)
        assertTrue(open.text,open.text.startsWith("Theo was last fed 1h 40m ago"))
        assertTrue(Duty.careAlerts(on,fed,emptyMap(),at("2026-11-29T04:53"),setOf(open.key)).isEmpty())
        assertTrue(Duty.careAlerts(on,fed,mapOf(EventType.FEED to at("2026-11-29T04:50")),at("2026-11-29T04:53"),emptySet()).isEmpty())
        // Too late to be useful (duty started long after): skipped.
        assertTrue(Duty.careAlerts(on,fed,emptyMap(),at("2026-11-29T06:30"),emptySet()).isEmpty())
        // A later setting than the app's window: the window wins.
        assertEquals(1,Duty.careAlerts(on.copy(feedAfterMinutes=150),fed,emptyMap(),at("2026-11-29T05:12"),emptySet()).size)
    }

    @Test fun dutyHoursAndSpeech() {
        val s=Duty.Settings(hours=true,startMinute=5*60,endMinute=8*60+30,speak=Duty.Speak.EARBUDS)
        assertFalse(Duty.active(s,at("2026-11-29T04:59")))
        assertTrue(Duty.active(s,at("2026-11-29T05:00")))
        assertTrue(Duty.active(s,at("2026-11-29T08:29")))
        assertFalse(Duty.active(s,at("2026-11-29T08:30")))
        assertTrue(Duty.active(s.copy(hours=false,onDuty=true),at("2026-11-29T13:00")))
        assertTrue(Duty.active(s.copy(startMinute=22*60,endMinute=6*60),at("2026-11-29T02:00")))  // overnight hours
        assertTrue(Duty.shouldSpeak(s,at("2026-11-29T06:00"),earbuds=true))
        assertFalse(Duty.shouldSpeak(s,at("2026-11-29T06:00"),earbuds=false))
        assertFalse(Duty.shouldSpeak(s,at("2026-11-29T12:00"),earbuds=true))  // off duty: silent
        assertTrue(Duty.shouldSpeak(s.copy(speak=Duty.Speak.ALWAYS),at("2026-11-29T06:00"),earbuds=false))
        assertEquals(at("2026-11-30T05:00"),Duty.nextStart(s,at("2026-11-29T05:00")))
        assertEquals(at("2026-11-29T05:00"),Duty.nextStart(s,at("2026-11-29T04:00")))
        assertEquals(330,Duty.parseClock("5:30")); assertEquals(510,Duty.parseClock("08:30")); assertNull(Duty.parseClock("25:00"))
    }

    @Test fun careFollowingAnAlertIsTimed() {
        val alert=at("2026-11-29T04:52")
        val pending=listOf(Duty.Pending("feed:x","feed",alert),Duty.Pending("diaper:x","diaper",alert))
        val events=fed+event("feed",at("2026-11-29T05:40"),"method" to "bottle")
        val r=Duty.resolve(pending,events,at("2026-11-29T05:45")).toMap()
        assertEquals(48L,r[pending[0]])
        assertFalse(pending[1] in r)  // still waiting
        assertNull(Duty.resolve(pending.drop(1),events,at("2026-11-29T09:00")).single().second)  // given up: missed
        // Bottle logged as starting a little before the alert (backdated): negative, care was already under way.
        assertEquals(-5L,Duty.resolve(pending.take(1),fed+event("feed",at("2026-11-29T04:47")),at("2026-11-29T05:00")).single().second)
    }

    @Test fun endOfWindowAlertsAtTheClose() {
        val end=on.copy(feed=Duty.At.END)
        assertTrue(Duty.careAlerts(end,fed,emptyMap(),at("2026-11-29T05:30"),emptySet()).isEmpty())
        assertEquals("Feed window closing",Duty.careAlerts(end,fed,emptyMap(),at("2026-11-29T06:12"),emptySet()).single().title)
        assertTrue(Duty.careAlerts(on.copy(feed=Duty.At.OFF),fed,emptyMap(),at("2026-11-29T04:52"),emptySet()).isEmpty())
    }

    @Test fun bathWaitsForDaytime() {
        val bath=listOf(event("bath",at("2026-11-26T20:00")))
        val s=on.copy(feed=Duty.At.OFF,bath=Duty.At.START)
        assertTrue(Duty.careAlerts(s,bath,emptyMap(),at("2026-11-28T21:00"),emptySet()).isEmpty())  // window opened, but it's night
        assertEquals("Bath day",Duty.careAlerts(s,bath,emptyMap(),at("2026-11-29T09:00"),emptySet()).single().title)
    }

    @Test fun cameraWokeOncePerWakeAndCryingSpacedOut() {
        val now=at("2026-11-29T06:00")
        val woke=Duty.nurseryAlerts(on,stats(wokeAgo=40),now,null,null,"Theo").single()
        assertEquals("Theo woke",woke.title)
        assertTrue(Duty.nurseryAlerts(on,stats(wokeAgo=60),now.plusSeconds(20),now.minusSeconds(40),null).isEmpty())  // same wake
        assertTrue(Duty.nurseryAlerts(on,stats(asleep=600),now,null,null).isEmpty())
        assertTrue(Duty.nurseryAlerts(on,stats(wokeAgo=900),now,null,null).isEmpty())  // old news
        assertTrue(Duty.nurseryAlerts(on.copy(woke=false),stats(wokeAgo=40),now,null,null).isEmpty())
        val cry=on.copy(woke=false,crying=true)
        assertEquals("crying",Duty.nurseryAlerts(cry,stats(crying=true),now,null,null).single().kind)
        assertTrue(Duty.nurseryAlerts(cry,stats(crying=true),now,null,now.minusSeconds(300)).isEmpty())
        assertEquals(1,Duty.nurseryAlerts(cry,stats(crying=true),now,null,now.minusSeconds(660)).size)
        assertTrue(Duty.nurseryAlerts(cry,null,now,null,null).isEmpty())
    }

    @Test fun alertContextRecordsTheLogAndCamera() {
        val c=Duty.context(fed,emptyMap(),stats(wokeAgo=40),at("2026-11-29T05:12"))
        assertEquals(120,c.getInt("sinceFeedMin"))
        assertEquals(40,c.getJSONObject("camera").getInt("wokeAgoS"))
    }
}
