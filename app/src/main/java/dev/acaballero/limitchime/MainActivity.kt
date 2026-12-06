package dev.acaballero.limitchime

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowInsets
import android.provider.Settings
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import android.os.SystemClock
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val Charcoal = Color(0xFF191B1D)
private val Panel = Color(0xFF161A1B)
private val Bezel = Color(0xFF121517)
private val Phosphor = Color(0xFFEDF1E9)
private val Quiet = Color(0xFFBBC4C6)
private val Line = Color(0xFF43494B)
private val Control = Color(0xFF30383A)
private val Ghost = Color(0xFF272F30)
private val Alert = Color(0xFFF29F95)
private val SignRed = Color(0xFFB63B31)
private val SignWhite = Color(0xFFFAF5E8)
private val BodyType = FontFamily(Font(R.font.barlow_regular), Font(R.font.barlow_semibold, FontWeight.SemiBold))
private val themeTypography = Typography().let {
    it.copy(
        bodyLarge = it.bodyLarge.copy(fontFamily = BodyType),
        bodyMedium = it.bodyMedium.copy(fontFamily = BodyType),
        bodySmall = it.bodySmall.copy(fontFamily = BodyType),
        titleLarge = it.titleLarge.copy(fontFamily = BodyType),
        titleMedium = it.titleMedium.copy(fontFamily = BodyType),
        labelLarge = it.labelLarge.copy(fontFamily = BodyType, fontWeight = FontWeight.SemiBold),
        labelMedium = it.labelMedium.copy(fontFamily = BodyType)
    )
}

class MainActivity : ComponentActivity() {
    override fun onStop() {
        DriveService.stopSoundPreview()
        super.onStop()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(primary = Phosphor, onPrimary = Charcoal,
                    background = Charcoal, onBackground = Phosphor, surface = Charcoal,
                    onSurface = Phosphor, outline = Line, error = Alert),
                typography = themeTypography
            ) { LimitChime() }
        }
    }

    internal fun applyScreenMode(fullScreen: Boolean, orientation: String) {
        requestedOrientation = if (!fullScreen) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        else if (orientation == "landscape") ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                if (fullScreen) {
                    controller.systemBarsBehavior = android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
                } else controller.show(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (fullScreen) {
                View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            } else View.SYSTEM_UI_FLAG_VISIBLE
        }
    }
}

private data class DemoReading(val speed: Int, val limit: Int?, val note: String)
private val demoReadings = listOf(
    DemoReading(27, 30, "Tramo de 30"), DemoReading(30, 30, "Tramo de 30"),
    DemoReading(48, 30, "Por encima del límite"), DemoReading(48, 30, "Por encima del límite"),
    DemoReading(48, 30, "Por encima del límite"), DemoReading(43, null, "Dos vías paralelas: límite incierto"),
    DemoReading(43, null, "Dos vías paralelas: límite incierto"),
    DemoReading(46, 50, "Tramo de 50"), DemoReading(47, 50, "Tramo de 50")
)

