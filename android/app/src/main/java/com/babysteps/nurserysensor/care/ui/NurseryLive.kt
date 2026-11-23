package com.babysteps.nurserysensor.care.ui

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.shape.RoundedCornerShape
import android.content.res.Configuration
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import android.view.LayoutInflater
import com.babysteps.nurserysensor.R
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.babysteps.nurserysensor.nursery.LevelMeter
import com.babysteps.nurserysensor.nursery.NurseryPlayer
import com.babysteps.nurserysensor.nursery.LoggedSleep
import com.babysteps.nurserysensor.care.domain.Dates
import com.babysteps.nurserysensor.nursery.NurseryStats
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * The nursery camera's live view — Android only, like the Nursery tab. The phone
 * plays the camera's own RTSP stream straight off the home network, so video and
 * sound never leave the house; the camera is blocked from the internet, so away
 * from home Wi-Fi there is nothing to reach and the view says so.
 *
 * The stream lives in [NurseryPlayer], so the sound keeps playing with the screen
 * off or the app in the background, and reopening shows the picture at once. Over
 * the picture: sound bars, how far behind live it is, and the home server's
 * analyzer KPIs (time in bed, asleep, to settle, the last 12 h) when its address is set.
 *
 * The stream address (with its login) lives in this phone's private preferences
 * (app backup is disabled), set in Settings → Nursery camera. Nothing about the
 * camera goes through the BabySteps server.
 */
class NurseryCamera(context: Context) {
    private val prefs=context.applicationContext.getSharedPreferences("nursery-camera",Context.MODE_PRIVATE)

    /** `rtsp://user:pass@host:554/ch0`; the sub-stream is the same address ending `ch1`. */
    var url: String
        get()=prefs.getString("url","")!!
        set(value) { prefs.edit().putString("url",value.trim()).apply() }

    /** Full resolution (`ch0`) instead of the lighter sub-stream (`ch1`). */
    var hd: Boolean
        get()=prefs.getBoolean("hd",false)
        set(value) { prefs.edit().putBoolean("hd",value).apply() }

    /** The home server's analyzer (HomeLab `cameras/analyzer`, GET /live), e.g. `http://192.168.254.25:8793`: the live view's sleep stats. */
    var statsUrl: String
        get()=prefs.getString("stats-url","")!!
        set(value) { prefs.edit().putString("stats-url",value.trim()).apply() }

    /** Zoomed and turned onto the baby (where the home server's analyzer last found him) instead of the whole room. */
    var zoom: Boolean
        get()=prefs.getBoolean("zoom",false)
        set(value) { prefs.edit().putBoolean("zoom",value).apply() }

    /** Turn down the steady white-noise machine in the live sound ([com.babysteps.nurserysensor.nursery.Denoiser]). */
    var noiseFilter: Boolean
        get()=prefs.getBoolean("noise-filter",true)
        set(value) { prefs.edit().putBoolean("noise-filter",value).apply() }

    /** Quarter turns added to the analyzer's head-up guess (the Turn button), kept when he's laid the other way. */
    var turnOffset: Int
        get()=prefs.getInt("turn-offset",0)
        set(value) { prefs.edit().putInt("turn-offset",value).apply() }

    /** Show the Nursery tab (this phone as the nursery sound sensor). Off by default since the camera replaced it; a phone already monitoring keeps it. */
    var sensorTab: Boolean
        get()=prefs.getBoolean("sensor-tab",false)
        set(value) { prefs.edit().putBoolean("sensor-tab",value).apply() }

    val configured get()=url.startsWith("rtsp://")

    fun streamUrl(hd: Boolean)=streamUrl(url,hd)

    companion object {
        /** The address with its channel set: `ch0` full resolution, `ch1` the sub-stream; any other path is left alone. */
        fun streamUrl(url: String,hd: Boolean)=url.replace(Regex("/ch[01]$"),if(hd) "/ch0" else "/ch1")
    }
}

