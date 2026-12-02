package com.babysteps.nurserysensor.care.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.babysteps.nurserysensor.care.domain.Dates
import com.babysteps.nurserysensor.care.duty.Duty
import com.babysteps.nurserysensor.care.duty.DutyService
import java.time.Instant

/** Settings → On duty: this phone's alerts for the parent whose shift it is. */
@Composable
fun OnDutySettings() {
    val context=LocalContext.current
    var s by remember { mutableStateOf(Duty.load(context)) }
    var recent by remember { mutableStateOf(Duty.recent(context)) }
    var start by remember { mutableStateOf(Duty.clock(s.startMinute)) }
    var end by remember { mutableStateOf(Duty.clock(s.endMinute)) }
    var feedAfter by remember { mutableStateOf(s.feedAfterMinutes.toString()) }
    fun save(next: Duty.Settings) { s=next; Duty.save(context,next); DutyService.sync(context); recent=Duty.recent(context) }
    var asked by remember { mutableStateOf<Duty.Settings?>(null) }
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { asked?.let(::save) }
    /** Anything that starts the service asks for notifications first. */
    fun saveAsking(next: Duty.Settings) {
        if(next.running && Build.VERSION.SDK_INT>=33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
            asked=next; permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else save(next)
    }
    val optimized=remember(s.running) { !context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName) }
    val cameraSet=remember { NurseryCamera(context).statsUrl.isNotBlank() }
    val activeNow=Duty.active(s,Instant.now())

    Panel {
        Heading("On duty",level=2)
        Muted("Alerts for the baby's care windows and the nursery camera, even with the app closed. On duty they can be read aloud; off duty they arrive as silent notifications.",size=13)
        Row(verticalAlignment=Alignment.CenterVertically) {
            Checkbox(s.onDuty,{ saveAsking(s.copy(onDuty=it)) })
            Column {
                Text("On duty now",style=body(15,700))
                if(!s.onDuty && activeNow) Muted("On duty by the hours until ${Duty.clock(s.endMinute)}",size=12)
            }
        }
        SwitchRow("Duty hours every day",s.hours) { saveAsking(s.copy(hours=it)) }
        if(s.hours) Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(start,{ start=it; Duty.parseClock(it)?.let { m -> save(s.copy(startMinute=m)) } },Modifier.weight(1f),singleLine=true,
                label={ Text("From") },isError=Duty.parseClock(start)==null,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
            OutlinedTextField(end,{ end=it; Duty.parseClock(it)?.let { m -> save(s.copy(endMinute=m)) } },Modifier.weight(1f),singleLine=true,
                label={ Text("To") },isError=Duty.parseClock(end)==null,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
        }
        Text("Read aloud on duty",style=body(14,700))
        Segmented(Duty.Speak.entries.map { it to it.label },s.speak,Modifier.fillMaxWidth()) { save(s.copy(speak=it)) }
        Muted(when(s.speak) { Duty.Speak.NEVER -> "Notifications only."; Duty.Speak.EARBUDS -> "Only when earbuds or headphones are connected, and only to them."
            Duty.Speak.ALWAYS -> "At alarm volume; with earbuds in, only to them." },size=12)
        SwitchRow("Silent alerts off duty",s.allDay) { saveAsking(s.copy(allDay=it)) }
        SwitchRow("Notifications without sound",s.silent) { save(s.copy(silent=it)) }

        Text("Reminders",style=body(14,700))
        Muted("When in each window to alert you: as it opens, or as it closes with nothing logged.",size=12)
        listOf(
            Triple("Feeds",s.feed) { a: Duty.At -> s.copy(feed=a) },
            Triple("Diapers",s.diaper) { a: Duty.At -> s.copy(diaper=a) },
            Triple("Sleep",s.sleep) { a: Duty.At -> s.copy(sleep=a) },
            Triple("Bath",s.bath) { a: Duty.At -> s.copy(bath=a) },
        ).forEach { (label,value,with) ->
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                Text(label,Modifier.width(72.dp),style=body(14,600))
                Segmented(Duty.At.entries.map { it to it.label },value,Modifier.weight(1f)) { save(with(it)) }
            }
        }
        if(s.feed==Duty.At.START) OutlinedTextField(feedAfter,{ feedAfter=it; it.toIntOrNull()?.takeIf { m -> m in 30..240 }?.let { m -> save(s.copy(feedAfterMinutes=m)) } },
            Modifier.fillMaxWidth(),singleLine=true,label={ Text("Feed alert, minutes after the last feed") },
            supportingText={ Text("Earliest of this and the app's 2-hour window. 100: 9 in 10 feeds come later.") },
            isError=feedAfter.toIntOrNull()?.let { it !in 30..240 } ?: true,keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Number))
        Text("Nursery camera",style=body(14,700))
        SwitchRow("Baby woke",s.woke) { save(s.copy(woke=it)) }
        SwitchRow("Crying",s.crying) { save(s.copy(crying=it)) }
        if(s.watchesCamera && !cameraSet) FieldNote("Add the sleep stats address under Nursery camera for these.",flagged=true)
        if(s.running && optimized) {
            FieldNote("Android may hold back alerts while the screen is off. Allow this app to run unrestricted.",flagged=true)
            TextButton({ runCatching { context.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,Uri.parse("package:"+context.packageName))) } }) { Text("Allow") }
        }
        if(recent.isNotEmpty()) Column(verticalArrangement=Arrangement.spacedBy(2.dp)) {
            Text("Recent",style=body(14,700))
            recent.forEach { e ->
                val at=runCatching { Dates.clock(Instant.parse(e.getString("at"))) }.getOrDefault("")
                val what=when(e.optString("event")) {
                    "on" -> "On duty"; "off" -> "Off duty"
                    "done" -> "${e.optString("kind")}: care followed in ${e.optInt("responseMin")}m"
                    "missed" -> "${e.optString("kind")}: nothing logged after"
                    else -> e.optString("title")+if(e.optBoolean("spoken")) " (spoken)" else ""
                }
                Muted("$at · $what",size=12)
            }
        }
    }
}