@Composable
private fun LimitChime() {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val current by DriveService.state.collectAsStateWithLifecycle()
    val prefs = remember { context.getSharedPreferences(DriveService.PREFS, Context.MODE_PRIVATE) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var overlaySettings by rememberSaveable { mutableStateOf(false) }
    var fullScreen by remember { mutableStateOf(prefs.getBoolean("fullscreen_enabled", false)) }
    var screenOrientation by remember { mutableStateOf(prefs.getString("fullscreen_orientation", "portrait") ?: "portrait") }
    var preview by remember { mutableStateOf(false) }
    var previewStep by remember { mutableIntStateOf(0) }
    var previewRun by remember { mutableIntStateOf(0) }
    var previewEnded by remember { mutableStateOf(false) }
    var previewFixed by remember { mutableStateOf<Int?>(null) }
    var fixedSelected by rememberSaveable { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var installed by remember { mutableStateOf(OfflineLimits.isInstalled(context)) }
    var bundled by remember { mutableStateOf(OfflineLimits.isUsingBundled(context)) }
    var margin by remember { mutableIntStateOf(prefs.getInt(DriveService.KEY_ALERT_MARGIN, DriveService.DEFAULT_ALERT_MARGIN).coerceIn(0, DriveService.MAX_ALERT_MARGIN)) }
    var soundPattern by remember { mutableStateOf(DriveService.loadPattern(prefs)) }
    var marginUsesPercent by remember { mutableStateOf(prefs.getBoolean(DriveService.KEY_ALERT_MARGIN_USES_PERCENT, false)) }
    var marginPercent by remember { mutableIntStateOf(prefs.getInt(DriveService.KEY_ALERT_MARGIN_PERCENT, 10).coerceIn(0, AlertGate.MAX_MARGIN_PERCENT)) }
    var capEnabled by remember { mutableStateOf(prefs.getBoolean(DriveService.KEY_PERSONAL_CAP_ENABLED, false)) }
    var personalCap by remember { mutableIntStateOf(prefs.getInt(DriveService.KEY_PERSONAL_CAP_KMH,
        AlertTarget.DEFAULT_PERSONAL).coerceIn(AlertTarget.MIN_PERSONAL, AlertTarget.MAX_PERSONAL)) }
    var alerts by remember { mutableStateOf(prefs.getBoolean(DriveService.KEY_SOUND_ENABLED, true)) }
    var logsEnabled by remember { mutableStateOf(DiagnosticLog.enabled(context)) }
    var logsAvailable by remember { mutableStateOf(DiagnosticLog.hasLogs(context)) }
    var fixedSpeed by rememberSaveable { mutableIntStateOf(prefs.getInt(DriveService.KEY_LAST_FIXED_CAP, 30)
        .coerceIn(AlertTarget.MIN_PERSONAL, AlertTarget.MAX_PERSONAL)) }
    val previews = remember(previewFixed) {
        previewFixed?.let { cap ->
            listOf(DemoReading(cap-5, null, "Por debajo de tu tope"),
                DemoReading(cap, null, "En tu tope"), DemoReading(cap+4, null, "Por encima de tu tope"),
                DemoReading(cap+4, null, "Por encima de tu tope"), DemoReading(cap-3, null, "Por debajo de tu tope"))
        } ?: demoReadings
    }
    fun startDrive() {
        val fixed = fixedSpeed.takeIf { fixedSelected }
        if (fixed != null) prefs.edit().putInt(DriveService.KEY_LAST_FIXED_CAP, fixed).apply()
        fixedSelected = false
        DriveService.start(context, fixed)
    }
    fun startDemo(fixed: Int? = null) {
        previewFixed = fixed
        previewStep = 0
        previewEnded = false
        preview = true
        settings = false
        status = null
    }
    fun setFullScreen(enabled: Boolean) {
        fullScreen = enabled
        prefs.edit().putBoolean("fullscreen_enabled", enabled).apply()
    }
    fun setOrientation(value: String) {
        screenOrientation = value
        prefs.edit().putString("fullscreen_orientation", value).apply()
    }
    var custom by remember { mutableStateOf(prefs.getString(DriveService.KEY_SOUND_URI, null) != null) }
    var soundName by remember { mutableStateOf(prefs.getString(DriveService.KEY_SOUND_NAME, null)) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        val result = withContext(Dispatchers.IO) { runCatching { OfflineLimits.prepareBundled(context) } }
        installed = OfflineLimits.isInstalled(context)
        bundled = OfflineLimits.isUsingBundled(context)
        if (result.isFailure) status = "No se pudo preparar el mapa incluido."
        loading = false
    }
    LaunchedEffect(preview, previewRun) {
        if (!preview) return@LaunchedEffect
        previewEnded = false
        val gate = AlertGate()
        previews.forEachIndexed { index, sample ->
            previewStep = index
            val effectiveMargin = if (marginUsesPercent) AlertGate.marginForPercent(sample.limit, marginPercent) else margin
            val target = AlertTarget.pick(sample.limit, null, previewFixed, effectiveMargin)
            when (gate.decide(sample.speed, target?.speedKmh, if (target?.isPersonal == true) 0 else effectiveMargin,
                soundPattern, alerts, SystemClock.elapsedRealtime())) {
                AlertGate.Decision.CHIME -> if (!settings && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                    DriveService.previewSound(context, personal = target?.isPersonal == true, maxClipMs = soundPattern.clipMs) else Unit
                AlertGate.Decision.SILENCE -> DriveService.stopSoundPreview()
                AlertGate.Decision.NONE -> Unit
            }
            delay(1400)
        }
        previewEnded = true
    }
    val overlayPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Settings.canDrawOverlays(context) && current.active) DriveService.setOverlay(context, true)
        else if (!Settings.canDrawOverlays(context)) status = "El permiso del flotante sigue desactivado."
    }
    val notePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            startDrive()
        } else status = "Hace falta ubicación precisa para distinguir calles cercanas."
    }
    val selectMap = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !current.active) scope.launch {
            loading = true
            status = null
            val result = withContext(Dispatchers.IO) { runCatching {
                val input = context.contentResolver.openInputStream(uri) ?: error("No se pudo abrir")
                input.use { OfflineLimits.install(context, it) }
            } }
            installed = OfflineLimits.isInstalled(context)
            bundled = OfflineLimits.isUsingBundled(context)
            status = if (result.isSuccess) "Mapa offline instalado." else "No pude instalar el mapa. Comprueba que sea un paquete de LimitChime."
            loading = false
        }
    }
    val selectSound = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !current.active) scope.launch {
            loading = true
            val result = withContext(Dispatchers.IO) {
                runCatching { copyAudio(context, uri) to readSoundName(context, uri) }
            }
            result.getOrNull()?.let { (audio, name) ->
                prefs.edit().putString(DriveService.KEY_SOUND_URI, audio.toString())
                    .putString(DriveService.KEY_SOUND_NAME, name).apply()
                soundName = name
                custom = true
            }
            status = if (result.isSuccess) "Sonido importado al dispositivo." else "No pude importar el audio. Comprueba el formato (máximo 12 MB)."
            loading = false
        }
    }
    val saveLogs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching {
                val output = context.contentResolver.openOutputStream(uri) ?: error("No se pudo crear el archivo")
                DiagnosticLog.export(context, output)
            } }
            status = if (result.isSuccess) "Logs exportados." else "No se pudieron guardar los logs."
            logsAvailable = DiagnosticLog.hasLogs(context)
        }
    }
    LaunchedEffect(fullScreen, screenOrientation) {
        (context as? MainActivity)?.applyScreenMode(fullScreen, screenOrientation)
    }
    fun switchFloating() {
        status = null
        if (!current.active) { status = "Inicia un trayecto antes de activar el flotante.";return }
        if (current.overlayVisible) DriveService.setOverlay(context, false)
        else if (Settings.canDrawOverlays(context)) DriveService.setOverlay(context, true)
        else {
            runCatching {
                overlayPermission.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName)))
            }.onFailure { status = "No se pudo abrir el ajuste de superposición de Android." }
        }
    }
    fun leaveDemo() { preview = false; DriveService.stopSoundPreview() }
    BackHandler(settings || preview) {
        if (settings && overlaySettings) overlaySettings = false
        else if (settings) settings = false else leaveDemo()
        status = null
    }
    BackHandler(fullScreen && !settings && !preview) { setFullScreen(false) }
    Surface(modifier = Modifier.fillMaxSize(), color = Charcoal) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier.widthIn(max = 570.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (settings && overlaySettings) "Flotante" else if (settings) "Ajustes" else "LimitChime", fontSize = 25.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = { setFullScreen(!fullScreen) }) { Text(if (fullScreen) "Salir" else "Pantalla") }
                    TextButton(onClick = {
                        if (settings && overlaySettings) overlaySettings = false
                        else { if (!settings && preview) leaveDemo(); settings = !settings }
                        status = null
                    }) { Text(if (settings) "Volver" else "Ajustes", fontSize = 16.sp) }
                }
                HorizontalDivider(color = Line)
                if (settings && overlaySettings) {
                    OverlaySettings(current) { DriveService.editOverlay(context) }
                } else if (settings) {
                    SettingLine("Pantalla completa", if (fullScreen) "Vista inmersiva activada." else "Oculta las barras del sistema y fija la orientación.") {
                        Switch(checked = fullScreen, onCheckedChange = ::setFullScreen)
                    }
                    SettingLine("Orientación", if (screenOrientation == "landscape") "Horizontal" else "Vertical") {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            FilterChip(selected = screenOrientation == "portrait", onClick = { setOrientation("portrait") },
                                label = { Text("Vertical") })
                            FilterChip(selected = screenOrientation == "landscape", onClick = { setOrientation("landscape") },
                                label = { Text("Horizontal") })
                        }
                    }
                    SettingLine("Flotante", "Diseño, medidas y vista previa antes de abrirlo.") {
                        Button(onClick = { overlaySettings = true }) { Text("Personalizar flotante") }
                    }
                    SettingLine("Mapa sin conexión", when {
                        loading && !installed -> "Preparando el mapa…"
                        bundled -> "Mapa de prueba incluido"
                        installed -> "Paquete importado"
                        else -> "Sin paquete"
                    }) {
                        Button(onClick = { selectMap.launch(arrayOf("*/*")) }, enabled = !current.active && !loading) { Text("Importar mapa") }
                    }
                    TomTomSettings(context, current.active)
                    SettingLine("Logs de diagnóstico", if (logsEnabled) "Guardando en este teléfono." else "Desactivados.") {
                        Switch(checked = logsEnabled, onCheckedChange = {
                            logsEnabled = it
                            DiagnosticLog.setEnabled(context, it)
                            logsAvailable = logsAvailable || it
                        })
                    }
                    Text("Registran velocidad, límites, precisión GPS, consultas y avisos. No guardan coordenadas ni la clave de TomTom.",
                        color = Quiet, modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp))
                    OutlinedButton(onClick = { saveLogs.launch("limitchime-logs.txt") },
                        enabled = logsAvailable || logsEnabled, modifier = Modifier.fillMaxWidth()) {
                        Text("Exportar logs")
                    }
                    SettingLine("Aviso sonoro", if (custom) "Sonido personalizado" else "Sonido de serie") {
                        Switch(checked = alerts, onCheckedChange = {
                            alerts = it
                            prefs.edit().putBoolean(DriveService.KEY_SOUND_ENABLED, it).apply()
                        })
                    }
                    if (current.active) {
                        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp)) {
                            Text("Ajustes de audio bloqueados durante el trayecto.", color = Quiet)
                            OutlinedButton(onClick = { DriveService.stop(context) }) { Text("Finalizar para editar") }
                        }
                    }
                    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        val marginText = if (marginUsesPercent) "+$marginPercent %" else "+$margin km/h"
                        Text("Margen del aviso: $marginText", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = !marginUsesPercent, enabled = !current.active,
                                onClick = {
                                    marginUsesPercent = false
                                    prefs.edit().putBoolean(DriveService.KEY_ALERT_MARGIN_USES_PERCENT, false).apply()
                                }, label = { Text("km/h") })
                            FilterChip(selected = marginUsesPercent, enabled = !current.active,
                                onClick = {
                                    marginUsesPercent = true
                                    prefs.edit().putBoolean(DriveService.KEY_ALERT_MARGIN_USES_PERCENT, true).apply()
                                }, label = { Text("Porcentaje") })
                        }
                        if (marginUsesPercent) {
                            val example = AlertGate.threshold(50, AlertGate.marginForPercent(50, marginPercent))
                            Text("Con límite de 50 km/h, avisa desde $example km/h.", color = Quiet)
                            Slider(value = marginPercent.toFloat(), onValueChange = { marginPercent = it.roundToInt() },
                                onValueChangeFinished = { prefs.edit().putInt(DriveService.KEY_ALERT_MARGIN_PERCENT, marginPercent).apply() },
                                valueRange = 0f..AlertGate.MAX_MARGIN_PERCENT.toFloat(), steps = AlertGate.MAX_MARGIN_PERCENT - 1,
                                enabled = !current.active, modifier = Modifier.semantics { contentDescription = "Margen en porcentaje" })
                        } else {
                            Text("Con margen 0, suena al superar el límite.", color = Quiet)
                            Slider(value = margin.toFloat(), onValueChange = { margin = it.roundToInt() },
                                onValueChangeFinished = { prefs.edit().putInt(DriveService.KEY_ALERT_MARGIN, margin).apply() },
                                valueRange = 0f..DriveService.MAX_ALERT_MARGIN.toFloat(), steps = DriveService.MAX_ALERT_MARGIN - 1,
                                enabled = !current.active, modifier = Modifier.semantics { contentDescription = "Margen en kilómetros por hora" })
                        }
                    }
                    AlertSoundSettings(
                        pattern = soundPattern, canEdit = !current.active && !loading, alertsEnabled = alerts,
                        hasCustom = custom, customName = soundName,
                        onChange = { soundPattern = it; DriveService.savePattern(prefs, it) },
                        onImport = { selectSound.launch(arrayOf("audio/*")) },
                        onRestore = {
                            prefs.edit().remove(DriveService.KEY_SOUND_URI).remove(DriveService.KEY_SOUND_NAME).apply()
                            soundName = null
                            custom = false
                        },
                        onTestError = { status = "No se pudo probar el sonido." },
                    )
                    SettingLine("Tope personal", "Solo si no se sabe el límite de la vía. Usa un sonido distinto.") {
                        Switch(checked = capEnabled, enabled = alerts, onCheckedChange = {
                            capEnabled = it
                            prefs.edit().putBoolean(DriveService.KEY_PERSONAL_CAP_ENABLED, it).apply()
                        })
                    }
                    if (capEnabled) {
                        Column(Modifier.fillMaxWidth()) {
                            Text("Tope personal: $personalCap km/h", fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
                            Slider(value = personalCap.toFloat(),
                                onValueChange = { personalCap = (it / 5).roundToInt() * 5 },
                                onValueChangeFinished = { prefs.edit().putInt(DriveService.KEY_PERSONAL_CAP_KMH, personalCap).apply() },
                                valueRange = AlertTarget.MIN_PERSONAL.toFloat()..AlertTarget.MAX_PERSONAL.toFloat(),
                                steps = (AlertTarget.MAX_PERSONAL - AlertTarget.MIN_PERSONAL) / 5 - 1, enabled = alerts,
                                modifier = Modifier.semantics { contentDescription = "Velocidad del tope personal" })
                            TextButton(onClick = { DriveService.previewSound(context, personal = true) },
                                enabled = !current.active && !loading) { Text("Probar aviso personal") }
                        }
                    }
                    if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        TextButton(onClick = { notePermission.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Permitir notificación de trayecto") }
                    }
                    Spacer(Modifier.height(18.dp))
                    Text("Datos de mapas: © OpenStreetMap contributors (ODbL).\nopenstreetmap.org/copyright",
                        color = Quiet, modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { startDemo() },
                        enabled = !current.active && !loading) { Text("Simular trayecto sin GPS") }
                } else {
                    val reading = previews[previewStep.coerceIn(0, previews.lastIndex)]
                    val speed = if (preview) reading.speed else current.speedKmh
                    val limit = if (preview) reading.limit else current.limitKmh
                    val exceeded = speed != null && limit != null && speed > limit
                    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (preview) "Vista previa · datos de ejemplo" else if (current.active) "Trayecto activo" else "Trayecto detenido",
                            color = Quiet, modifier = Modifier.weight(1f))
                        Text(if (preview) "DEMO" else if (current.speedKmh != null) "GPS" else if (current.active) "BUSCANDO GPS" else "",
                            fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    if (current.active || preview) Spacer(Modifier.height(20.dp))
                    SpeedReadout(speed, compact = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                    Spacer(Modifier.height(22.dp))
                    HorizontalDivider(color = Line)
                    Row(Modifier.fillMaxWidth().heightIn(min = 88.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                            Text(if (limit == null) "Límite sin confirmar" else "Límite", fontWeight = FontWeight.SemiBold, fontSize = 23.sp)
                            Text(when {
                                preview -> reading.note
                                limit != null && current.limitFromTomTom -> if (exceeded) "Por encima del límite · TomTom" else "TomTom · dato online"
                                limit != null -> if (exceeded) "Por encima del límite" else "Dato del mapa"
                                current.limitStatus != null -> current.limitStatus ?: ""
                                !installed -> "No hay un mapa offline instalado"
                                else -> "Esperando una vía confirmada"
                            }, color = if (exceeded) Alert else Quiet, fontSize = 16.sp)
                        }
                        if (limit != null) SpeedSign(limit) else Text("—", color = Quiet, fontSize = 32.sp, modifier = Modifier.padding(end = 16.dp))
                    }
                    HorizontalDivider(color = Line)
                    Text(when {
                        preview && previewEnded -> "Simulación terminada."
                        preview && previewFixed != null -> "Prueba de aviso fijo: $previewFixed km/h · sin GPS"
                        preview -> "Simulación. No usa tu ubicación."
                        !alerts -> "Sonido desactivado"
                        current.fixedCapKmh != null -> "Aviso fijo a ${current.fixedCapKmh} km/h · No es el límite de la vía."
                        !current.active -> "Elige cómo quieres recibir los avisos."
                        limit == null && current.personalCapKmh != null ->
                            "Tope personal: ${current.personalCapKmh} km/h · No es el límite de la vía."
                        limit == null -> "Sin aviso hasta confirmar el límite."
                        current.alertAudioStatus != null -> current.alertAudioStatus ?: ""
                        current.alertThresholdKmh != null -> "Aviso desde ${current.alertThresholdKmh} km/h"
                        else -> "Aviso sonoro activo"
                    }, color = Quiet, modifier = Modifier.fillMaxWidth().padding(vertical = 17.dp))
                    if (!preview && !current.active) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            FilterChip(selected = !fixedSelected, onClick = { fixedSelected = false },
                                label = { Text("Mapa") }, modifier = Modifier.weight(1f))
                            FilterChip(selected = fixedSelected, onClick = { fixedSelected = true },
                                label = { Text("Aviso fijo") }, modifier = Modifier.weight(1f))
                        }
                        if (fixedSelected) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(onClick = { fixedSpeed -= 5 }, enabled = fixedSpeed > AlertTarget.MIN_PERSONAL) { Text("−5") }
                                Text("$fixedSpeed km/h", fontSize = 23.sp, fontWeight = FontWeight.SemiBold,
                                    textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
                                OutlinedButton(onClick = { fixedSpeed += 5 }, enabled = fixedSpeed < AlertTarget.MAX_PERSONAL) { Text("+5") }
                            }
                            Text("Solo este trayecto. Funciona aunque falte el límite del mapa.", color = Quiet,
                                modifier = Modifier.fillMaxWidth())
                            TextButton(onClick = { startDemo(fixedSpeed) }) { Text("Probar aviso fijo sin GPS") }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = { if (preview) leaveDemo() else switchFloating() },
                            enabled = preview || current.active, modifier = Modifier.weight(1f).heightIn(min = 48.dp), shape = RoundedCornerShape(5.dp)) {
                            Text(if (preview) "Salir de demo" else if (current.overlayVisible) "Ocultar flotante" else "Flotante")
                        }
                        Button(onClick = {
                            status = null
                            if (preview) { previewRun++; previewEnded = false; return@Button }
                            if (current.active) DriveService.stop(context)
                            else if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) startDrive()
                            else locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                        }, enabled = if (preview) previewEnded else !loading, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            shape = RoundedCornerShape(5.dp), colors = ButtonDefaults.buttonColors(containerColor = Control, contentColor = Phosphor)) {
                            Text(if (preview) "Repetir" else if (current.active) "Finalizar" else "Iniciar")
                        }
                    }
                }
                (status ?: current.message)?.let {
                    Text(it, color = Quiet, modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp))
                }
                if (loading) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}
