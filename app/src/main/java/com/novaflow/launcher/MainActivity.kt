package com.novaflow.launcher

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import android.app.WallpaperManager
import android.app.ActivityOptions
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Bundle
import android.os.BatteryManager
import android.media.AudioManager
import android.provider.Settings
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class AppEntry(val label: String, val component: ComponentName, val icon: androidx.compose.ui.graphics.ImageBitmap)
class MainActivity : ComponentActivity() {
    private val iconCache = android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(128)
    override fun onTrimMemory(level: Int) { super.onTrimMemory(level); if(level >= 10) iconCache.evictAll() }
    private var awaitingAppReturn = false
    private var appsDirty = true
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val displayState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                awaitingAppReturn = false
                suspendHomeWork()
            } else if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                updateHomeWork()
            }
        }
    }
    private val packageChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_PACKAGE_REMOVED &&
                intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return
            refreshApps()
        }
    }
    private val returnRevision = mutableIntStateOf(0)
    private val foreground = mutableStateOf(false)
    private val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
    private var scan: java.util.concurrent.Future<*>? = null
    private var generation = 0
    private val lowRam by lazy { getSystemService(android.app.ActivityManager::class.java).isLowRamDevice || getSystemService(android.app.ActivityManager::class.java).memoryClass <= 128 }
    private val permissionRevision = mutableIntStateOf(0)
    private val widgetHost by lazy { android.appwidget.AppWidgetHost(this, 3301) }
    private val widgetId = mutableIntStateOf(-1)
    private val extraWidgets = mutableStateOf<List<Int>>(emptyList())
    private val apps = mutableStateOf<List<AppEntry>>(emptyList())
    private val homeReset = mutableIntStateOf(0)
    private val prefsRevision = mutableIntStateOf(0)
    private val prefs by lazy { getSharedPreferences("nova", MODE_PRIVATE) }
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        ContextCompat.registerReceiver(this, displayState, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        ContextCompat.registerReceiver(this, packageChanges, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        pendingWidget = savedInstanceState?.getInt("pendingWidget", -1) ?: -1
        widgetId.intValue = prefs.getInt("widgetId", -1)
        extraWidgets.value = prefs.getStringSet("extraWidgets", emptySet()).orEmpty().mapNotNull { it.toIntOrNull() }.filter { it >= 0 }
        setContent { val light = androidx.compose.foundation.isSystemInDarkTheme().not() && prefs.getBoolean("autoTheme",false); MaterialTheme(colorScheme = if(light) lightColorScheme(onBackground=Color.White,onSurface=Color.White) else darkColorScheme()) { key(prefsRevision.intValue) { Launcher() } } }
    }
    override fun onSaveInstanceState(outState: Bundle) { outState.putInt("pendingWidget",pendingWidget); super.onSaveInstanceState(outState) }
    override fun onResume() {
        super.onResume()
        updateHomeWork()
        if (awaitingAppReturn && foreground.value) returnRevision.intValue++
        awaitingAppReturn = false
    }

    override fun onPause() {
        suspendHomeWork()
        super.onPause()
    }

    private fun updateHomeWork() {
        foreground.value = power.isInteractive
        permissionRevision.intValue++
        if (foreground.value && appsDirty) refreshApps()
    }

    private fun suspendHomeWork() {
        foreground.value = false
        if (scan != null) {
            generation++
            scan?.cancel(true)
            scan = null
            appsDirty = true
        }
    }

    override fun onDestroy() {
        unregisterReceiver(displayState)
        unregisterReceiver(packageChanges)
        scan?.cancel(true)
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onStart() { super.onStart(); runCatching { widgetHost.startListening() } }
    override fun onStop() { runCatching { widgetHost.stopListening() }; super.onStop() }
    private fun openSetting(intent: Intent) { runCatching { startActivity(intent) }.onFailure { Toast.makeText(this,"Setting unavailable",Toast.LENGTH_SHORT).show() } }
    private fun pickWidget() {
        if (pendingWidget >= 0) return
        val id = runCatching { widgetHost.allocateAppWidgetId() }.getOrElse { Toast.makeText(this,"Widget unavailable",Toast.LENGTH_SHORT).show(); return }
        pendingWidget = id
        runCatching { startActivityForResult(Intent(android.appwidget.AppWidgetManager.ACTION_APPWIDGET_PICK).putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID,id), 41) }.onFailure { runCatching { widgetHost.deleteAppWidgetId(id) }; pendingWidget=-1; Toast.makeText(this,"Widget picker unavailable",Toast.LENGTH_SHORT).show() }
    }
    private var pendingWidget = -1
    private fun saveWidget(id: Int) { if(widgetId.intValue == -1) { widgetId.intValue=id; prefs.edit().putInt("widgetId",id).apply() } else { extraWidgets.value=(extraWidgets.value+id).distinct(); prefs.edit().putStringSet("extraWidgets",extraWidgets.value.map { it.toString() }.toSet()).apply() }; pendingWidget=-1 }
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(requestCode in 61..64) {
            if(resultCode != RESULT_OK) return
            val uri=data?.data ?: return
            runCatching {
                when(requestCode) {
                    61 -> contentResolver.openOutputStream(uri)!!.use { it.write(exportPrefs().toByteArray()) }
                    62 -> { val raw=contentResolver.openInputStream(uri)!!.use { it.readBytesLimited() }; importPrefs(raw); prefsRevision.intValue++; refreshApps() }
                    63,64 -> { val flag=if(requestCode==63) WallpaperManager.FLAG_SYSTEM else WallpaperManager.FLAG_LOCK; executor.submit { val ok=runCatching { contentResolver.openInputStream(uri)!!.use { WallpaperManager.getInstance(this).setStream(it,null,true,flag) } }.isSuccess; runOnUiThread { Toast.makeText(this,if(ok) "Wallpaper applied" else "Wallpaper unavailable",Toast.LENGTH_SHORT).show() } } }
                else -> Unit
                }
            }.onFailure { Toast.makeText(this,"Operation failed",Toast.LENGTH_SHORT).show() }
            return
        }
        if(requestCode !in 41..42) return
        val id=data?.getIntExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID,pendingWidget) ?: pendingWidget
        if(id < 0 || id != pendingWidget) { if(pendingWidget >= 0) runCatching { widgetHost.deleteAppWidgetId(pendingWidget) }; pendingWidget=-1; return }
        if(resultCode != RESULT_OK) { runCatching { widgetHost.deleteAppWidgetId(id) }; pendingWidget=-1; return }
        val info=runCatching { android.appwidget.AppWidgetManager.getInstance(this).getAppWidgetInfo(id) }.getOrNull()
        if(requestCode==41 && info?.configure != null) {
            runCatching { widgetHost.startAppWidgetConfigureActivityForResult(this,id,0,42,null) }.onFailure { runCatching { widgetHost.deleteAppWidgetId(id) }; pendingWidget=-1 }
        } else if(info != null) saveWidget(id) else { runCatching { widgetHost.deleteAppWidgetId(id) }; pendingWidget=-1 }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); homeReset.intValue++ }
    private fun iconPacks() = listOf("com.novalauncher.THEME", "org.adw.launcher.THEMES", "com.anddoes.launcher.THEME").flatMap { action -> packageManager.queryIntentActivities(Intent(action),0) }.distinctBy { it.activityInfo.packageName }
    private fun packedIcon(component: ComponentName): android.graphics.drawable.Drawable? = runCatching {
        val pack = prefs.getString("pack", "") ?: ""
        if(pack.isEmpty()) return null
        val res = packageManager.getResourcesForApplication(pack)
        val xml = res.getIdentifier("appfilter", "xml", pack)
        if(xml == 0) return null
        val parser = res.getXml(xml)
        try {
            while(parser.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if(parser.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name == "item" && parser.getAttributeValue(null,"component") == "ComponentInfo{${component.flattenToString()}}") {
                    val name = parser.getAttributeValue(null,"drawable") ?: break
                    val id = res.getIdentifier(name,"drawable",pack)
                    if(id != 0) return res.getDrawable(id,null)
                }
                parser.next()
            }
            null
        } finally { parser.close() }
    }.getOrNull()
    private fun refreshApps() {
        appsDirty = true
        if (!foreground.value) return
        val ticket = ++generation
        scan?.cancel(true)
        scan = executor.submit {
            val size = if(lowRam) 48 else 72
            val result = packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .filter { it.activityInfo.packageName != packageName }
                .mapNotNull { r ->
                    if(Thread.currentThread().isInterrupted) return@submit
                    runCatching { val component = ComponentName(r.activityInfo.packageName,r.activityInfo.name); AppEntry(r.loadLabel(packageManager).toString(), component,(prefs.getString("pack", "") + component.flattenToString() + r.activityInfo.applicationInfo.sourceDir + packageManager.getPackageInfo(component.packageName,0).lastUpdateTime).let { cacheKey -> iconCache.get(cacheKey) ?: (packedIcon(component) ?: r.loadIcon(packageManager)).toBitmap(size,size).asImageBitmap().also { iconCache.put(cacheKey,it) } }) }.getOrNull()
                }.distinctBy { it.component }.sortedBy { it.label.lowercase(Locale.ROOT) }
            runOnUiThread {
                if (!isDestroyed && ticket == generation) {
                    scan = null
                    appsDirty = false
                    apps.value = result
                }
            }
        }
    }
    private fun openApp(app: AppEntry, animate: Boolean) {
        runCatching {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(app.component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            awaitingAppReturn = animate && power.isInteractive
            if(animate) startActivity(intent, ActivityOptions.makeCustomAnimation(this, R.anim.nova_app_enter, R.anim.nova_home_exit).toBundle())
            else startActivity(intent)
        }.onFailure { awaitingAppReturn=false; Toast.makeText(this,"Unable to open app",Toast.LENGTH_SHORT).show() }
    }
    private fun chooseHome() {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val roles = getSystemService(RoleManager::class.java)
            if (roles.isRoleAvailable(RoleManager.ROLE_HOME) && !roles.isRoleHeld(RoleManager.ROLE_HOME)) { if(runCatching { startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_HOME), 10) }.isSuccess) return }
        }
        openSetting(Intent(android.provider.Settings.ACTION_HOME_SETTINGS))
    }
    private val palettes = listOf(listOf(Color(0xFF10152B),Color(0xFF394D80),Color(0xFF171D36)),listOf(Color(0xFF25132E),Color(0xFF87506E),Color(0xFF231B39)),listOf(Color(0xFF102D2C),Color(0xFF397A78),Color(0xFF142B3A)))
    @OptIn(ExperimentalFoundationApi::class)
    @Composable private fun Launcher() {
        var performance by remember { mutableStateOf(when(val saved = prefs.getString("performance","Auto")) { "Lite" -> "Performance"; "Full" -> "Quality"; "Auto", "Performance", "Balanced", "Quality", "Custom" -> saved!!; else -> "Auto" }) }
        var compact by remember { mutableStateOf(prefs.getBoolean("compact",lowRam)) }
        var favoritesOnly by remember { mutableStateOf(false) }
        var customMotion by remember { mutableStateOf(prefs.getBoolean("customMotion",false)) }
        var customBlur by remember { mutableStateOf(prefs.getBoolean("customBlur",true)) }
        var respectSaver by remember { mutableStateOf(prefs.getBoolean("respectSaver",true)) }
        val saver = remember(permissionRevision.intValue) { getSystemService(android.os.PowerManager::class.java).isPowerSaveMode }
        val thermal = remember(permissionRevision.intValue) { if(android.os.Build.VERSION.SDK_INT >= 29) getSystemService(android.os.PowerManager::class.java).currentThermalStatus >= android.os.PowerManager.THERMAL_STATUS_SEVERE else false }
        val reduceMotion = prefs.getBoolean("reduceMotion",false)
        val effective = if(thermal || prefs.getBoolean("safeGraphics",false) || (respectSaver && saver)) "Performance" else if(performance == "Auto") { if(lowRam) "Performance" else "Balanced" } else performance
        val lite = effective == "Performance"
        var appTransitions by remember { mutableStateOf(prefs.getBoolean("appTransitions",true)) }
        val systemMotion = remember(permissionRevision.intValue) { Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE,1f) > 0f && Settings.Global.getFloat(contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE,1f) > 0f }
        val animateApps = appTransitions && !lite && systemMotion && !reduceMotion
        val returnProgress = remember { Animatable(1f) }
        val returned = returnRevision.intValue
        var handledReturn by remember { mutableIntStateOf(returned) }
        LaunchedEffect(returned, animateApps, foreground.value) {
            if(returned != handledReturn) {
                handledReturn = returned
                if(!animateApps || !foreground.value) { returnProgress.snapTo(1f); return@LaunchedEffect }
                returnProgress.snapTo(0f)
                returnProgress.animateTo(1f, tween(if(effective=="Quality") 300 else 180, easing=FastOutSlowInEasing))
            } else returnProgress.snapTo(1f)
        }
        val motion = systemMotion && !reduceMotion && (effective == "Quality" || (effective == "Custom" && customMotion))
        val useBlur = !lite && (effective == "Quality" || (effective == "Custom" && customBlur))
        val active = foreground.value
        var page by remember { mutableStateOf(if(prefs.getBoolean("setupDone",false)) "home" else "setup") }
        var query by remember { mutableStateOf("") }
        var favorites by remember { mutableStateOf(prefs.getStringSet("favorites", emptySet())!!.toSet()) }
        var palette by remember { mutableIntStateOf(prefs.getInt("palette",0).coerceIn(0,2)) }
        var clockSize by remember { mutableFloatStateOf(prefs.getFloat("clock",76f)) }
        var serif by remember { mutableStateOf(prefs.getBoolean("serif",false)) }
        var blur by remember { mutableFloatStateOf(prefs.getFloat("blur",24f)) }
        var opacity by remember { mutableFloatStateOf(prefs.getFloat("opacity",.16f)) }
        var iconStyle by remember { mutableStateOf(prefs.getString("iconStyle","Original") ?: "Original") }
        var pack by remember { mutableStateOf(prefs.getString("pack", "") ?: "") }
        var widgets by remember { mutableStateOf(prefs.getStringSet("widgets",setOf("Clock","Battery"))!!.toSet()) }
        val shortcuts = linkedMapOf("Wi-Fi" to Settings.Panel.ACTION_WIFI,"Internet" to Settings.Panel.ACTION_INTERNET_CONNECTIVITY,"Bluetooth" to Settings.ACTION_BLUETOOTH_SETTINGS,"Display" to Settings.ACTION_DISPLAY_SETTINGS,"Sound" to Settings.ACTION_SOUND_SETTINGS,"Battery" to Settings.ACTION_BATTERY_SAVER_SETTINGS)
        var tiles by remember { mutableStateOf(prefs.getStringSet("tiles",shortcuts.keys)!!.toSet()) }
        var order by remember { mutableStateOf(prefs.getString("tileOrder",shortcuts.keys.joinToString(","))!!.split(",").filter { it in shortcuts }.distinct().let { it + shortcuts.keys.filterNot { k -> k in it } }) }
        val audio = remember { getSystemService(AudioManager::class.java) }
        var volume by remember { mutableFloatStateOf(audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()) }
        val revision = permissionRevision.intValue
        val messageEnabled = remember(revision) { androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName) }
        val canWrite = remember(revision) { Settings.System.canWrite(this) }
        val isHome = remember(revision) { android.os.Build.VERSION.SDK_INT >= 29 && getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_HOME) }
        var brightness by remember(revision) { mutableFloatStateOf(Settings.System.getInt(contentResolver,Settings.System.SCREEN_BRIGHTNESS,128).coerceIn(0,255)/255f) }
        var now by remember { mutableStateOf(Date()) }
        LaunchedEffect(active) {
            while (active) {
                now = Date()
                delay(60_000L - now.time % 60_000L)
            }
        }
        LaunchedEffect(homeReset.intValue) { if(homeReset.intValue>0) { page="home"; query="" } }
        BackHandler(page != "home" || query.isNotEmpty()) { page="home"; query="" }
        val time = remember(now) { android.text.format.DateFormat.getTimeFormat(this).format(now) }
        val date = remember(now) { SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(now) }
        val wallpaperColor = remember(revision) { if(android.os.Build.VERSION.SDK_INT >= 27 && prefs.getBoolean("adaptiveColors",false)) runCatching { WallpaperManager.getInstance(this).getWallpaperColors(WallpaperManager.FLAG_SYSTEM)?.primaryColor?.toArgb() }.getOrNull() else null }
        val colors = wallpaperColor?.let { listOf(Color(0xFF10152B),Color(it),Color(0xFF171D36)) } ?: palettes[palette]
        val corner = prefs.getFloat("corner",24f).coerceIn(8f,40f)
        val entries = apps.value
        var hidden by remember { mutableStateOf(prefs.getStringSet("hidden",emptySet())!!.toSet()) }
        var folder by remember { mutableStateOf("") }
        var folders by remember { mutableStateOf(prefs.getStringSet("folders",emptySet())!!.toSet()) }
        var labels by remember { mutableStateOf(prefs.getStringSet("labels",emptySet())!!.toSet()) }
        var individualIcons by remember { mutableStateOf(prefs.getStringSet("individualIcons",emptySet())!!.toSet()) }
        var badges by remember { mutableStateOf(prefs.getBoolean("badges",true)) }
        var doubleAction by remember { mutableStateOf(prefs.getString("doubleAction","control")!!) }
        var swipeAction by remember { mutableStateOf(prefs.getString("swipeAction","messages")!!) }
        var volumePanel by remember { mutableStateOf(false) }
        var selected by remember { mutableStateOf<AppEntry?>(null) }
        fun label(a:AppEntry)=labels.firstOrNull { it.substringBefore('|')==a.component.flattenToString() }?.substringAfter('|') ?: a.label
        val shown = remember(entries,query,favorites,favoritesOnly,hidden,folder,folders,labels) { val filtered = entries.filter { it.component.flattenToString() !in hidden && (folder.isEmpty() || "$folder|${it.component.flattenToString()}" in folders) && label(it).contains(query,true) && (!favoritesOnly || it.component.flattenToString() in favorites) }; if(query.isBlank()) filtered.sortedByDescending { it.component.flattenToString() in favorites } else filtered }
        val state = rememberLazyListState()
        val scope = rememberCoroutineScope()
        fun toggle(app: AppEntry) { val key=app.component.flattenToString(); favorites=if(key in favorites) favorites-key else favorites+key; prefs.edit().putStringSet("favorites",favorites).apply() }
        if(volumePanel) AlertDialog(onDismissRequest={volumePanel=false}, title={Text("Media volume")}, text={Column(glassPanel(opacity,corner).padding(12.dp)) { Slider(volume,{volume=it; runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC,it.toInt(),0) }},valueRange=0f..audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1).toFloat()) }}, confirmButton={TextButton(onClick={volumePanel=false}) { Text("Done") }})
        selected?.let { a ->
            val id=a.component.flattenToString()
            var name by remember(id) { mutableStateOf(label(a)) }
            var category by remember(id) { mutableStateOf("") }
            AlertDialog(onDismissRequest={selected=null},title={Text(a.label)},text={Column(Modifier.verticalScroll(rememberScrollState())) {
                listOf("Original","Circle","Rounded").forEach { shape -> TextButton(onClick={individualIcons=individualIcons.filterNot { it.substringBefore('|')==id }.toSet()+"$id|$shape";prefs.edit().putStringSet("individualIcons",individualIcons).apply()}) { Text("Icon shape: $shape") } }
                TextButton(onClick={toggle(a);selected=null}) { Text("Toggle favorite") }
                TextButton(onClick={hidden=hidden+id;prefs.edit().putStringSet("hidden",hidden).apply();selected=null}) { Text("Hide from list") }
                OutlinedTextField(name,{name=it.take(60).replace("|","")},label={Text("Custom label")})
                TextButton(onClick={labels=labels.filterNot { it.substringBefore('|')==id }.toSet()+"$id|${name.ifBlank { a.label }}";prefs.edit().putStringSet("labels",labels).apply();selected=null}) { Text("Save label") }
                OutlinedTextField(category,{category=it.take(40).replace("|","")},label={Text("Folder name")})
                TextButton(onClick={if(category.isNotBlank()) { folders=folders+"${category.trim()}|$id";prefs.edit().putStringSet("folders",folders).apply();selected=null }}) { Text("Add to folder") }
                folders.filter { it.substringAfter('|')==id }.forEach { entry -> TextButton(onClick={folders=folders-entry;prefs.edit().putStringSet("folders",folders).apply()}) { Text("Remove from ${entry.substringBefore('|')}") } }
            }},confirmButton={TextButton(onClick={selected=null}) { Text("Done") }})
        }
        Box(Modifier.fillMaxSize()) {
        val phase = remember { mutableFloatStateOf(0f) }
        LaunchedEffect(active, motion, page) {
            while (active && motion && page == "home") {
                phase.floatValue = (android.os.SystemClock.elapsedRealtime() % 60_000L) / 60_000f
                delay(1_000L)
            }
        }
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(colors)).then(if (!useBlur || !active) Modifier else Modifier.blur(blur.dp))) {
            if(!lite) {
            androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                drawCircle(colors[1],size.width*.55f,Offset(size.width*(.25f+.5f*kotlin.math.sin(phase.floatValue * 6.283185f)),size.height*.28f))
                drawCircle(colors[2],size.width*.7f,Offset(size.width*.8f,size.height*.8f))
            }
        }
        }
        val glass = Modifier.clip(RoundedCornerShape(corner.dp)).background(Color.White.copy(alpha=opacity)).border(1.dp,Color.White.copy(alpha=.22f),RoundedCornerShape(corner.dp))
        Column(Modifier.fillMaxSize().graphicsLayer { val p = if (active && page == "home") returnProgress.value else 1f; scaleX = .94f + .06f*p; scaleY = scaleX; alpha = .80f + .20f*p }.padding(20.dp)) {
            if(page == "setup") {
                Image(painterResource(R.drawable.nova_logo), contentDescription = null, modifier = Modifier.size(64.dp))
                Text("Welcome to NovaFlow",fontSize=30.sp)
                Text("Choose NovaFlow as your home app. Optional permissions can be enabled later.")
                Button(onClick={chooseHome()}) { Text("Choose default launcher") }
                Button(onClick={prefs.edit().putBoolean("setupDone",true).apply();page="home"}) { Text("Continue") }
            } else if(page == "pro") {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    TextButton(onClick={page="settings"}) { Text("Back") }
                    Text("Glass & accessibility",fontSize=28.sp)
                    listOf("reduceMotion" to "Reduce motion", "safeGraphics" to "Safe graphics mode", "adaptiveColors" to "Wallpaper colors", "hidePreviews" to "Hide message previews", "haptics" to "Haptic feedback", "autoTheme" to "Follow system theme").forEach { (k,label) ->
                        var checked by remember(k) { mutableStateOf(prefs.getBoolean(k,false)) }
                        Row(verticalAlignment=Alignment.CenterVertically) { Text(label,Modifier.weight(1f)); Switch(checked,{checked=it;prefs.edit().putBoolean(k,it).apply()}) }
                    }
                    var radius by remember { mutableFloatStateOf(corner) }
                    Text("Glass corner radius")
                    Slider(radius,{radius=it;prefs.edit().putFloat("corner",it).apply()},valueRange=8f..40f)
                    Button(onClick={prefsRevision.intValue++}) { Text("Apply appearance settings") }
                }
            } else if(page == "home") {
                val accent = Color(0xFFC9C3FF)
                val swipeThreshold = with(LocalDensity.current) { 60.dp.toPx() }
                val indexByLetter = remember(shown, labels) {
                    buildMap<String, Int> {
                        shown.forEachIndexed { index, app ->
                            val letter = label(app).trimStart().firstOrNull()?.uppercase().orEmpty()
                            putIfAbsent(if (letter.firstOrNull()?.isLetter() == true) letter else "#", index + 1)
                        }
                    }.toSortedMap()
                }
                val blocked = prefs.getStringSet("blockedNotifications", emptySet()).orEmpty()
                val iconOverrides = remember(individualIcons) {
                    individualIcons.associate { it.substringBefore('|') to it.substringAfter('|') }
                }
                Row(Modifier.fillMaxSize()) {
                    LazyColumn(state = state, modifier = Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp)) {
                        item(key = "home-header") {
                            Column(Modifier.padding(end = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth()
                                        .pointerInput(doubleAction) {
                                            detectTapGestures(onDoubleTap = { if (doubleAction != "none") page = doubleAction })
                                        }
                                        .pointerInput(swipeAction, swipeThreshold) {
                                            var drag = 0f
                                            detectVerticalDragGestures(
                                                onDragStart = { drag = 0f },
                                                onVerticalDrag = { change, amount -> change.consume(); drag += amount },
                                                onDragEnd = { if (drag > swipeThreshold && swipeAction != "none") page = swipeAction }
                                            )
                                        }
                                ) {
                                    Image(painterResource(R.drawable.nova_logo), null, Modifier.size(34.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("NovaFlow", color = accent, fontWeight = FontWeight.SemiBold)
                                }
                                if ("Clock" in widgets) Text(time, fontSize = 48.sp, fontWeight = FontWeight.Light)
                                if ("Clock" in widgets || "Date" in widgets) Text(date, color = accent)
                                if ("Battery" in widgets) {
                                    val battery = remember(now) {
                                        getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                                    }
                                    Text(if (battery in 0..100) "Battery  $battery%" else "Battery unavailable", fontSize = 13.sp)
                                }
                                Row(Modifier.horizontalScroll(rememberScrollState())) {
                                    TextButton(onClick = { volumePanel = true }) { Text("Volume") }
                                    TextButton(onClick = { page = "control" }) { Text("Control") }
                                    TextButton(onClick = { page = "settings" }) { Text("Settings") }
                                }
                if(widgetId.intValue >= 0 || extraWidgets.value.isNotEmpty()) {
                    (listOf(widgetId.intValue)+extraWidgets.value).filter { it>=0 }.distinct().let { ids -> Row(Modifier.horizontalScroll(rememberScrollState())) { ids.forEach { id ->
                    val info=runCatching { android.appwidget.AppWidgetManager.getInstance(this@MainActivity).getAppWidgetInfo(id) }.getOrNull()
                    if(info != null) key(id) { val height=prefs.getInt("widgetHeight$id",110).coerceIn(80,240); androidx.compose.ui.viewinterop.AndroidView(factory={ ctx -> runCatching<android.view.View> { widgetHost.createView(ctx,id,info) }.getOrElse { android.widget.TextView(ctx).apply { text="Widget unavailable" } } },modifier=glass.width(240.dp).height(height.dp),update={ view -> runCatching { (view as? android.appwidget.AppWidgetHostView)?.updateAppWidgetSize(null,240,height,240,height) } }) }
                    } } }
                }
                if (messageEnabled) TextButton(onClick={page="messages"},modifier=glass.fillMaxWidth()) { Text("●  Nova Island · ${MessageListener.messages.value.count { it.pkg !in prefs.getStringSet("blockedNotifications",emptySet()).orEmpty() }} alerts") }
                Spacer(Modifier.height(16.dp))
                OutlinedTextField(query,{query=it},placeholder={Text("Search apps and settings")},singleLine=true,modifier=Modifier.fillMaxWidth(),shape=RoundedCornerShape(24.dp))
                Row(verticalAlignment=Alignment.CenterVertically) { TextButton(onClick={favoritesOnly=!favoritesOnly}) { Text(if(favoritesOnly) "Show all apps" else "Favorites only") }; if(query.isNotEmpty()) TextButton(onClick={query=""}) { Text("Clear search") } }
                if(query.isNotBlank()) {
                    val destinations=mapOf("Settings" to "settings","Wallpaper" to "wallpaper","Performance" to "performance","Control Center" to "control","Messages" to "messages")
                    Row(Modifier.horizontalScroll(rememberScrollState())) { destinations.filterKeys { it.contains(query,true) }.forEach { (name,target)-> TextButton(onClick={page=target}) { Text(name) } }; TextButton(onClick={openSetting(Intent(Intent.ACTION_VIEW,android.net.Uri.parse("content://contacts/people")))}) { Text("Contacts") } }
                }
                Row(glass.horizontalScroll(rememberScrollState())) { TextButton(onClick={folder=""}) { Text(if(folder.isEmpty()) "✓ All" else "All") }; folders.map { it.substringBefore('|') }.distinct().sorted().forEach { name -> TextButton(onClick={folder=name}) { Text(if(folder==name) "✓ $name" else name) } } }
                            }
                        }
                        items(shown, key = { it.component.flattenToString() }) { app ->
                            val id = app.component.flattenToString()
                            val shape = when (iconOverrides[id] ?: iconStyle) {
                                "Circle" -> RoundedCornerShape(50)
                                "Rounded" -> RoundedCornerShape(12.dp)
                                else -> RoundedCornerShape(0.dp)
                            }
                            Row(
                                Modifier.fillMaxWidth()
                                    .heightIn(min = if (compact) 48.dp else 56.dp)
                                    .combinedClickable(
                                        onClick = { openApp(app, animateApps) },
                                        onLongClick = {
                                            if (prefs.getBoolean("haptics", false)) window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                                            selected = app
                                        }
                                    ).padding(horizontal = 4.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Image(app.icon, null, Modifier.size(if (compact) 28.dp else 34.dp).clip(shape))
                                Spacer(Modifier.width(14.dp))
                                Text(label(app), Modifier.weight(1f), fontSize = if (compact) 16.sp else 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (badges && messageEnabled && app.component.packageName !in blocked) {
                                    val count = MessageListener.counts.value[app.component.packageName] ?: 0
                                    if (count > 0) Text(" $count ", color = accent)
                                }
                                if (id in favorites) Text("★", color = accent)
                            }
                        }
                    }
                    if (indexByLetter.isNotEmpty()) {
                        LazyColumn(Modifier.width(40.dp).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                            items(indexByLetter.entries.toList(), key = { it.key }) { (letter, index) ->
                                Box(
                                    Modifier.fillMaxWidth().height(32.dp).clickable {
                                        scope.launch {
                                            if (lite || reduceMotion || !systemMotion) state.scrollToItem(index)
                                            else state.animateScrollToItem(index)
                                        }
                                    },
                                    contentAlignment = Alignment.Center
                                ) { Text(letter, color = accent, fontSize = 12.sp) }
                            }
                        }
                    }
                }
            } else if(page == "filters") {
                TextButton(onClick={page="settings"}) { Text("Back") }; Text("Notification filters",fontSize=28.sp); var blocked by remember { mutableStateOf(prefs.getStringSet("blockedNotifications",emptySet()).orEmpty().toSet()) }; LazyColumn(Modifier.weight(1f)) { items(entries.distinctBy { it.component.packageName }) { app -> val pkg=app.component.packageName; Row(verticalAlignment=Alignment.CenterVertically) { Text(app.label,Modifier.weight(1f)); Switch(pkg !in blocked,{ enabled -> blocked=if(enabled) blocked-pkg else blocked+pkg; prefs.edit().putStringSet("blockedNotifications",blocked).apply() }) } } }
            } else if(page == "messages") {
                TextButton(onClick={page="home"}) { Text("Back") }
                Text("Messages",fontSize=30.sp,fontWeight=FontWeight.Light,modifier=glass.fillMaxWidth().padding(16.dp))
                Spacer(Modifier.height(12.dp))
                if (!messageEnabled) Button(onClick={openSetting(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))}) { Text("Enable notification access") }
                else MessageHub(opacity, Modifier.weight(1f))
            } else if(page == "control") {
                TextButton(onClick={page="home"}) { Text("Back") }
                Text("Control Center",fontSize=30.sp)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                    order.filter { it in tiles }.chunked(2).forEach { pair -> Row(horizontalArrangement=Arrangement.spacedBy(10.dp)) { pair.forEach { tile -> Box(glass.weight(1f).height(76.dp).clickable { runCatching { startActivity(Intent(shortcuts.getValue(tile))) }.onFailure { Toast.makeText(this@MainActivity,"Setting unavailable",Toast.LENGTH_SHORT).show() } }.padding(12.dp),contentAlignment=Alignment.Center) { Text(tile) } }; if(pair.size==1) Spacer(Modifier.weight(1f)) } }
                    Column(glass.fillMaxWidth().padding(16.dp)) { Text("Media volume"); Slider(volume,{ volume=it; runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC,it.toInt(),0) } },valueRange=0f..audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1).toFloat()); Text(if(canWrite) "System brightness" else "Launcher brightness"); Slider(brightness,{ brightness=it; if(canWrite) { runCatching { Settings.System.putInt(contentResolver,Settings.System.SCREEN_BRIGHTNESS,(it*255).toInt().coerceIn(13,255)) }; window.attributes=window.attributes.apply { screenBrightness=-1f } } else window.attributes=window.attributes.apply { screenBrightness=it.coerceAtLeast(.05f) } }); Text(if(canWrite) "System brightness; adaptive brightness may override it" else "Only inside NovaFlow",fontSize=12.sp) }
                    Button(onClick={page="editControl"}) { Text("Customize controls") }
                }
            } else if(page == "editControl") {
                TextButton(onClick={page="control"}) { Text("Back") }
                Text("Customize controls",fontSize=28.sp)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) { order.forEachIndexed { index,tile -> Row(verticalAlignment=Alignment.CenterVertically) { Checkbox(tile in tiles,{ checked -> tiles=if(checked) tiles+tile else tiles-tile; prefs.edit().putStringSet("tiles",tiles).apply() }); Text(tile,modifier=Modifier.weight(1f)); TextButton(enabled=index>0,onClick={ order=order.toMutableList().apply { add(index-1,removeAt(index)) }; prefs.edit().putString("tileOrder",order.joinToString(",")).apply() }) { Text("↑") }; TextButton(enabled=index<order.lastIndex,onClick={ order=order.toMutableList().apply { add(index+1,removeAt(index)) }; prefs.edit().putString("tileOrder",order.joinToString(",")).apply() }) { Text("↓") } } } }
            } else if(page == "permissions") {
                TextButton(onClick={page="settings"}) { Text("Back") }
                Text("Advanced Permissions",fontSize=28.sp)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Column(glass.fillMaxWidth().padding(16.dp)) {
                        Text("System brightness",fontSize=20.sp); Text(if(canWrite) "Allowed" else "Not allowed"); Text("Optional access to adjust device brightness from Control Center.")
                        Button(onClick={openSetting(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,android.net.Uri.parse("package:$packageName")))}) { Text("Manage permission") }
                    }
                    Column(glass.fillMaxWidth().padding(16.dp)) {
                        Text("Default launcher",fontSize=20.sp); Text(if(isHome) "Active" else "Not active"); Button(onClick={chooseHome()}) { Text("Choose home app") }
                    }
                    Column(glass.fillMaxWidth().padding(16.dp)) {
                        Text("Android widgets",fontSize=20.sp); Text("Choose multiple widgets using the Android picker. Swipe the widget row to browse."); Button(onClick={pickWidget()}) { Text("Choose widget") }; if(widgetId.intValue>=0) TextButton(onClick={runCatching { widgetHost.deleteAppWidgetId(widgetId.intValue) }; widgetId.intValue=-1; prefs.edit().remove("widgetId").apply()}) { Text("Remove widget") }; (listOf(widgetId.intValue)+extraWidgets.value).filter { it>=0 }.forEach { id -> var h by remember(id) { mutableFloatStateOf(prefs.getInt("widgetHeight$id",110).coerceIn(80,240).toFloat()) }; Text("Widget $id height"); Slider(h,{h=it;prefs.edit().putInt("widgetHeight$id",it.toInt()).apply()},valueRange=80f..240f); if(id in extraWidgets.value) TextButton(onClick={runCatching { widgetHost.deleteAppWidgetId(id) };extraWidgets.value=extraWidgets.value-id;prefs.edit().putStringSet("extraWidgets",extraWidgets.value.map { it.toString() }.toSet()).apply()}) { Text("Remove widget $id") } }
                    }
                    Column(glass.fillMaxWidth().padding(16.dp)) { Text("Notifications",fontSize=20.sp); Text(if(messageEnabled) "Allowed" else "Not allowed"); Text("Optional access to incoming message notifications. Android grants access to notifications broadly; NovaFlow displays message notifications only."); TextButton(onClick={openSetting(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))}) { Text("Manage notification access") } }
                    Text("Wallpaper and media controls use standard Android APIs. No root access. Secure lock screen remains controlled by Android.")
                }
            } else if(page == "performance") {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    TextButton(onClick={page="settings"}) { Text("Back") }
                    Text("Performance & Graphics",fontSize=28.sp)
                    Text("Active profile: $effective")
                    Text(if(lowRam) "Low-memory device detected" else "Standard memory class detected")
                    val profiles = linkedMapOf("Auto" to "Choose based on device memory", "Performance" to "Static glass, no blur, minute clock", "Balanced" to "Static glass with limited blur", "Quality" to "Moving background and full blur", "Custom" to "Choose individual effects")
                    profiles.forEach { (mode, description) ->
                        Row(Modifier.fillMaxWidth().clickable { performance=mode; prefs.edit().putString("performance",mode).apply() }.padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically) {
                            RadioButton(performance==mode,{performance=mode; prefs.edit().putString("performance",mode).apply()})
                            Column { Text(mode); Text(description,fontSize=12.sp) }
                        }
                    }
                    Row(verticalAlignment=Alignment.CenterVertically) { Text("Respect battery saver",Modifier.weight(1f)); Switch(respectSaver,{respectSaver=it; prefs.edit().putBoolean("respectSaver",it).apply()}) }
                    Row(verticalAlignment=Alignment.CenterVertically) { Text("Background motion",Modifier.weight(1f)); Switch(customMotion,{customMotion=it; prefs.edit().putBoolean("customMotion",it).apply()},enabled=performance=="Custom") }
                    Row(verticalAlignment=Alignment.CenterVertically) { Text("Background blur",Modifier.weight(1f)); Switch(customBlur,{customBlur=it; prefs.edit().putBoolean("customBlur",it).apply()},enabled=performance=="Custom") }
                    Row(verticalAlignment=Alignment.CenterVertically) { Text("Fluid app transitions",Modifier.weight(1f)); Switch(appTransitions,{appTransitions=it; prefs.edit().putBoolean("appTransitions",it).apply()}) }
                    Text(if(animateApps) "App transitions enabled" else "Custom transitions inactive in current mode or system motion settings",fontSize=12.sp)
                    Text("Blur strength: ${blur.toInt()} dp")
                    Slider(blur,{blur=it; prefs.edit().putFloat("blur",it).apply()},valueRange=0f..60f,enabled=useBlur)
                    Text("Glass opacity")
                    Slider(opacity,{opacity=it; prefs.edit().putFloat("opacity",it).apply()},valueRange=0.05f..0.45f)
                    TextButton(onClick={performance="Auto"; appTransitions=true; customMotion=false; customBlur=true; respectSaver=true; blur=24f; opacity=.16f; prefs.edit().putString("performance",performance).putBoolean("appTransitions",true).putBoolean("customMotion",false).putBoolean("customBlur",true).putBoolean("respectSaver",true).putFloat("blur",blur).putFloat("opacity",opacity).apply()}) { Text("Reset graphics defaults") }
                    Text("Battery saver status refreshes when NovaFlow resumes. Blur requires Android 12 or later.",fontSize=12.sp)
                }
            } else if(page == "wallpaper") {
                TextButton(onClick={page="settings"}) { Text("Back") }
                Text("Wallpaper studio",fontSize=28.sp)
                Button(onClick={applyWallpaper(palette,WallpaperManager.FLAG_SYSTEM)}) { Text("Apply home gradient") }
                Button(onClick={applyWallpaper(palette)}) { Text("Apply lock gradient") }
                Button(onClick={pickFile(63,"image/*")}) { Text("Choose home photo") }
                Button(onClick={pickFile(64,"image/*")}) { Text("Choose lock photo") }
            } else if(page == "extras") {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    TextButton(onClick={page="settings"}) { Text("Back") }
                    Text("Launcher options",fontSize=28.sp)
                    Row(verticalAlignment=Alignment.CenterVertically) { Text("Notification badges",Modifier.weight(1f)); Switch(badges,{badges=it;prefs.edit().putBoolean("badges",it).apply()}) }
                    Text("Hidden apps")
                    entries.filter { it.component.flattenToString() in hidden }.forEach { a -> TextButton(onClick={hidden=hidden-a.component.flattenToString();prefs.edit().putStringSet("hidden",hidden).apply()}) { Text("Restore ${a.label}") } }
                    Text("Gestures on NovaFlow title")
                    listOf("none","control","messages","settings").forEach { action -> Row(verticalAlignment=Alignment.CenterVertically) { RadioButton(doubleAction==action,{doubleAction=action;prefs.edit().putString("doubleAction",action).apply()}); Text("Double tap: $action") } }
                    listOf("none","control","messages","settings").forEach { action -> Row(verticalAlignment=Alignment.CenterVertically) { RadioButton(swipeAction==action,{swipeAction=action;prefs.edit().putString("swipeAction",action).apply()}); Text("Swipe down: $action") } }
                    Button(onClick={launchPicker(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json").putExtra(Intent.EXTRA_TITLE,"NovaFlow-backup.json"),61)}) { Text("Export preferences") }
                    Button(onClick={pickFile(62,"application/json")}) { Text("Restore preferences") }
                }
            } else if(page == "settings") {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                TextButton(onClick={page="home"}) { Text("Back") }
                Text("Personalize",fontSize=32.sp)
                Button(onClick={page="filters"}) { Text("Notification filters") }
                Button(onClick={page="pro"}) { Text("Glass & accessibility") }
                Button(onClick={page="extras"}) { Text("Launcher options & backup") }
                Button(onClick={page="wallpaper"}) { Text("Wallpaper studio") }
                Button(onClick={page="performance"}) { Text("Performance & Graphics · $effective") }
                Row(verticalAlignment=Alignment.CenterVertically) { Text("Compact app list",modifier=Modifier.weight(1f)); Switch(compact,{compact=it; prefs.edit().putBoolean("compact",it).apply()}) }
                TextButton(onClick={openSetting(Intent(Settings.ACTION_APPLICATION_SETTINGS))}) { Text("Manage installed apps") }
                Button(onClick={chooseHome()}) { Text("Set as default launcher") }
                Button(onClick={page="permissions"}) { Text("Advanced Permissions Center") }
                Button(onClick={page="messages"}) { Text("Messaging Hub") }
                Button(onClick={page="lock"}) { Text("Lock screen studio") }
                Text("Glass color")
                Row { palettes.forEachIndexed { i,p -> Box(Modifier.padding(8.dp).size(54.dp).background(p[1],RoundedCornerShape(16.dp)).clickable { palette=i; prefs.edit().putInt("palette",i).apply() },contentAlignment=Alignment.Center) { if(i==palette) Text("✓") } } }
                Text("Blur intensity"); Slider(blur,{blur=it; prefs.edit().putFloat("blur",it).apply()},valueRange=0f..60f)
                Text("Glass opacity"); Slider(opacity,{opacity=it; prefs.edit().putFloat("opacity",it).apply()},valueRange=0.05f..0.45f)
                Text("Glass widgets")
                listOf("Clock","Date","Battery").forEach { widget -> Row(verticalAlignment=Alignment.CenterVertically) { Checkbox(widget in widgets,{ checked -> widgets=if(checked) widgets+widget else widgets-widget; prefs.edit().putStringSet("widgets",widgets).apply() }); Text(widget) } }
                Text("Icon shape")
                listOf("Original","Circle","Rounded").forEach { style -> Row(verticalAlignment=Alignment.CenterVertically) { RadioButton(iconStyle==style,{iconStyle=style; prefs.edit().putString("iconStyle",style).apply()}); Text(style) } }
                Text("Installed icon packs")
                Row(verticalAlignment=Alignment.CenterVertically) { RadioButton(pack.isEmpty(),{pack=""; prefs.edit().putString("pack",pack).apply(); refreshApps()}); Text("System icons") }
                remember(revision) { iconPacks() }.forEach { info -> val id=info.activityInfo.packageName; Row(verticalAlignment=Alignment.CenterVertically) { RadioButton(pack==id,{pack=id; prefs.edit().putString("pack",pack).apply(); refreshApps()}); Text(info.loadLabel(packageManager).toString()) } }
                Button(onClick={page="editControl"}) { Text("Customize Control Center") }
                }
            } else {
                TextButton(onClick={page="settings"}) { Text("Back") }
                Text("Lock screen studio",fontSize=26.sp)
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                Column(Modifier.height(300.dp).fillMaxWidth().background(Brush.verticalGradient(colors),RoundedCornerShape(32.dp)).border(1.dp,Color.White.copy(alpha=.25f),RoundedCornerShape(32.dp)).padding(16.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Spacer(Modifier.height(24.dp)); Text(date,fontSize=18.sp); Text(time,fontSize=clockSize.sp,fontWeight=FontWeight.Light,fontFamily=when(prefs.getString("clockFont",if(serif) "Serif" else "Sans")) { "Serif" -> androidx.compose.ui.text.font.FontFamily.Serif; "Mono" -> androidx.compose.ui.text.font.FontFamily.Monospace; "Cursive" -> androidx.compose.ui.text.font.FontFamily.Cursive; else -> androidx.compose.ui.text.font.FontFamily.SansSerif }); Spacer(Modifier.weight(1f)); Text("Preview only",color=Color.White.copy(alpha=.7f)); Spacer(Modifier.height(16.dp))
                }
                Text("Clock font"); listOf("Sans","Serif","Mono","Cursive").forEach { font -> TextButton(onClick={prefs.edit().putString("clockFont",font).apply(); permissionRevision.intValue++}) { Text(font) } }; Text("Clock size"); Slider(clockSize,{clockSize=it; prefs.edit().putFloat("clock",it).apply()},valueRange=40f..90f)
                Row(verticalAlignment=Alignment.CenterVertically) { Text("Serif clock",modifier=Modifier.weight(1f)); Switch(serif,{serif=it; prefs.edit().putBoolean("serif",it).apply()}) }
                Button(onClick={ applyWallpaper(palette) },modifier=Modifier.fillMaxWidth()) { Text("Apply lock screen wallpaper") }
                Text("Clock styling is preview-only. Android controls the real lock screen clock.",fontSize=12.sp)
                }
            }
        }
    }
    }
    private fun launchPicker(intent: Intent, code: Int) { runCatching { startActivityForResult(intent,code) }.onFailure { Toast.makeText(this,"File picker unavailable",Toast.LENGTH_SHORT).show() } }
    private fun pickFile(code:Int,type:String) { launchPicker(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(type),code) }
    private fun java.io.InputStream.readBytesLimited():String { val out=java.io.ByteArrayOutputStream(); val buf=ByteArray(4096); while(true) { val n=read(buf); if(n<0) break; require(out.size()+n<=262144); out.write(buf,0,n) }; return out.toString("UTF-8") }
    private val backupKeys = setOf("favorites","hidden","folders","labels","individualIcons","badges","doubleAction","swipeAction","performance","compact","customMotion","customBlur","respectSaver","appTransitions","palette","clock","serif","blur","opacity","iconStyle","pack","widgets","tiles","tileOrder","corner","reduceMotion","safeGraphics","adaptiveColors","hidePreviews","haptics","autoTheme","clockFont","blockedNotifications")
    private fun exportPrefs():String { val obj=org.json.JSONObject(); prefs.all.filterKeys { it in backupKeys }.forEach { (k,v)->obj.put(k,if(v is Set<*>) org.json.JSONArray(v.toList()) else v) }; return obj.toString() }
    private fun importPrefs(raw:String) { val obj=org.json.JSONObject(raw); require(obj.length()<=64); require(obj.keys().asSequence().all { it in backupKeys }); val edit=prefs.edit(); val sets=setOf("favorites","hidden","folders","labels","individualIcons","widgets","tiles","blockedNotifications"); val bools=setOf("badges","compact","customMotion","customBlur","respectSaver","appTransitions","serif","reduceMotion","safeGraphics","adaptiveColors","hidePreviews","haptics","autoTheme"); val floats=mapOf("clock" to 40f..90f,"blur" to 0f..60f,"opacity" to .05f.. .45f,"corner" to 8f..40f); for(k in backupKeys) { if(!obj.has(k)) continue; when { k in sets -> { val a=obj.getJSONArray(k); require(a.length()<=3000); edit.putStringSet(k,(0 until a.length()).map { a.getString(it).take(500) }.toSet()) }; k in bools -> edit.putBoolean(k,obj.getBoolean(k)); k in floats -> edit.putFloat(k,obj.getDouble(k).toFloat().also { require(it.isFinite()) }.coerceIn(floats.getValue(k))); k=="palette" -> edit.putInt(k,obj.getInt(k).coerceIn(0,2)); else -> { val v=obj.getString(k).take(500); if(k !in setOf("doubleAction","swipeAction") || v in setOf("none","control","messages","settings")) edit.putString(k,v) } } }; edit.apply() }
    private fun applyWallpaper(index:Int, flag:Int=WallpaperManager.FLAG_LOCK) {
        val colors = listOf(intArrayOf(0xFF10152B.toInt(),0xFF394D80.toInt(),0xFF171D36.toInt()),intArrayOf(0xFF25132E.toInt(),0xFF87506E.toInt(),0xFF231B39.toInt()),intArrayOf(0xFF102D2C.toInt(),0xFF397A78.toInt(),0xFF142B3A.toInt()))[index]
        Thread { val result=runCatching { val b=Bitmap.createBitmap(if(lowRam) 540 else 1080,if(lowRam) 1200 else 2400,Bitmap.Config.ARGB_8888); try { Canvas(b).drawRect(0f,0f,b.width.toFloat(),b.height.toFloat(),Paint().apply { shader=LinearGradient(0f,0f,b.width.toFloat(),b.height.toFloat(),colors,null,Shader.TileMode.CLAMP) }); WallpaperManager.getInstance(this).setBitmap(b,null,true,flag) } finally { b.recycle() } }; runOnUiThread { Toast.makeText(this,if(result.isSuccess) "Wallpaper applied" else "Wallpaper change unavailable",Toast.LENGTH_SHORT).show() } }.start()
    }
}

private fun glassPanel(opacity:Float,corner:Float):Modifier = Modifier.clip(RoundedCornerShape(corner.dp)).background(Color.White.copy(alpha=opacity)).border(1.dp,Color.White.copy(alpha=.25f),RoundedCornerShape(corner.dp))
