package com.babysteps.nurserysensor.care.duty

import android.content.Context
import com.babysteps.nurserysensor.care.domain.Cadence
import com.babysteps.nurserysensor.care.domain.Dates
import com.babysteps.nurserysensor.care.domain.Diapers
import com.babysteps.nurserysensor.care.domain.SleepPrediction
import com.babysteps.nurserysensor.care.domain.Summary
import com.babysteps.nurserysensor.care.model.CareEvent
import com.babysteps.nurserysensor.care.model.EventType
import com.babysteps.nurserysensor.nursery.NurseryStats
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant

/**
 * On duty: this phone alerts the parent whose shift it is to the baby's care windows (the same
 * predictions as the Home cards: feed, diaper, sleep, bath) and to what the nursery camera sees
 * (woke, crying), spoken or as a notification. Per phone, not per family: each parent turns it on
 * for their own shift. [DutyService] does the watching; this file is the settings and the rules.
 */
object Duty {
    /** When in a care window to alert: not at all, as it opens, or as it closes with nothing logged. */
    enum class At(val label: String) { OFF("Off"), START("Opens"), END("Closes") }

    /** When an alert is read aloud (only while on duty): never, only with earbuds or headphones in, or always. */
    enum class Speak(val label: String) { NEVER("Never"), EARBUDS("Earbuds in"), ALWAYS("Always") }

    data class Settings(
        /** On duty right now, by hand (the checkbox), whatever the hours say. */
        val onDuty: Boolean=false,
        val speak: Speak=Speak.EARBUDS,
        /** On duty every day between these (local, minutes after midnight). */
        val hours: Boolean=false,
        val startMinute: Int=5*60,
        val endMinute: Int=8*60+30,
        /** Off duty: alerts still arrive as silent notifications. */
        val allDay: Boolean=false,
        /** Notifications without sound (speech, when it's on, is the sound). */
        val silent: Boolean=true,
        /** The feed alert "as it opens" comes this long after the last feed if that's before the app's window. */
        val feedAfterMinutes: Int=100,
        val feed: At=At.START,
        val diaper: At=At.END,
        val sleep: At=At.OFF,
        val bath: At=At.OFF,
        val woke: Boolean=true,
        val crying: Boolean=false,
    ) {
        val watchesCamera get()=woke || crying
        /** The service has work to do at all: on duty now, duty hours to wait for, or all-day alerts. */
        val running get()=onDuty || hours || allDay
    }

    fun inHours(s: Settings,now: Instant): Boolean {
        if(!s.hours) return false
        val m=now.atZone(Dates.zone).let { it.hour*60+it.minute }
        return if(s.startMinute<=s.endMinute) m>=s.startMinute && m<s.endMinute else m>=s.startMinute || m<s.endMinute
    }

    /** On duty now: by hand or by the hours. Off duty, alerts are silent notifications (if [Settings.allDay]). */
    fun active(s: Settings,now: Instant)=s.onDuty || inHours(s,now)

    /** Whether an alert should be read aloud now. With earbuds it goes only to them. */
    fun shouldSpeak(s: Settings,now: Instant,earbuds: Boolean)=active(s,now) && when(s.speak) { Speak.NEVER -> false; Speak.EARBUDS -> earbuds; Speak.ALWAYS -> true }

    /** The next duty start after [now], for the alarm that wakes the service. */
    fun nextStart(s: Settings,now: Instant): Instant? {
        if(!s.hours) return null
        val z=now.atZone(Dates.zone)
        val today=z.toLocalDate().atStartOfDay(Dates.zone).plusMinutes(s.startMinute.toLong())
        return (if(today.toInstant().isAfter(now)) today else today.plusDays(1)).toInstant()
    }

    fun clock(minute: Int)="%d:%02d".format(minute/60,minute%60)
    /** "5:00" or "05:00" -> 300; null when it isn't a time. */
    fun parseClock(text: String): Int? = Regex("^(\\d{1,2}):(\\d{2})$").find(text.trim())?.destructured?.let { (h,m) ->
        val hh=h.toInt(); val mm=m.toInt(); if(hh in 0..23 && mm in 0..59) hh*60+mm else null }

    data class Alert(val key: String,val kind: String,val title: String,val text: String)

    /** An alert whose moment passed longer ago than this (the phone was off, duty just started) is skipped. */
    const val LATE_MINUTES=60L
    /** Baths are a daytime job: a bath window that turns at night waits for these hours. */
    val BATH_HOURS=9..19
    /** The camera's "woke" can repeat on a restart; one alert per wake this far apart. */
    const val WOKE_GAP_MINUTES=20L
    const val CRY_GAP_MINUTES=10L