@Composable private fun SettingLine(title: String, subtitle: String, action: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
            Text(subtitle, color = Quiet, fontSize = 15.sp)
        }
        action()
    }
    HorizontalDivider(color = Line)
}

private val segments = listOf(
    floatArrayOf(1f,0f,13f,0f,14f,1f,12f,3f,2f,3f,0f,1f),
    floatArrayOf(14f,2f,15f,3f,15f,11f,13f,13f,12f,11f,12f,5f),
    floatArrayOf(13f,15f,15f,17f,15f,25f,14f,26f,12f,23f,12f,17f),
    floatArrayOf(2f,25f,12f,25f,14f,27f,13f,28f,1f,28f,0f,27f),
    floatArrayOf(0f,15f,2f,17f,2f,23f,0f,26f,-1f,25f,-1f,17f),
    floatArrayOf(0f,2f,2f,5f,2f,11f,0f,13f,-1f,11f,-1f,3f),
    floatArrayOf(2f,12f,12f,12f,14f,14f,12f,16f,2f,16f,0f,14f)
)
private val digits = mapOf('0' to "012345",'1' to "12",'2' to "01643",'3' to "01236",'4' to "5612",
    '5' to "05623",'6' to "056234",'7' to "012",'8' to "0123456",'9' to "012356", '–' to "6")

