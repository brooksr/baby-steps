package com.babysteps.nurserysensor.care.ui

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.view.WindowManager
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView

/**
 * The nursery camera's live view — Android only, like the Nursery tab. The phone
 * plays the camera's own RTSP stream straight off the home network, so video and
 * sound never leave the house; the camera is blocked from the internet, so away
 * from home Wi-Fi there is nothing to reach and the view says so.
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

    val configured get()=url.startsWith("rtsp://")

    fun streamUrl(hd: Boolean)=streamUrl(url,hd)

    companion object {
        /** The address with its channel set: `ch0` full resolution, `ch1` the sub-stream; any other path is left alone. */
        fun streamUrl(url: String,hd: Boolean)=url.replace(Regex("/ch[01]$"),if(hd) "/ch0" else "/ch1")
    }
}

@OptIn(UnstableApi::class)
@Composable
fun NurseryLiveDialog(onClose: () -> Unit) {
    val context=LocalContext.current
    val camera=remember { NurseryCamera(context) }
    var hd by remember { mutableStateOf(camera.hd) }
    var muted by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var buffering by remember { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    // Android 17 keeps apps off the home network until the person allows it.
    val needsPermission=Build.VERSION.SDK_INT>=37
    fun allowed()=!needsPermission || context.checkSelfPermission(LOCAL_NETWORK)==PackageManager.PERMISSION_GRANTED
    var local by remember { mutableStateOf(allowed()) }
    val ask=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { local=it }
    LaunchedEffect(Unit) { if(!local && camera.configured) ask.launch(LOCAL_NETWORK) }

    Dialog(onDismissRequest=onClose,properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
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
                val player=remember(hd,attempt) {
                    ExoPlayer.Builder(context).build().apply {
                        // TCP: one connection that survives Wi-Fi hiccups better than RTP over UDP.
                        setMediaSource(RtspMediaSource.Factory().setForceUseRtpTcp(true).setTimeoutMs(8_000)
                            .createMediaSource(MediaItem.fromUri(camera.streamUrl(hd))))
                        playWhenReady=true
                        prepare()
                    }
                }
                LaunchedEffect(player,muted) { player.volume=if(muted) 0f else 1f }
                DisposableEffect(player) {
                    problem=null; buffering=true
                    val listener=object : Player.Listener {
                        override fun onPlaybackStateChanged(state: Int) { buffering=state==Player.STATE_BUFFERING || state==Player.STATE_IDLE }
                        override fun onPlayerError(error: PlaybackException) {
                            problem="Can't reach the nursery camera. Live view works on home Wi-Fi."
                        }
                    }
                    player.addListener(listener)
                    onDispose { player.removeListener(listener); player.release() }
                }
                AndroidView({ PlayerView(it).apply {
                    useController=false
                    resizeMode=AspectRatioFrameLayout.RESIZE_MODE_FIT
                    keepScreenOn=true
                } },Modifier.fillMaxSize(),update={ it.player=player })
                if(problem!=null) Column(Modifier.align(Alignment.Center).padding(24.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Text(problem!!,style=body(15,600),color=Color.White)
                    OutlinedButton({ attempt++ }) { Text("Try again",color=Color.White) }
                } else if(buffering) CircularProgressIndicator(Modifier.align(Alignment.Center),color=Color.White)
            }
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                Text("Nursery · live",style=body(16,700),color=Color.White,modifier=Modifier.weight(1f))
                if(camera.configured) {
                    TextButton({ hd=!hd; camera.hd=hd }) { Text(if(hd) "HD" else "SD",style=body(14,700),color=Color.White) }
                    IconButton({ muted=!muted }) { Icon(if(muted) Lucide.volumeOff else Lucide.volume,if(muted) "Unmute" else "Mute",tint=Color.White) }
                }
                TextButton(onClose) { Text("Close",style=body(14,700),color=Color.White) }
            }
        }
    }
    // Keep the screen awake while watching, as a monitor would.
    val window=(context as? android.app.Activity)?.window
    DisposableEffect(window) {
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}

private const val LOCAL_NETWORK="android.permission.ACCESS_LOCAL_NETWORK"

/** Settings → Nursery camera: the stream address, entered once per phone. */
@Composable
fun NurseryCameraSettings() {
    val context=LocalContext.current
    val camera=remember { NurseryCamera(context) }
    var url by remember { mutableStateOf(camera.url) }
    val p=LocalPalette.current
    Panel {
        Heading("Nursery camera",level=2)
        Muted("For the live view (camera button at the top). Paste the camera's RTSP address, e.g. rtsp://user:password@192.168.254.167:554/ch0. It stays on this phone and only works on home Wi-Fi.",size=13)
        OutlinedTextField(url,{ url=it },Modifier.fillMaxWidth(),singleLine=true,label={ Text("Stream address") },
            visualTransformation=PasswordVisualTransformation(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Uri))
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Button({ camera.url=url }) { Text("Save") }
            if(camera.configured) TextButton({ camera.url=""; url="" }) { Text("Remove",color=p.danger) }
        }
    }
}