    private const val PREFS="babysteps-duty"

    fun load(context: Context): Settings {
        val p=context.applicationContext.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        fun at(key: String,default: At)=runCatching { At.valueOf(p.getString(key,default.name)!!) }.getOrDefault(default)
        val d=Settings()
        // Before duty hours the choice was spoken or not.
        val speak=p.getString("speak",null)?.let { runCatching { Speak.valueOf(it) }.getOrNull() } ?: if(p.getBoolean("spoken",false)) Speak.ALWAYS else d.speak
        return Settings(p.getBoolean("onDuty",false),speak,p.getBoolean("hours",d.hours),p.getInt("startMinute",d.startMinute),p.getInt("endMinute",d.endMinute),
            p.getBoolean("allDay",d.allDay),p.getBoolean("silent",d.silent),p.getInt("feedAfter",d.feedAfterMinutes),
            at("feed",d.feed),at("diaper",d.diaper),at("sleep",d.sleep),at("bath",d.bath),p.getBoolean("woke",d.woke),p.getBoolean("crying",d.crying))
    }

    fun save(context: Context,s: Settings) {
        val before=load(context)
        context.applicationContext.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().putBoolean("onDuty",s.onDuty).putString("speak",s.speak.name)
            .putBoolean("hours",s.hours).putInt("startMinute",s.startMinute).putInt("endMinute",s.endMinute).putBoolean("allDay",s.allDay)
            .putBoolean("silent",s.silent).putInt("feedAfter",s.feedAfterMinutes)
            .putString("feed",s.feed.name).putString("diaper",s.diaper.name).putString("sleep",s.sleep.name).putString("bath",s.bath.name)
            .putBoolean("woke",s.woke).putBoolean("crying",s.crying).apply()
        if(before.onDuty!=s.onDuty) log(context,JSONObject().put("event",if(s.onDuty) "on" else "off").put("via","manual"))
    }

    // ── Rules (pure, tested) ────────────────────────────────────────────────────

    private fun due(at: At,start: Instant,end: Instant,now: Instant): Instant? = when(at) { At.OFF -> null; At.START -> start; At.END -> end }
        ?.takeIf { !now.isBefore(it) && now.isBefore(it.plusSeconds(LATE_MINUTES*60)) }

    private fun minutes(from: Instant,to: Instant)=Math.round((to.toEpochMilli()-from.toEpochMilli())/60_000.0)

    /**
     * Care-window alerts due now that haven't fired. `events` newest first (`Tracker.eventsFor`);
     * `timers` the running timers on this phone. Each window gives one key per edge, so logging the
     * feed (a new window) re-arms it, and a repeat poll doesn't alert twice.
     */
    fun careAlerts(s: Settings,events: List<CareEvent>,timers: Map<EventType,Instant>,now: Instant,fired: Set<String>,name: String="Baby"): List<Alert> {
        val out=ArrayList<Alert>()
        fun add(kind: String,at: At,start: Instant,end: Instant,title: String,text: String) {
            due(at,start,end,now) ?: return
            val key="$kind:${at.name}:${start.epochSecond/60}"
            if(key !in fired) out.add(Alert(key,kind,title,text))
        }
        val feeding=timers[EventType.FEED]!=null
        if(!feeding) Cadence.nextFeed(events,now)?.let { w ->
            val last=Summary.last(events) { it.type==EventType.FEED }!!
            val ago=Dates.duration(minutes(last.start,now))
            // Early beats late: the alert can come before the app's 2-hour window (default 100 min after the last feed).
            val early=last.start.plusSeconds(s.feedAfterMinutes*60L).let { if(it.isBefore(w.windowStart)) it else w.windowStart }
            if(s.feed==At.START) add("feed",At.START,early,w.windowEnd,"Feed soon","$name was last fed $ago ago. Get a bottle ready; next feed usually by ${Dates.clock(w.expectedAt)}.")
            else add("feed",At.END,w.windowStart,w.windowEnd,"Feed window closing","$name was last fed $ago ago.")
        }
        Diapers.predict(events,now)?.let { p ->
            val last=Summary.last(events) { it.type==EventType.DIAPER }
            val ago=last?.let { " Last change ${Dates.duration(minutes(it.start,now))} ago." } ?: ""
            add("diaper",s.diaper,p.windowStart,p.windowEnd,if(s.diaper==At.START) "Diaper check" else "Diaper overdue","A change is usually due about now.$ago")
        }
        val asleepSince=timers[EventType.SLEEP] ?: Summary.activeSleep(events)?.start
        SleepPrediction.predict(events,asleepSince,now)?.let { p ->
            val title=if(p.transition=="wake") (if(s.sleep==At.START) "Wake window" else "Usually awake by now") else (if(s.sleep==At.START) "Sleep window" else "Usually asleep by now")
            val text=if(p.transition=="wake") "$name usually wakes around ${Dates.clock(p.expectedAt)}." else "$name usually goes down around ${Dates.clock(p.expectedAt)}."
            add("sleep-${p.transition}",s.sleep,p.windowStart,p.windowEnd,title,text)
        }
        Cadence.nextBath(events,now)?.let { b ->
            if(s.bath==At.OFF || now.atZone(Dates.zone).hour !in BATH_HOURS) return@let
            val moment=if(s.bath==At.START) b.windowStart else b.windowEnd
            // A bath alert waits for daytime instead of expiring at night.
            if(now.isBefore(moment) || now.isAfter(b.windowEnd.plusSeconds(24*3600))) return@let
            val key="bath:${s.bath.name}:${b.windowStart.epochSecond/60}"
            if(key !in fired) out.add(Alert(key,"bath",if(s.bath==At.START) "Bath day" else "Bath overdue","Last bath: ${Dates.daysAgoText(Summary.last(events) { it.type==EventType.BATH }!!.start,now).lowercase()}."))
        }
        return out
    }