@Composable private fun SpeedReadout(value: Int?, compact: Boolean = false) {
    val cardMinHeight = if (compact) 136.dp else 186.dp
    val digitMinHeight = if (compact) 86.dp else 122.dp
    val digitHeight = if (compact) 104.dp else 174.dp
    Column(Modifier.fillMaxWidth().heightIn(min = cardMinHeight).background(Bezel, RoundedCornerShape(4.dp)).border(1.dp, Line, RoundedCornerShape(4.dp)).padding(9.dp)) {
        Column(Modifier.fillMaxWidth().background(Panel).padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text("VELOCIDAD", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, color = Quiet)
            val chars = value?.toString() ?: "––"
            Canvas(
                Modifier.fillMaxWidth().heightIn(min = digitMinHeight).height(digitHeight).semantics {
                    contentDescription = if (value == null) "Velocidad sin lectura" else "$value kilómetros por hora"
                }
            ) {
                val logicalWidth = 19 * (chars.length - 1) + 17
                val scale = minOf(size.width / (logicalWidth + 4), size.height / 30)
                val x0 = (size.width - logicalWidth * scale) / 2 + scale
                val y0 = (size.height - 28 * scale) / 2
                chars.forEachIndexed { column, ch ->
                    val lit = digits[ch].orEmpty()
                    segments.forEachIndexed { index, p ->
                        val path = Path().apply {
                            moveTo(x0 + (19 * column + p[0]) * scale, y0 + p[1] * scale)
                            for (i in 2 until p.size step 2) lineTo(x0 + (19 * column + p[i]) * scale, y0 + p[i + 1] * scale)
                            close()
                        }
                        drawPath(path, if (index.digitToChar() in lit) Phosphor else Ghost)
                    }
                }
            }
            Text("km/h", color = Phosphor, textAlign = TextAlign.End, fontSize = 20.sp, modifier = Modifier.fillMaxWidth())
        }
    }
}
@Composable private fun SpeedSign(limit: Int) {
    Box(Modifier.size(59.dp).semantics { contentDescription = "Límite: $limit kilómetros por hora" }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            drawCircle(SignRed)
            drawCircle(SignWhite, radius = size.minDimension / 2 - 5.dp.toPx())
        }
        Text(limit.toString(), color = Charcoal, fontSize = if (limit >= 100) 22.sp else 28.sp, fontWeight = FontWeight.SemiBold)
    }
}
private fun readSoundName(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (!cursor.moveToFirst()) null else cursor.getString(0)?.map { if (it.isISOControl()) ' ' else it }
            ?.joinToString("")?.trim()?.take(64)?.ifBlank { null }
    }
}.getOrNull()

private fun copyAudio(context: Context, uri: Uri): Uri {
    val out = File.createTempFile("chime-", ".audio", context.filesDir)
    try {
        context.contentResolver.openInputStream(uri)?.use { i ->
            out.outputStream().use { o ->
                val buf = ByteArray(16384)
                var total = 0L
                while (true) {
                    val n = i.read(buf); if (n < 0) break
                    total += n
                    require(total <= 12 * 1024 * 1024)
                    o.write(buf, 0, n)
                }
                require(total > 0)
            }
        } ?: error("No se pudo abrir")
        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(out.absolutePath)
            require((0 until extractor.trackCount).any { i ->
                extractor.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            }) { "El fichero no contiene audio compatible." }
        } finally { extractor.release() }
        val audio = File(context.filesDir, "chime.audio")
        java.nio.file.Files.move(out.toPath(), audio.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        return Uri.fromFile(audio)
    } finally { out.delete() }
}