@OptIn(UnstableApi::class)
@Composable
fun NurseryLiveDialog(logged: LoggedSleep?=null,name: String?=null,onSuggestion: ((LoggedSleep.Suggestion) -> Unit)?=null,onClose: () -> Unit) {
    val context=LocalContext.current
    val camera=remember { NurseryCamera(context) }
    val hd=remember { camera.hd }
    var muted by remember { mutableStateOf(NurseryPlayer.muted) }
    LaunchedEffect(Unit) { NurseryPlayer.noiseFilter.enabled=camera.noiseFilter }
    val failed by NurseryPlayer.failed.collectAsState()
    var buffering by remember { mutableStateOf(true) }
    var details by remember { mutableStateOf(true) }
    var zoom by remember { mutableStateOf(camera.zoom) }
    val feed=rememberStatsFeed(camera.statsUrl)
    var turnOffset by remember { mutableIntStateOf(camera.turnOffset) }
    val view=feed.stats?.view?.let { it.copy(turn=(it.turn+turnOffset)%360) }
    // Android 17 keeps apps off the home network until the person allows it.
    val needsPermission=Build.VERSION.SDK_INT>=37
    fun allowed()=!needsPermission || context.checkSelfPermission(LOCAL_NETWORK)==PackageManager.PERMISSION_GRANTED
    var local by remember { mutableStateOf(allowed()) }
    val ask=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { local=it }
    LaunchedEffect(Unit) { if(!local && camera.configured) ask.launch(LOCAL_NETWORK) }
    // Closing stops the sound; leaving the app (or the screen going off) doesn't.
    val close={ NurseryPlayer.stop(context); onClose() }
    // The notification's Stop closes the view too.
    val stops by NurseryPlayer.stops.collectAsState()
    val opened=remember { NurseryPlayer.stops.value }
    LaunchedEffect(stops) { if(stops!=opened) onClose() }

    Dialog(onDismissRequest=close,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if(!camera.configured) {
                Column(Modifier.align(Alignment.Center).padding(24.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
                    Text("Nursery camera not set up",style=display(20),color=Color.White)
                    Text("Add its stream address in Settings → Nursery camera.",style=body(14),color=Color.White.copy(alpha=0.8f))
                }
            } else if(!local) {
                Column(Modifier.align(Alignment.Center).padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text("Allow local network access",style=display(20),color=Color.White)
                    Text("BabySteps needs it to reach the nursery camera on your home Wi-Fi.",style=body(14),color=Color.White.copy(alpha=0.8f))
                    OutlinedButton({ ask.launch(LOCAL_NETWORK) }) { Text("Allow",color=Color.White) }
                }
            } else {
                // The running player is reused, so coming back shows the picture straight away.
                val player=remember(hd) { NurseryPlayer.play(context,camera.streamUrl(hd)) }
                DisposableEffect(player) {
                    buffering=player.playbackState!=Player.STATE_READY
                    val listener=object : Player.Listener {
                        override fun onPlaybackStateChanged(state: Int) { buffering=state==Player.STATE_BUFFERING || state==Player.STATE_IDLE }
                    }
                    player.addListener(listener)
                    onDispose { player.removeListener(listener) }
                }
                // Zoom: scale, turn and move the picture so he fills the screen head-up (a TextureView, so it can be transformed).
                var area by remember { mutableStateOf(IntSize.Zero) }
                val target=if(zoom && view!=null && area!=IntSize.Zero) NurseryStats.zoom(area.width.toFloat(),area.height.toFloat(),
                    player.videoSize.let { if(it.width>0 && it.height>0) it.width.toFloat()/it.height else 16f/9 },view) else NurseryStats.Zoom.NONE
                val scale by animateFloatAsState(target.scale,tween(600),label="zoom")
                val moveX by animateFloatAsState(target.x,tween(600),label="zoomX")
                val moveY by animateFloatAsState(target.y,tween(600),label="zoomY")
                // Turn the short way round (270° -> 0° is a quarter turn, not three).
                val lastTurn=remember { floatArrayOf(0f) }
                val aim=lastTurn[0]+(((target.rotation-lastTurn[0])%360f+540f)%360f-180f)
                lastTurn[0]=aim
                val turn by animateFloatAsState(aim,tween(600),label="turn")
                AndroidView({ (LayoutInflater.from(it).inflate(R.layout.nursery_player,null) as PlayerView).apply {
                    useController=false
                    resizeMode=AspectRatioFrameLayout.RESIZE_MODE_FIT
                    keepScreenOn=true
                } },Modifier.fillMaxSize().clipToBounds().onSizeChanged { area=it }
                    .graphicsLayer { scaleX=scale; scaleY=scale; translationX=moveX; translationY=moveY; rotationZ=turn }
                    .clickable(interactionSource=null,indication=null) { details=!details },
                    update={ it.player=player },onRelease={ it.player=null })
                if(failed) Column(Modifier.align(Alignment.Center).padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text("Can't reach the nursery camera. Live view works on home Wi-Fi.",style=body(15,600),color=Color.White)
                    Text("Trying again…",style=body(13),color=Color.White.copy(alpha=0.7f))
                    OutlinedButton({ NurseryPlayer.retry() }) { Text("Try now",color=Color.White) }
                } else if(buffering) CircularProgressIndicator(Modifier.align(Alignment.Center),color=Color.White)
                // Landscape: a card in the corner, so the stats don't cover most of a short, wide picture.
                val wide=LocalConfiguration.current.orientation==Configuration.ORIENTATION_LANDSCAPE
                if(details) LiveDetails(camera.statsUrl,feed,logged,name,onSuggestion,if(wide) Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(12.dp).width(400.dp)
                    .clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha=0.6f)) else Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(alpha=0.75f)))).navigationBarsPadding(),compact=wide)
            }
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha=0.6f),Color.Transparent)))
                    .statusBarsPadding().padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                // No title: the picture says what this is. Quality and the noise filter are in Settings → Nursery camera.
                Box(Modifier.weight(1f)) { if(camera.configured && local) LiveDelay() }
                if(camera.configured) {
                    if(view!=null || zoom) TextButton({ zoom=!zoom; camera.zoom=zoom }) { Text(if(zoom) "Room" else "Zoom",style=body(14,700),color=Color.White) }
                    // The head-up turn is a guess; a tap turns it a quarter and is remembered.
                    if(zoom && view!=null) IconButton({ turnOffset=(turnOffset+90)%360; camera.turnOffset=turnOffset }) { Icon(Lucide.rotateCw,"Turn the picture",tint=Color.White) }
                    IconButton({ muted=!muted; NurseryPlayer.muted=muted }) { Icon(if(muted) Lucide.volumeOff else Lucide.volume,if(muted) "Unmute" else "Mute",tint=Color.White) }
                }
                IconButton(close) { Icon(Lucide.x,"Close",tint=Color.White) }
            }
        }
    }
    // Keep the screen awake while watching, as a monitor would; the power button still turns it off and the sound carries on.
    val window=(context as? android.app.Activity)?.window
    // Waking the phone goes straight back to the picture, over the lock screen, like a monitor;
    // only while the live view is open (closing it hands the phone back to the lock screen).
    val activity=context as? android.app.Activity
    DisposableEffect(window) {
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if(Build.VERSION.SDK_INT>=27) activity?.setShowWhenLocked(true)
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if(Build.VERSION.SDK_INT>=27) activity?.setShowWhenLocked(false)
        }
    }
}