    /** What the nursery camera says: just woke (the analyzer's woke_ago), crying. */
    fun nurseryAlerts(s: Settings,stats: NurseryStats?,now: Instant,lastWoke: Instant?,lastCry: Instant?,name: String="Baby"): List<Alert> {
        if(stats==null) return emptyList()
        val out=ArrayList<Alert>()
        val wokeAgo=stats.wokeAgo
        if(s.woke && stats.asleep==null && wokeAgo!=null && wokeAgo<=5*60) {
            val wokeAt=now.minusSeconds(wokeAgo)
            if(lastWoke==null || minutes(lastWoke,wokeAt)>=WOKE_GAP_MINUTES)
                out.add(Alert("woke:${wokeAt.epochSecond/60}","woke","$name woke","The nursery camera saw $name wake ${if(wokeAgo<90) "just now" else "${wokeAgo/60} minutes ago"}."))
        }
        if(s.crying && stats.crying && (lastCry==null || minutes(lastCry,now)>=CRY_GAP_MINUTES))
            out.add(Alert("crying:${now.epochSecond/60}","crying","$name is crying","The nursery camera hears crying."))
        return out
    }

    // ── Did care follow? ────────────────────────────────────────────────────────

    /** An alert waiting for the logged care that answers it. */
    data class Pending(val key: String,val kind: String,val at: Instant)

    /** Care logged as starting this long before the alert still answers it (backdated entries). */
    const val ANSWER_BEFORE_MINUTES=15L
    const val ANSWER_WITHIN_HOURS=4L

    private fun answers(kind: String,e: CareEvent)=when(kind) {
        "feed" -> e.type==EventType.FEED
        "diaper" -> e.type==EventType.DIAPER
        "bath" -> e.type==EventType.BATH
        "sleep-sleep" -> e.type==EventType.SLEEP
        "sleep-wake" -> e.type==EventType.SLEEP && e.end!=null
        else -> e.type==EventType.FEED || e.type==EventType.DIAPER  // woke, crying: someone tended to him
    }

    /**
     * Pending alerts with the minutes until care followed (negative: it had already begun), or null
     * when nothing came within [ANSWER_WITHIN_HOURS]; alerts still waiting are left out.
     */
    fun resolve(pending: List<Pending>,events: List<CareEvent>,now: Instant): List<Pair<Pending,Long?>> = pending.mapNotNull { p ->
        val from=p.at.minusSeconds(ANSWER_BEFORE_MINUTES*60)
        val match=events.filter { answers(p.kind,it) }.mapNotNull { if(p.kind=="sleep-wake") it.end else it.start }.filter { !it.isBefore(from) }.minOrNull()
        when {
            match!=null -> p to minutes(p.at,match)
            now.isAfter(p.at.plusSeconds(ANSWER_WITHIN_HOURS*3600)) -> p to null
            else -> null
        }
    }

