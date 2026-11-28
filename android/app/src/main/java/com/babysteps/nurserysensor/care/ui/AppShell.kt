package com.babysteps.nurserysensor.care.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import com.babysteps.nurserysensor.R
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.babysteps.nurserysensor.care.data.CareRepository
import com.babysteps.nurserysensor.care.data.DevicePrefs
import com.babysteps.nurserysensor.care.domain.Cadence
import com.babysteps.nurserysensor.care.domain.Dates
import com.babysteps.nurserysensor.care.domain.EventText
import com.babysteps.nurserysensor.care.domain.Family
import com.babysteps.nurserysensor.care.domain.Summary
import com.babysteps.nurserysensor.nursery.LoggedSleep
import com.babysteps.nurserysensor.care.domain.Reference
import com.babysteps.nurserysensor.care.model.CareEvent
import com.babysteps.nurserysensor.care.model.EventType
import com.babysteps.nurserysensor.care.model.Profile
import com.babysteps.nurserysensor.care.model.Tracker
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant

enum class Tab(val key: String,val label: String,val icon: ImageVector) {
    HOME("home","Home",Lucide.home), LOG("log","Log",Lucide.list), REPORTS("reports","Reports",Lucide.chart), CARE("care","Care",Lucide.clipboardCheck),
    SHOPPING("shopping","Shopping",Lucide.cart), TODOS("todos","To-do",Lucide.listTodo), SETTINGS("settings","Settings",Lucide.settings),
    /** The nursery monitor — on the Android app only; the web app has no sensor. */
    NURSERY("nursery","Nursery",Lucide.radio),
    ACCOUNT("account","Account",Lucide.settings),
    LEARN("learn","Learn",Lucide.bookOpen),
}

private val PARENT_TABS=listOf(Tab.HOME,Tab.LOG,Tab.REPORTS,Tab.SHOPPING,Tab.TODOS,Tab.SETTINGS,Tab.NURSERY)
private val CHILD_TABS=listOf(Tab.HOME,Tab.LOG,Tab.REPORTS,Tab.CARE,Tab.SETTINGS,Tab.NURSERY)

/** Everything a screen needs about who is on screen, and the things it can ask the shell to do. */
class Ui(
    val tracker: Tracker,
    val profile: Profile,
    val profiles: List<Profile>,
    /** The person on screen's entries, newest first. */
    val events: List<CareEvent>,
    /** Every child's entries — a parent's nights are partly about the babies. */
    val childEvents: List<CareEvent>,
    val timers: Map<EventType,Instant>,
    val onAdd: (EventType) -> Unit,
    val onEdit: (CareEvent) -> Unit,
    val onDelete: (CareEvent) -> Unit,
    val openLog: (EventType?) -> Unit,
    val openDetail: (Metric) -> Unit,
    val navigate: (Tab) -> Unit,
    val selectProfile: (String) -> Unit,
    /** Opens the sleep form on an estimated stretch from the Nights track. */
    val logSleep: (Instant,Instant?) -> Unit,
    val caregiver: Boolean=false,
    val actorId: String?=null,
)

/** How often a foreground app re-reads the shared sheet for other people's edits — the web app's 45 seconds. */
private const val POLL_MS=45_000L