/** How far behind live the picture is: what's buffered on the phone plus the camera's own encoding (~0.5 s). */
@Composable
private fun LiveDelay() {
    var ms by remember { mutableStateOf<Long?>(null) }
    var playing by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { while(true) { val b=NurseryPlayer.bufferedMs(); playing=b!=null; ms=b?.let(::sensibleBufferMs); delay(1_000) } }
    // Media3 sometimes reports an unknown buffer as a huge number (seen: "9223372036661 s behind"); then say nothing.
    val text=ms?.let { "≈ ${String.format(Locale.US,"%.1f",(it+CAMERA_DELAY_MS)/1000.0)} s behind live" } ?: if(playing) return else "connecting…"
    Text(text,style=body(12,600),color=Color.White.copy(alpha=0.75f))
}

/** How far ahead the player has buffered, or null when Media3 reports nonsense (unknown is a huge or negative number). */
internal fun sensibleBufferMs(ms: Long): Long?=ms.takeIf { it in 0..60_000 }

/** Sound bars and the analyzer's KPIs over the bottom of the picture; tap the picture to hide them. */
/** The analyzer's latest report, polled every 5 s while the live view is on screen (not while only the sound plays). */
private class StatsFeed {
    var stats by mutableStateOf<NurseryStats?>(null)
    var fetchedAt by mutableLongStateOf(0L)
    var unreachable by mutableStateOf(false)
}

