package com.babysteps.nurserysensor.nursery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class LoggedSleepTest {
    private val now=Instant.parse("2026-11-23T16:30:00Z")
    private fun stats(state: String,asleep: Long?=null,wokeAgo: Long?=null,video: String="ok")=NurseryStats(state=state,video=video,reportAge=1,inBed=600,asleep=asleep,
        wokeAgo=wokeAgo,settle=null,settling=false,crying=false,fussing=false,lastCryAgo=null,movesPerMinute=0,windowHours=12,totalAsleep=0,longestSleep=0,wakes=0,cries=0)
    private fun min(m: Long)=now.minusSeconds(m*60)

    @Test fun offersToLogASleepTheCameraSeesAndTheLogDoesNot() {
        val awake=LoggedSleep(asleepSince=null,wokeAt=min(90))
        assertEquals(LoggedSleep.LogSleep(min(20)),awake.suggest(stats("asleep",asleep=20*60),now))
        assertNull(awake.suggest(stats("asleep",asleep=3*60),now))                       // just dropped off: wait
        assertNull(LoggedSleep(null,wokeAt=min(10)).suggest(stats("asleep",asleep=20*60),now))  // a wake logged since: theirs stands
        assertNull(LoggedSleep(asleepSince=min(25),wokeAt=null).suggest(stats("asleep",asleep=20*60),now))  // already logged
    }

    @Test fun offersToLogAWakeTheCameraSeesAndTheLogDoesNot() {
        val asleep=LoggedSleep(asleepSince=min(120),wokeAt=null)
        assertEquals(LoggedSleep.LogWake(min(8)),asleep.suggest(stats("awake",wokeAgo=8*60),now))
        assertNull(asleep.suggest(stats("awake",wokeAgo=2*60),now))                      // a brief stir: wait
        assertEquals(LoggedSleep.LogWake(min(3)),asleep.suggest(stats("absent",wokeAgo=3*60),now))  // picked up
        assertEquals(LoggedSleep.LogWake(now),asleep.suggest(stats("absent"),now))      // gone, wake not seen
        assertNull(asleep.suggest(stats("awake",wokeAgo=200*60),now))                   // that wake was before this sleep
        assertNull(LoggedSleep(null,min(30)).suggest(stats("awake",wokeAgo=30*60),now)) // both awake
    }

    @Test fun saysNothingWhenTheCameraCannotSee() {
        assertNull(LoggedSleep(null,min(90)).suggest(stats("asleep",asleep=20*60,video="dark"),now))
        assertNull(LoggedSleep(min(120),null).suggest(stats("paused"),now))
    }
}