    fun pending(context: Context): List<Pending> = runCatching {
        JSONArray(context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getString("pending","[]")).let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map { Pending(it.getString("key"),it.getString("kind"),Instant.parse(it.getString("at"))) } }
    }.getOrDefault(emptyList())

    fun setPending(context: Context,list: List<Pending>) = context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit()
        .putString("pending",JSONArray(list.takeLast(50).map { JSONObject().put("key",it.key).put("kind",it.kind).put("at",it.at.toString()) }).toString()).apply()

    // ── What fired, and the duty log ───────────────────────────────────────────

    fun fired(context: Context): Set<String> = runCatching {
        JSONArray(context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getString("fired","[]")).let { a -> (0 until a.length()).map(a::getString).toSet() }
    }.getOrDefault(emptySet())

    fun markFired(context: Context,alert: Alert,now: Instant) {
        val p=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
        val keys=(fired(context).toList()+alert.key).takeLast(200)
        p.edit().putString("fired",JSONArray(keys).toString()).apply {
            if(alert.kind=="woke") putLong("lastWoke",now.toEpochMilli())
            if(alert.kind=="crying") putLong("lastCry",now.toEpochMilli())
        }.apply()
    }

    fun lastWoke(context: Context)=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getLong("lastWoke",0).takeIf { it>0 }?.let(Instant::ofEpochMilli)
    fun lastCry(context: Context)=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).getLong("lastCry",0).takeIf { it>0 }?.let(Instant::ofEpochMilli)

    /**
     * `files/duty-log.jsonl`: duty on/off and every alert with what the log and camera showed at
     * that moment (minutes since the last feed, diaper and sleep; the camera's state), so alerts can
     * be compared with when care actually happened and the windows tuned.
     */
    private fun logFile(context: Context)=File(context.applicationContext.filesDir,"duty-log.jsonl")

    @Synchronized fun log(context: Context,entry: JSONObject) {
        val f=logFile(context)
        if(!entry.has("at")) entry.put("at",Instant.now().toString())
        runCatching {
            f.appendText(entry.toString()+"\n")
            if(f.length()>512*1024) f.writeText(f.readLines().takeLast(2000).joinToString("\n",postfix="\n"))
        }
        // Also queued for the home server's review (POST <stats address>/duty), sent on home Wi-Fi.
        runCatching {
            val o=outboxFile(context)
            o.appendText(entry.toString()+"\n")
            if(o.length()>256*1024) o.writeText(o.readLines().takeLast(500).joinToString("\n",postfix="\n"))
        }
    }

    private fun outboxFile(context: Context)=File(context.applicationContext.filesDir,"duty-outbox.jsonl")

    /** Records not yet sent to the review, oldest first. */
    @Synchronized fun outbox(context: Context,max: Int=100): List<String> = runCatching { outboxFile(context).readLines().filter { it.isNotBlank() }.take(max) }.getOrDefault(emptyList())

    /** The first [count] outbox records arrived. */
    @Synchronized fun sent(context: Context,count: Int) {
        runCatching { val o=outboxFile(context); o.writeText(o.readLines().filter { it.isNotBlank() }.drop(count).joinToString("") { it+"\n" }) }
    }

    fun recent(context: Context,n: Int=6): List<JSONObject> =
        runCatching { logFile(context).readLines().takeLast(n).reversed().mapNotNull { runCatching { JSONObject(it) }.getOrNull() } }.getOrDefault(emptyList())

    /** The context recorded with an alert. */
    fun context(events: List<CareEvent>,timers: Map<EventType,Instant>,stats: NurseryStats?,now: Instant): JSONObject = JSONObject().apply {
        fun since(type: EventType)=Summary.last(events) { it.type==type }?.let { minutes(it.start,now) }
        put("sinceFeedMin",since(EventType.FEED)); put("sinceDiaperMin",since(EventType.DIAPER))
        put("lastFeed",Summary.last(events) { it.type==EventType.FEED }?.let { (it.method ?: "")+(it.durationMinutes?.let { m -> " ${Math.round(m)}m" } ?: "") })
        val sleep=timers[EventType.SLEEP] ?: Summary.activeSleep(events)?.start
        put("asleepMin",sleep?.let { minutes(it,now) })
        put("sinceSleepEndMin",Summary.last(events) { it.type==EventType.SLEEP && it.end!=null }?.end?.let { minutes(it,now) })
        put("timers",JSONArray(timers.keys.map { it.key }))
        stats?.let { put("camera",JSONObject().put("state",it.state).put("asleepS",it.asleep).put("wokeAgoS",it.wokeAgo).put("crying",it.crying)
            .put("fussing",it.fussing).put("movesPerMin",it.movesPerMinute).put("lastCryAgoS",it.lastCryAgo)) }
    }
}