@Composable
private fun rememberStatsFeed(statsUrl: String): StatsFeed {
    val feed=remember { StatsFeed() }
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    if(statsUrl.isNotBlank()) LaunchedEffect(statsUrl) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while(true) {
                val got=NurseryStats.fetch(statsUrl)
                if(got!=null) { feed.stats=got; feed.fetchedAt=System.currentTimeMillis() }
                feed.unreachable=got==null
                delay(5_000)
            }
        }
    }
    return feed
}

@Composable
private fun LiveDetails(statsUrl: String,feed: StatsFeed,logged: LoggedSleep?,name: String?,onSuggestion: ((LoggedSleep.Suggestion) -> Unit)?,modifier: Modifier,compact: Boolean=false) {
    val stats=feed.stats
    val fetchedAt=feed.fetchedAt
    val unreachable=feed.unreachable
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while(true) { now=System.currentTimeMillis(); delay(1_000) } }
    val since=if(fetchedAt==0L) 0L else (now-fetchedAt)/1000
    Column(modifier.padding(horizontal=16.dp).padding(top=if(compact) 12.dp else 28.dp,bottom=12.dp),verticalArrangement=Arrangement.spacedBy(if(compact) 6.dp else 10.dp)) {
        SoundBars(Modifier.fillMaxWidth().height(if(compact) 24.dp else 36.dp))
        val s=stats
        if(statsUrl.isBlank()) Text("Add the home server's address in Settings → Nursery camera to see sleep stats here.",style=body(12),color=Color.White.copy(alpha=0.7f))
        else if(s==null) Text(if(unreachable) "Sleep stats unavailable (home Wi-Fi only)." else "Loading sleep stats…",style=body(12),color=Color.White.copy(alpha=0.7f))
        else {
            // Durations keep counting between the 5-second reports.
            fun live(v: Long?)=v?.plus(since)
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Text(s.headline,style=display(20),color=if(s.crying) Color(0xFFFF8A80) else if(s.fussing) Color(0xFFFFD180) else Color.White)
                Text(when {
                    s.asleep!=null -> "for ${NurseryStats.duration(live(s.asleep))}"
                    s.lastCryAgo!=null && !s.crying -> "last cry ${NurseryStats.duration(live(s.lastCryAgo))} ago"
                    else -> ""
                },style=body(13,600),color=Color.White.copy(alpha=0.8f))
            }
            if(logged!=null) LoggedLine(logged,s,name,java.time.Instant.ofEpochMilli(now),onSuggestion)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Kpi("In bed",NurseryStats.duration(live(s.inBed)))
                Kpi("Asleep",NurseryStats.duration(live(s.asleep)))
                Kpi(if(s.asleep!=null) "Took to settle" else "Settling for",NurseryStats.duration(if(s.asleep!=null) s.settle else live(s.settle)))
                Kpi("Moves/min","${s.movesPerMinute}")
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                Kpi("Slept · ${s.windowHours} h",NurseryStats.duration(s.totalAsleep+(if(s.asleep!=null) since else 0)))
                Kpi("Longest",NurseryStats.duration(s.longestSleep))
                Kpi("Wakes","${s.wakes}")
                Kpi("Cries","${s.cries}")
            }
            s.position?.let { pos -> Text(pos.summary(now),style=body(12,600),
                color=if(pos.faceCovered=="yes" || pos.position=="stomach") Color(0xFFFFD180) else Color.White.copy(alpha=0.8f)) }
            if(!compact || s.video!="ok") Text(if(s.video!="ok") "Camera picture ${if(s.video=="dark") "too dark to judge" else "not reaching the analyzer"} · report ${since}s old"
                 else "Report ${(s.reportAge ?: 0)+since}s behind the camera · updates every 5 s",
                style=body(11),color=Color.White.copy(alpha=0.6f))
        }
    }
}

/** What the log says (asleep since / awake since), and, when the camera has disagreed for a while, a button that opens the sleep form filled in. */
@Composable
private fun LoggedLine(logged: LoggedSleep,stats: NurseryStats,name: String?,now: java.time.Instant,onSuggestion: ((LoggedSleep.Suggestion) -> Unit)?) {
    val since=logged.asleepSince
    val text=when {
        since!=null -> "Logged asleep · ${Dates.clock(since)} · ${Dates.duration(Dates.minutesBetween(since,now))}"
        logged.wokeAt!=null -> "Logged awake · since ${Dates.clock(logged.wokeAt)}"
        else -> "No sleep logged yet"
    }
    val suggestion=onSuggestion?.let { logged.suggest(stats,now) }
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        Text(text,Modifier.weight(1f,fill=false),style=body(13,600),color=Color.White.copy(alpha=0.85f))
        if(suggestion!=null && onSuggestion!=null) OutlinedButton({ onSuggestion(suggestion) },contentPadding=PaddingValues(horizontal=12.dp,vertical=4.dp)) {
            Text(when(suggestion) {
                is LoggedSleep.LogSleep -> "Log ${name ?: "him"} asleep · ${Dates.clock(suggestion.start)}"
                is LoggedSleep.LogWake -> "Log ${name ?: "him"} awake · ${Dates.clock(suggestion.end)}"
            },style=body(13,700),color=Color.White)
        }
    }
}