@Composable
fun CareApp(nursery: @Composable () -> Unit) {
    val context=LocalContext.current
    val prefs=remember { DevicePrefs(context) }
    remember { Reference.init(context); CareRepository.load(context); 0 }
    val state by CareRepository.state.collectAsStateWithLifecycle()
    val refused by CareRepository.refused.collectAsStateWithLifecycle()
    val themeChoice by DevicePrefs.theme.collectAsStateWithLifecycle()
    val timerRevision by DevicePrefs.timerRevision.collectAsStateWithLifecycle()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    // Background polls count too, so the header's sync icon spins whenever one is running.
    var polling by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while(true) { polling=true; try { CareRepository.flush(context); CareRepository.refresh(context) } finally { polling=false }; delay(POLL_MS) }
        }
    }

    BabystepsTheme(themeChoice ?: prefs.theme) {
        val p=LocalPalette.current
        var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
        var activeId by rememberSaveable { mutableStateOf(prefs.activeProfileId) }
        var logFilter by remember { mutableStateOf<EventType?>(null) }
        var addType by remember { mutableStateOf<EventType?>(null) }
        var editing by remember { mutableStateOf<CareEvent?>(null) }
        var preset by remember { mutableStateOf<Pair<Instant,Instant?>?>(null) }
        var detail by remember { mutableStateOf<Metric?>(null) }
        var deleting by remember { mutableStateOf<CareEvent?>(null) }
        val scope=rememberCoroutineScope()
        var syncing by remember { mutableStateOf(false) }
        val scrolls=remember { mutableMapOf<String,androidx.compose.foundation.ScrollState>() }
        // Still listening in the background (e.g. the app was closed by the system): reopen the live view.
        var live by rememberSaveable { mutableStateOf(com.babysteps.nurserysensor.nursery.NurseryPlayer.playing) }
        val snackbar=remember { SnackbarHostState() }

        LaunchedEffect(refused) { refused?.let { snackbar.showSnackbar("Not saved: $it"); CareRepository.clearRefused() } }

        val tracker=state.tracker
        val active=remember(tracker) { Family.tracked(tracker.profiles) }
        // The stored person may have been archived on another device: land on whoever is first.
        val profile=active.find { it.id==activeId } ?: active.firstOrNull { it.isChild } ?: active.firstOrNull()

        // The Nursery tab (this phone as a sound sensor) only where it's used: the nursery camera replaced it.
        val sensor=remember(tab) { NurseryCamera(context).sensorTab || com.babysteps.nurserysensor.monitoring.MonitoringPreferences(context).wanted }
        val tabs=(if(state.caregiver) listOf(Tab.HOME,Tab.CARE,Tab.ACCOUNT) else if(profile?.isParent==true) PARENT_TABS else if(profile!=null) CHILD_TABS else listOf(Tab.HOME,Tab.NURSERY))
            .filter { it!=Tab.NURSERY || sensor }
        Scaffold(containerColor=p.page,snackbarHost={ SnackbarHost(snackbar) },
            // Before the first read there is no one to show, but a sensor phone's monitor must stay one tap away.
            bottomBar={ BottomBar(tabs,tab) { tab=it; if(it==Tab.LOG) logFilter=null } }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                if(tab==Tab.NURSERY && sensor) { Box(Modifier.weight(1f)) { nursery() }; return@Column }
                if(profile==null) { ConnectScreen(state); return@Column }
                val allowed=if(state.caregiver) listOf(Tab.HOME,Tab.CARE,Tab.ACCOUNT) else if(profile.isParent) PARENT_TABS else CHILD_TABS
                val view=if(tab in allowed || tab==Tab.LEARN || tab==Tab.ACCOUNT) tab else Tab.HOME
                val events=tracker.eventsFor(profile.id)
                val childIds=tracker.profiles.filter { it.isChild }.map { it.id }.toSet()
                val timers=remember(profile.id,timerRevision) { prefs.timers(profile.id) }
                val ui=Ui(tracker,profile,tracker.profiles,events,if(profile.isParent) tracker.events.filter { it.babyId in childIds } else emptyList(),timers,
                    onAdd={ t ->
                        // Sleep while a shared sleep is running (and no device timer): finish that entry, ending now.
                        val open=if(t==EventType.SLEEP && !timers.containsKey(EventType.SLEEP)) Summary.activeSleep(events) else null
                        if(open!=null) { addType=null; editing=open; preset=open.start to Instant.now() } else { editing=null; preset=null; addType=t }
                    },onEdit={ addType=null; editing=it },onDelete={ deleting=it },
                    openLog={ if(!state.caregiver) { logFilter=it; tab=Tab.LOG } },openDetail={ detail=it },navigate={ tab=it },
                    caregiver=state.caregiver,actorId=state.actorProfileId,selectProfile={ activeId=it; prefs.activeProfileId=it },logSleep={ s,e -> editing=null; preset=s to e; addType=EventType.SLEEP })

                Header(active,profile,syncing || polling,state.offline,ui.selectProfile,{ ui.navigate(Tab.HOME) },onLive=if(!state.caregiver && NurseryCamera(context).configured) ({ live=true }) else null) {
                    if(!syncing) scope.launch { syncing=true; try { CareRepository.flush(context); CareRepository.refresh(context) } finally { syncing=false } }
                }
                if(live) {
                    // The live view is about the baby, even with a parent's profile open: the first child.
                    val child=if(profile.isChild) profile else tracker.profiles.firstOrNull { it.isChild }
                    val childEvents=child?.let { tracker.eventsFor(it.id) }.orEmpty()
                    val timer=child?.let { prefs.timers(it.id)[EventType.SLEEP] }
                    val open=Summary.activeSleep(childEvents)
                    val logged=child?.let { LoggedSleep(timer ?: open?.start,Summary.last(childEvents) { it.type==EventType.SLEEP }?.end) }
                    val lastFeed=Summary.last(childEvents) { it.type==EventType.FEED }
                    val lastDiaper=Summary.last(childEvents) { it.type==EventType.DIAPER }
                    val nextFeed=child?.let { Cadence.nextFeed(childEvents,Dates.now()) }
                    val care=child?.let { CareNow(lastFeed?.start,lastFeed?.let { e -> EventText.detail(e,it) },lastDiaper?.start,lastDiaper?.let { e -> EventText.detail(e,it) },
                        nextFeed?.let { n -> if(n.minutesAway>0) "~${Dates.clockRange(n.windowStart,n.windowEnd)}" else "Due now" }) }
                    NurseryLiveDialog(logged,child?.firstName,care,onSuggestion=if(state.caregiver || child==null) null else ({ suggestion ->
                        // Opens the usual sleep form, filled in from the camera; nothing is saved until someone taps Save.
                        live=false
                        if(profile.id!=child.id) { activeId=child.id; prefs.activeProfileId=child.id }
                        when(suggestion) {
                            is LoggedSleep.LogSleep -> { editing=null; preset=suggestion.start to null; addType=EventType.SLEEP }
                            // An open entry is ended in place; a running timer becomes an entry (saving clears the timer).
                            is LoggedSleep.LogWake -> if(timer==null && open!=null) { addType=null; editing=open; preset=open.start to suggestion.end }
                                else { editing=null; preset=(timer ?: suggestion.end) to suggestion.end; addType=EventType.SLEEP }
                        }
                    })) { live=false }
                }
                SyncBanner(state)
                // Each tab keeps its scroll for each person (`useTabScroll`): one not visited yet opens at its top.
                val scroll=scrolls.getOrPut("${view.key}:${profile.id}") { androidx.compose.foundation.ScrollState(0) }
                Column(Modifier.weight(1f).verticalScroll(scroll).padding(horizontal=16.dp).padding(bottom=24.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                    when(view) {
                        Tab.HOME -> if(profile.isParent) ParentHome(ui) else ChildHome(ui)
                        Tab.LOG -> LogScreen(ui,logFilter)
                        Tab.REPORTS -> if(profile.isParent) ParentReports(ui) else ChildReports(ui)
                        Tab.CARE -> CareScreen(ui)
                        Tab.SHOPPING -> ShoppingScreen(ui)
                        Tab.TODOS -> TodosScreen(ui)
                        Tab.SETTINGS -> SettingsScreen(ui,state)
                        Tab.ACCOUNT -> ConnectionCard(state,ui)
                        Tab.LEARN -> LearnScreen()
                        Tab.NURSERY -> {}
                    }
                }

                val type=editing?.type ?: addType
                if(type!=null) QuickAddSheet(ui,type,editing,preset,onClose={ addType=null; editing=null; preset=null })
            }
        }

        detail?.let { ReportDetailDialog(it) { detail=null } }
        deleting?.let { event ->
            AlertDialog(onDismissRequest={ deleting=null },title={ Text("Delete this ${event.type?.label?.lowercase() ?: "entry"}?",style=display(20)) },
                text={ Text("${Dates.shortDate(event.start)} · ${Dates.clock(event.start)} — it comes off the shared log for everyone.",style=body(14)) },
                confirmButton={ TextButton({ deleting=null; CareRepository.deleteEvent(context,event.id) }) { Text("Delete",color=p.danger,style=body(15,700)) } },
                dismissButton={ TextButton({ deleting=null }) { Text("Keep",style=body(15,700)) } })
        }
    }
}


