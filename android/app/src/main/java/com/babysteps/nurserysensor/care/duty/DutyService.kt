package com.babysteps.nurserysensor.care.duty

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import com.babysteps.nurserysensor.MainActivity
import com.babysteps.nurserysensor.R
import com.babysteps.nurserysensor.care.data.CareRepository
import com.babysteps.nurserysensor.care.data.DevicePrefs
import com.babysteps.nurserysensor.care.domain.Cadence
import com.babysteps.nurserysensor.care.domain.Dates
import com.babysteps.nurserysensor.care.ui.NurseryCamera
import com.babysteps.nurserysensor.nursery.NurseryStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant

/**
 * Settings → On duty. Runs whenever there's anything to watch (on duty, duty hours, or all-day
 * silent alerts). On duty (the checkbox, or inside the duty hours) it ticks every [TICK_MS] with a
 * renewed partial wake lock and may speak (with earbuds in, only to them); off duty it ticks every
 * [IDLE_MS] without one, and an exact alarm wakes it for the next duty start. It refreshes the family
 * log, fires [Duty]'s alerts, records whether care followed each one, and sends its records to the
 * home server's review (POST <stats address>/duty). Exempt the app from battery optimization, or
 * Android may cut its network with the screen off.
 */
class DutyService : Service() {
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main)
    private var job: Job?=null
    private var tts: TextToSpeech?=null
    private var ttsReady=false
    private var wakeLock: PowerManager.WakeLock?=null
    private var wasActive: Boolean?=null

    override fun onBind(intent: Intent?)=null

    override fun onCreate() {
        super.onCreate()
        val manager=getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(STATUS,"On duty",NotificationManager.IMPORTANCE_LOW).apply { description="Shown while alerts are being watched" })
        manager.createNotificationChannel(NotificationChannel(ALERTS,"On duty alerts",NotificationManager.IMPORTANCE_HIGH).apply { description="Care windows and nursery camera alerts, with sound" })
        manager.createNotificationChannel(NotificationChannel(QUIET,"On duty alerts (silent)",NotificationManager.IMPORTANCE_DEFAULT).apply {
            description="The same alerts without sound (and the notification for spoken ones)"; setSound(null,null); enableVibration(false) })
        tts=TextToSpeech(this) { status -> ttsReady=status==TextToSpeech.SUCCESS }
    }

    override fun onStartCommand(intent: Intent?,flags: Int,startId: Int): Int {
        val s=Duty.load(this)
        val status=status(s,Instant.now(),null)
        if(Build.VERSION.SDK_INT>=34) startForeground(STATUS_ID,status,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(STATUS_ID,status)
        if(intent?.action==ACTION_OFF) {
            Duty.save(this,s.copy(onDuty=false))
            if(!Duty.load(this).running) { stop(); return START_NOT_STICKY }
        }
        if(!Duty.load(this).running) { stop(); return START_NOT_STICKY }
        if(wakeLock==null) wakeLock=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"babysteps:duty").apply { setReferenceCounted(false) }
        if(job?.isActive!=true) job=scope.launch { watch() } else { job?.cancel(); job=scope.launch { watch() } }  // a start (alarm, settings) ticks now
        return START_STICKY
    }

    private suspend fun watch() {
        var refreshed=0L
        while(scope.isActive) {
            val s=Duty.load(this)
            if(!s.running) { stop(); return }
            val active=Duty.active(s,Instant.now())
            if(active) wakeLock?.acquire(WAKE_MS) else wakeLock?.takeIf { it.isHeld }?.release()  // renewed every tick: a stuck loop can't hold the phone awake
            try {
                if(System.currentTimeMillis()-refreshed>=(if(active) REFRESH_MS else IDLE_MS)) { CareRepository.refresh(this); refreshed=System.currentTimeMillis() }
                tick(s,active)
            } catch(e: CancellationException) { throw e } catch(e: Exception) { android.util.Log.w("Duty","tick failed",e) }
            schedule(this,s)
            delay(if(active) TICK_MS else IDLE_MS)
        }
    }

    private suspend fun tick(s: Duty.Settings,active: Boolean) {
        val now=Instant.now()
        if(wasActive!=null && wasActive!=active && !s.onDuty) Duty.log(this,JSONObject().put("event",if(active) "on" else "off").put("via","hours"))
        wasActive=active
        val tracker=CareRepository.state.value.tracker
        val child=tracker.profiles.firstOrNull { it.isChild && !it.archived }
        val events=child?.let { tracker.eventsFor(it.id) }.orEmpty()
        val timers=child?.let { DevicePrefs(this).timers(it.id) }.orEmpty()
        val name=child?.firstName ?: "Baby"
        val statsUrl=NurseryCamera(this).statsUrl
        val stats=if(s.watchesCamera && statsUrl.isNotBlank()) NurseryStats.fetch(statsUrl) else null
        // Off duty without all-day alerts: only the bookkeeping below.
        if(active || s.allDay) {
            val fired=Duty.fired(this)
            val alerts=(if(child!=null) Duty.careAlerts(s,events,timers,now,fired,name) else emptyList())+Duty.nurseryAlerts(s,stats,now,Duty.lastWoke(this),Duty.lastCry(this),name)
            val earbuds=earbudsIn()
            alerts.forEach { a ->
                val speak=Duty.shouldSpeak(s,now,earbuds)
                Duty.markFired(this,a,now)
                Duty.log(this,Duty.context(events,timers,stats,now).put("event","alert").put("key",a.key).put("kind",a.kind).put("title",a.title)
                    .put("spoken",speak).put("via",if(active) "duty" else "off duty"))
                Duty.setPending(this,Duty.pending(this)+Duty.Pending(a.key,a.kind,now))
                notifyAlert(a,s,speak,earbuds)
            }
        }
        // Did care follow? (The log arrives through the refresh, so this lags by up to a minute.)
        val pending=Duty.pending(this)
        if(pending.isNotEmpty() && child!=null) {
            val resolved=Duty.resolve(pending,events,now)
            resolved.forEach { (p,minutes) ->
                Duty.log(this,JSONObject().put("event",if(minutes!=null) "done" else "missed").put("key",p.key).put("kind",p.kind).apply { minutes?.let { put("responseMin",it) } })
            }
            if(resolved.isNotEmpty()) Duty.setPending(this,pending-resolved.map { it.first }.toSet())
        }
        if(statsUrl.isNotBlank()) upload(statsUrl)
        getSystemService(NotificationManager::class.java).notify(STATUS_ID,status(s,now,Cadence.nextFeed(events,now)?.let { "next feed ~${Dates.clock(it.expectedAt)}" }
            ?.plus(if(s.watchesCamera && stats==null && statsUrl.isNotBlank()) " · camera unreachable" else "")))
    }

    /** Earbuds, headphones or a hearing aid connected: speech goes to them (and not the room). */
    private fun earbudsIn(): Boolean = getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in EARBUDS }

    private fun notifyAlert(a: Duty.Alert,s: Duty.Settings,speak: Boolean,earbuds: Boolean) {
        val open=PendingIntent.getActivity(this,71,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        getSystemService(NotificationManager::class.java).notify(a.kind.hashCode() and 0xffff or 0x10000,Notification.Builder(this,if(speak || s.silent) QUIET else ALERTS)
            .setSmallIcon(R.drawable.ic_notification).setContentTitle(a.title).setContentText(a.text).setStyle(Notification.BigTextStyle().bigText(a.text))
            .setCategory(Notification.CATEGORY_REMINDER).setContentIntent(open).setAutoCancel(true).build())
        if(speak && ttsReady) {
            // Media audio plays only in earbuds; alarm audio (when speaking always) also plays out loud.
            tts?.setAudioAttributes(AudioAttributes.Builder().setUsage(if(earbuds) AudioAttributes.USAGE_ASSISTANT else AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            tts?.speak("${a.title}. ${a.text}",TextToSpeech.QUEUE_ADD,null,a.key)
        }
    }

    /** Sends queued records to the analyzer's review (home Wi-Fi only; kept until they arrive). */
    private suspend fun upload(statsUrl: String) = withContext(Dispatchers.IO) {
        val batch=Duty.outbox(this@DutyService)
        if(batch.isEmpty()) return@withContext
        runCatching {
            val c=URL(statsUrl.trimEnd('/')+"/duty").openConnection() as HttpURLConnection
            c.connectTimeout=3_000; c.readTimeout=5_000; c.requestMethod="POST"; c.doOutput=true
            c.setRequestProperty("Content-Type","application/json")
            try {
                c.outputStream.use { it.write(("["+batch.joinToString(",")+"]").toByteArray()) }
                if(c.responseCode==200) Duty.sent(this@DutyService,batch.size)
            } finally { c.disconnect() }
        }
    }

    private fun status(s: Duty.Settings,now: Instant,detail: String?): Notification {
        val active=Duty.active(s,now)
        val title=when {
            s.onDuty -> "On duty"
            active -> "On duty until ${Duty.clock(s.endMinute)}"
            s.hours -> "Off duty · on at ${Duty.clock(s.startMinute)}"
            else -> "Off duty"
        }
        val mode=if(active) when(s.speak) { Duty.Speak.NEVER -> "notifications"; Duty.Speak.EARBUDS -> "spoken in earbuds"; Duty.Speak.ALWAYS -> "spoken" } else "silent alerts"
        val open=PendingIntent.getActivity(this,70,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b=Notification.Builder(this,STATUS).setSmallIcon(R.drawable.ic_notification).setContentTitle(title)
            .setContentText(listOfNotNull(mode,detail).joinToString(" · ")).setOngoing(true).setContentIntent(open)
        if(s.onDuty) b.addAction(Notification.Action.Builder(null,"Off duty",PendingIntent.getService(this,72,Intent(this,DutyService::class.java).setAction(ACTION_OFF),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
        return b.build()
    }

    private fun stop() {
        job?.cancel(); job=null
        wakeLock?.takeIf { it.isHeld }?.release(); wakeLock=null
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    override fun onDestroy() {
        wakeLock?.takeIf { it.isHeld }?.release()
        tts?.shutdown(); scope.cancel(); super.onDestroy()
    }

    companion object {
        const val TICK_MS=15_000L
        const val REFRESH_MS=60_000L
        const val IDLE_MS=60_000L
        private const val WAKE_MS=4*TICK_MS
        private const val STATUS="duty_status"
        private const val ALERTS="duty_alerts"
        private const val QUIET="duty_quiet"
        private const val STATUS_ID=70
        const val ACTION_OFF="com.babysteps.nurserysensor.DUTY_OFF"
        private val EARBUDS=setOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,AudioDeviceInfo.TYPE_BLE_HEADSET,AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,AudioDeviceInfo.TYPE_WIRED_HEADSET,AudioDeviceInfo.TYPE_USB_HEADSET)

        /** Starts or stops the service to match the settings (from the foreground, boot, or the duty-start alarm). */
        fun sync(context: Context) {
            val s=Duty.load(context)
            val intent=Intent(context,DutyService::class.java)
            if(s.running) runCatching { context.startForegroundService(intent) }.onFailure { android.util.Log.w("Duty","couldn't start",it) }
            else context.stopService(intent)
            schedule(context,s)
        }

        /** An exact alarm at the next duty start, so the service is ticking (and awake) from the first minute. */
        fun schedule(context: Context,s: Duty.Settings) {
            val alarms=context.getSystemService(AlarmManager::class.java)
            val pending=PendingIntent.getBroadcast(context,73,Intent(context,DutyAlarm::class.java),PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val at=Duty.nextStart(s,Instant.now())
            if(at==null) { alarms.cancel(pending); return }
            if(Build.VERSION.SDK_INT<31 || alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at.toEpochMilli(),pending)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at.toEpochMilli(),pending)
        }
    }
}

/** The duty-start alarm: (re)starts the service, which ticks at once. */
class DutyAlarm : BroadcastReceiver() {
    override fun onReceive(context: Context,intent: Intent) { runCatching { DutyService.sync(context) } }
}