@Composable
private fun Kpi(label: String,value: String) {
    Column(Modifier.widthIn(min=64.dp)) {
        Text(value,style=body(17,700),color=Color.White)
        Text(label,style=body(11),color=Color.White.copy(alpha=0.65f))
    }
}

/** The last two seconds of sound, newest on the right: green, amber when loud, red when very loud. */
@Composable
private fun SoundBars(modifier: Modifier) {
    var levels by remember { mutableStateOf(FloatArray(LevelMeter.SIZE)) }
    LaunchedEffect(Unit) { while(true) { levels=NurseryPlayer.meter.recent(); delay(50) } }
    Canvas(modifier.semantics { contentDescription="Nursery sound level" }) {
        val gap=3.dp.toPx()
        val w=(size.width-gap*(levels.size-1))/levels.size
        levels.forEachIndexed { i,v ->
            val h=maxOf(2.dp.toPx(),v*size.height)
            val color=when { v>0.8f -> Color(0xFFFF6E6E); v>0.55f -> Color(0xFFFFC857); else -> Color(0xFF7BE0A1) }
            drawRoundRect(color,topLeft=Offset(i*(w+gap),size.height-h),size=Size(w,h),cornerRadius=CornerRadius(w/3))
        }
    }
}

private const val CAMERA_DELAY_MS=500L

private const val LOCAL_NETWORK="android.permission.ACCESS_LOCAL_NETWORK"

/** Settings → Nursery camera: the stream address, entered once per phone. */
@Composable
fun NurseryCameraSettings() {
    val context=LocalContext.current
    val camera=remember { NurseryCamera(context) }
    var url by remember { mutableStateOf(camera.url) }
    var stats by remember { mutableStateOf(camera.statsUrl) }
    var sensorTab by remember { mutableStateOf(camera.sensorTab) }
    var hd by remember { mutableStateOf(camera.hd) }
    var filter by remember { mutableStateOf(camera.noiseFilter) }
    val p=LocalPalette.current
    Panel {
        Heading("Nursery camera",level=2)
        Muted("For the live view (camera button at the top). Paste the camera's RTSP address, e.g. rtsp://user:password@192.168.254.167:554/ch0. It stays on this phone and only works on home Wi-Fi.",size=13)
        OutlinedTextField(url,{ url=it },Modifier.fillMaxWidth(),singleLine=true,label={ Text("Stream address") },
            visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Uri))
        OutlinedTextField(stats,{ stats=it },Modifier.fillMaxWidth(),singleLine=true,label={ Text("Sleep stats address (optional)") },
            supportingText={ Text("The home server's nursery analyzer, e.g. http://192.168.254.25:8793") },
            keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Uri))
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Button({ camera.url=url; camera.statsUrl=stats }) { Text("Save") }
            if(camera.configured) TextButton({ camera.url=""; url="" }) { Text("Remove",color=p.danger) }
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Full resolution (HD)",style=body(14,600))
                Muted("Sharper picture, more Wi-Fi and battery. Off uses the lighter sub-stream.",size=12)
            }
            Switch(hd,{ hd=it; camera.hd=it })
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Filter background noise",style=body(14,600))
                Muted("Turns down the white-noise machine in the live sound so cries stand out.",size=12)
            }
            Switch(filter,{ filter=it; camera.noiseFilter=it; NurseryPlayer.noiseFilter.enabled=it })
        }
        Row(verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Use this phone as a sound sensor",style=body(14,600))
                Muted("Shows the Nursery tab, for a phone left in the nursery to listen. Not needed with the camera.",size=12)
            }
            Switch(sensorTab,{ sensorTab=it; camera.sensorTab=it })
        }
    }
}