@Composable
private fun Header(active: List<Profile>,profile: Profile,syncing: Boolean,offline: Boolean,onSelect: (String) -> Unit,onHome: () -> Unit,onLive: (() -> Unit)?,onSync: () -> Unit) {
    val p=LocalPalette.current
    Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically) {
        // The logo without its square: the launcher art has a baked-in white background (drawable-nodpi/header_logo.png).
        Image(painterResource(R.drawable.header_logo),"BabySteps home",Modifier.size(40.dp).clip(Radius).clickable(onClick=onHome))
        Spacer(Modifier.width(8.dp))
        // Only with more than one person, so a single-baby tracker looks untouched.
        if(active.size>1) Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).clip(Radius).background(p.panel).border(1.dp,p.line,Radius).padding(3.dp),
            horizontalArrangement=Arrangement.spacedBy(2.dp)) {
            active.forEach { person ->
                val on=person.id==profile.id
                Box(Modifier.clip(RoundedCornerShape(6.dp)).background(if(on) p.blue500 else Color.Transparent).clickable { onSelect(person.id) }.padding(horizontal=10.dp,vertical=6.dp)) {
                    Text(person.firstName,style=body(13,700),color=if(on) (if(p.dark) p.page else Color.White) else p.ink)
                }
            }
        } else Spacer(Modifier.weight(1f))
        Spacer(Modifier.width(6.dp))
        // The nursery camera's live view, once this phone has its address (Settings → Nursery camera).
        if(onLive!=null) IconAction(Lucide.video,"Nursery live view",tint=p.blue500,onClick=onLive)
        // `.header-sync`: spins through any sync, background polls included; no connection is an offline icon, not a banner.
        val turn=if(syncing) rememberInfiniteTransition(label="sync").animateFloat(0f,360f,infiniteRepeatable(tween(1000,easing=LinearEasing)),label="turn").value else 0f
        IconButton(onSync,Modifier.size(40.dp),enabled=!syncing) {
            if(offline && !syncing) Icon(Lucide.cloudOff,"Offline · changes stay on this device until you reconnect",tint=p.muted,modifier=Modifier.size(20.dp))
            else Icon(Lucide.refresh,"Sync now",tint=if(syncing) p.blue700 else p.muted,modifier=Modifier.size(20.dp).rotate(turn))
        }
    }
}

