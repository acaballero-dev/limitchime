package dev.acaballero.limitchime

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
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
}

@Composable
private fun LimitChime() {
    val context = LocalContext.current
    val current by DriveService.state.collectAsStateWithLifecycle()
    val prefs = remember { context.getSharedPreferences(DriveService.PREFS, Context.MODE_PRIVATE) }
    var settings by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var installed by remember { mutableStateOf(OfflineLimits.isInstalled(context)) }
    var alerts by remember { mutableStateOf(prefs.getBoolean(DriveService.KEY_SOUND_ENABLED, true)) }
    var custom by remember { mutableStateOf(prefs.getString(DriveService.KEY_SOUND_URI, null) != null) }
    val scope = rememberCoroutineScope()
    val overlayPermission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Settings.canDrawOverlays(context) && current.active) DriveService.setOverlay(context, true)
        else if (!Settings.canDrawOverlays(context)) status = "El permiso del flotante sigue desactivado."
    }
    val notePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            DriveService.start(context)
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
            status = if (result.isSuccess) "Mapa offline instalado." else "No pude instalar el mapa. Comprueba que sea un paquete de LimitChime."
            loading = false
        }
    }
    val selectSound = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !current.active) scope.launch {
            loading = true
            val result = withContext(Dispatchers.IO) { runCatching { copyAudio(context, uri) } }
            result.getOrNull()?.let { audio ->
                prefs.edit().putString(DriveService.KEY_SOUND_URI, audio.toString()).apply()
                custom = true
            }
            status = if (result.isSuccess) "Sonido importado al dispositivo." else "No pude importar el sonido (máximo 12 MB)."
            loading = false
        }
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
    BackHandler(settings || preview) { if (settings) settings = false else preview = false;status = null }
    Surface(modifier = Modifier.fillMaxSize(), color = Charcoal) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier.widthIn(max = 570.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (settings) "Ajustes" else "LimitChime", fontSize = 25.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    TextButton(onClick = { settings = !settings;status = null }) { Text(if (settings) "Volver" else "Ajustes", fontSize = 16.sp) }
                }
                HorizontalDivider(color = Line)
                if (settings) {
                    SettingLine("Mapa sin conexión", if (installed) "Paquete instalado" else "Sin paquete") {
                        Button(onClick = { selectMap.launch(arrayOf("*/*")) }, enabled = !current.active && !loading) { Text("Importar mapa") }
                    }
                    SettingLine("Aviso sonoro", if (custom) "Sonido personalizado" else "Sonido de serie") {
                        Switch(checked = alerts, onCheckedChange = {
                            alerts = it
                            prefs.edit().putBoolean(DriveService.KEY_SOUND_ENABLED, it).apply()
                        })
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { selectSound.launch(arrayOf("audio/*")) }, enabled = !current.active && !loading) { Text("Elegir sonido") }
                        if (custom) TextButton(onClick = {
                            prefs.edit().remove(DriveService.KEY_SOUND_URI).apply()
                            custom = false
                        }, enabled = !current.active && !loading) { Text("Restaurar sonido") }
                    }
                    if (current.overlayVisible) SettingLine("Tamaño y posición", "Ajusta el flotante con el vehículo parado.") {
                        Button(onClick = { DriveService.editOverlay(context) }) { Text("Colocar") }
                    }
                    if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                        TextButton(onClick = { notePermission.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Permitir notificación de trayecto") }
                    }
                    Spacer(Modifier.height(18.dp))
                    Text("Datos de mapas: © OpenStreetMap contributors (ODbL).\nopenstreetmap.org/copyright",
                        color = Quiet, modifier = Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = {
                        preview = !preview
                        settings = false
                        status = null
                    }, enabled = !current.active && !loading) { Text("Vista previa sin GPS") }
                } else {
                    val speed = if (preview) 46 else current.speedKmh
                    val limit = if (preview) 50 else current.limitKmh
                    val exceeded = speed != null && limit != null && speed > limit
                    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(if (preview) "Vista previa · datos de ejemplo" else if (current.active) "Trayecto activo" else "Trayecto detenido",
                            color = Quiet, modifier = Modifier.weight(1f))
                        Text(if (preview) "DEMO" else if (current.speedKmh != null) "GPS" else if (current.active) "BUSCANDO GPS" else "",
                            fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    if (current.active || preview) Spacer(Modifier.height(20.dp))
                    SpeedReadout(speed)
                    Spacer(Modifier.height(22.dp))
                    HorizontalDivider(color = Line)
                    Row(Modifier.fillMaxWidth().heightIn(min = 88.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                            Text(if (limit == null) "Límite sin confirmar" else "Límite", fontWeight = FontWeight.SemiBold, fontSize = 23.sp)
                            Text(when {
                                preview -> "Dato de ejemplo"
                                limit != null -> if (exceeded) "Por encima del límite" else "Dato del mapa"
                                !installed -> "No hay un mapa offline instalado"
                                else -> "Esperando una vía confirmada"
                            }, color = if (exceeded) Alert else Quiet, fontSize = 16.sp)
                        }
                        if (limit != null) SpeedSign(limit) else Text("—", color = Quiet, fontSize = 32.sp, modifier = Modifier.padding(end = 16.dp))
                    }
                    HorizontalDivider(color = Line)
                    Text(when {
                        preview -> "La demo no usa ubicación ni emite avisos."
                        !alerts -> "Sonido desactivado"
                        limit == null -> "Sin aviso hasta confirmar el límite."
                        else -> "Aviso sonoro activo"
                    }, color = Quiet, modifier = Modifier.fillMaxWidth().padding(vertical = 17.dp))
                    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = { if (preview) preview = false else switchFloating() },
                            enabled = preview || current.active, modifier = Modifier.weight(1f).heightIn(min = 48.dp), shape = RoundedCornerShape(5.dp)) {
                            Text(if (preview) "Salir de demo" else if (current.overlayVisible) "Ocultar flotante" else "Flotante")
                        }
                        Button(onClick = {
                            status = null
                            if (current.active) DriveService.stop(context)
                            else if (context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) DriveService.start(context)
                            else locationPermission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                        }, enabled = !preview && !loading, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            shape = RoundedCornerShape(5.dp), colors = ButtonDefaults.buttonColors(containerColor = Control, contentColor = Phosphor)) {
                            Text(if (current.active) "Finalizar" else "Iniciar")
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

@Composable private fun SpeedReadout(value: Int?) {
    Column(Modifier.fillMaxWidth().heightIn(min = 186.dp).background(Bezel, RoundedCornerShape(4.dp)).border(1.dp, Line, RoundedCornerShape(4.dp)).padding(9.dp)) {
        Column(Modifier.fillMaxWidth().background(Panel).padding(horizontal = 12.dp, vertical = 10.dp)) {
            Text("VELOCIDAD", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, color = Quiet)
            val chars = value?.toString() ?: "––"
            Canvas(
                Modifier.fillMaxWidth().heightIn(min = 122.dp).height(174.dp).semantics {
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
        val audio = File(context.filesDir, "chime.audio")
        java.nio.file.Files.move(out.toPath(), audio.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        return Uri.fromFile(audio)
    } finally { out.delete() }
}