private val CareRepository.State.offline get()=problem?.startsWith("Offline")==true

/** Only a problem worth reading: offline is the header icon, and waiting changes send on their own. */
@Composable
private fun SyncBanner(state: CareRepository.State) {
    val p=LocalPalette.current
    val text=state.problem?.takeUnless { state.offline }
    text ?: return
    Row(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=8.dp).clip(Radius).background(p.pastDue.copy(alpha=0.25f))
        .padding(horizontal=12.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        Icon(Lucide.circleAlert,null,tint=p.ink,modifier=Modifier.size(16.dp))
        Text(text,style=body(13,600),color=p.ink)
    }
}

@Composable
private fun BottomBar(tabs: List<Tab>,selected: Tab,onSelect: (Tab) -> Unit) {
    val p=LocalPalette.current
    Row(Modifier.fillMaxWidth().background(p.panel).border(1.dp,p.line).navigationBarsPadding().padding(horizontal=4.dp,vertical=6.dp)) {
        tabs.forEach { t ->
            val on=t==selected || (selected in listOf(Tab.LEARN,Tab.ACCOUNT) && t==Tab.SETTINGS)
            val tint=p.nav(t.key)
            Column(Modifier.weight(1f).clip(Radius).background(if(on) tint.copy(alpha=if(p.dark) 0.16f else 0.12f) else Color.Transparent).clickable { onSelect(t) }.padding(vertical=6.dp),
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(2.dp)) {
                Icon(t.icon,t.label,tint=if(on) tint else p.muted,modifier=Modifier.size(22.dp))
                Text(t.label,style=body(11,700),color=if(on) tint else p.muted,maxLines=1)
            }
        }
    }
}

/** No copy of the family yet: say what is needed and go straight to Settings' connection card. */
@Composable
private fun ConnectScreen(state: CareRepository.State) {
    val p=LocalPalette.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
        Text("BabySteps",style=display(28),color=p.blue700)
        Panel {
            Heading(if(state.configured) "Reading the family log" else "Connect your BabySteps account",level=2)
            Muted(if(state.configured) state.problem ?: "One moment — syncing your family log." else
                "Sign in on the BabySteps website, then approve this device using the connection code below.",size=14)
            if(state.configured) LinearProgressIndicator(Modifier.fillMaxWidth(),color=p.blue500)
        }
        ConnectionCard()
    }
}
