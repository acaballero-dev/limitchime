package dev.acaballero.limitchime

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

data class DriveState(
    val active: Boolean = false,
    val speedKmh: Int? = null,
    val limitKmh: Int? = null,
    val overlayVisible: Boolean = false,
    val overlayEditing: Boolean = false,
    val message: String? = null,
    val limitStatus: String? = null,
    val personalCapKmh: Int? = null,
)

class DriveService : Service() {
    companion object {
        const val PREFS = "limitchime_preferences"
        const val KEY_SOUND_URI = "alert_sound_uri"
        const val KEY_SOUND_ENABLED = "alert_sound_enabled"
        const val KEY_ALERT_MARGIN = "alert_margin_kmh"
        const val KEY_ALERT_REPEAT = "alert_repeat"
        const val KEY_PERSONAL_CAP_ENABLED = "personal_cap_enabled"
        const val KEY_PERSONAL_CAP_KMH = "personal_cap_kmh"
        const val DEFAULT_ALERT_MARGIN = AlertGate.DEFAULT_MARGIN
        const val MAX_ALERT_MARGIN = AlertGate.MAX_MARGIN
        const val ALERT_REPEAT_SECONDS = AlertGate.REPEAT_SECONDS
        private var soundPreview: SoundCue? = null

        /** Explicit settings action, independent from the sound enabled switch. Call on main. */
        fun previewSound(context: Context, personal: Boolean = false): Boolean {
            if (state.value.active) return false
            val app = context.applicationContext
            val source = app.getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_SOUND_URI, null)
            val player = soundPreview ?: SoundCue(app).also { soundPreview = it }
            return if (personal) player.playPersonal { !state.value.active }
                else player.play(source) { !state.value.active }
        }

        fun stopSoundPreview() {
            soundPreview?.stop()
            soundPreview = null
        }
        private const val START = "dev.acaballero.limitchime.START"
        private const val STOP = "dev.acaballero.limitchime.STOP"
        private const val OVERLAY = "dev.acaballero.limitchime.OVERLAY"
        private const val EDIT = "dev.acaballero.limitchime.EDIT"
        private const val CHANNEL = "drive"
        private const val NOTICE = 17
        private const val STALE_MS = 6_000L
        private val mutable = MutableStateFlow(DriveState())
        val state = mutable.asStateFlow()
        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, DriveService::class.java).setAction(START)) }
                .onFailure { mutable.value = DriveState(message = "No se pudo iniciar el trayecto.") }
        }
        fun stop(context: Context) { context.stopService(Intent(context, DriveService::class.java)) }
        fun setOverlay(context: Context, visible: Boolean) {
            if (state.value.active) context.startService(Intent(context, DriveService::class.java).setAction(OVERLAY).putExtra("visible", visible))
        }
        fun editOverlay(context: Context) {
            if (state.value.active) context.startService(Intent(context, DriveService::class.java).setAction(EDIT))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val locations by lazy { getSystemService(LocationManager::class.java) }
    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    private lateinit var worker: HandlerThread
    private var limits: OfflineLimits? = null // worker thread only
    private var running = false // main thread only
    private var terminationMessage: String? = null
    private var overlay: OverlayController? = null
    private val alertGate = AlertGate()
    private var previousTarget: AlertTarget? = null
    private val alertSound by lazy { SoundCue(applicationContext) }
    private val alertPrefs = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_SOUND_ENABLED || key == KEY_SOUND_URI || key == KEY_ALERT_MARGIN ||
            key == KEY_PERSONAL_CAP_ENABLED || key == KEY_PERSONAL_CAP_KMH) alertSound.stop()
    }
    private val stale = Runnable { clearReading("Buscando señal GPS…") }

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val age = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
            if (age < 0 || age > STALE_MS * 1_000_000L) {
                main.post { if (running) clearReading("Buscando señal GPS…") }
                return
            }
            val speed = if (location.hasSpeed() && location.speed.isFinite() && location.speed >= 0f &&
                (!location.hasSpeedAccuracy() || location.speedAccuracyMetersPerSecond in 0f..3f)) {
                (location.speed * 3.6f).takeIf { it <= 400f }?.roundToInt()
            } else null
            // Pass weak fixes through so they immediately clear matcher continuity.
            val matcher = limits
            val (limit, limitStatus) = if (matcher == null) null to "Mapa offline no disponible"
            else runCatching {
                val known = matcher.lookup(location)
                known to if (known == null) matcher.lastStatus else null
            }.getOrElse { null to "Mapa offline no disponible" }
            main.post {
                if (!running) return@post
                val remaining = STALE_MS - (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000L
                if (remaining <= 0) { clearReading("Buscando señal GPS…"); return@post }
                main.removeCallbacks(stale)
                main.postDelayed(stale, remaining)
                display(mutable.value.copy(speedKmh = speed, limitKmh = limit, limitStatus = limitStatus,
                    personalCapKmh = if (limit == null && speed != null && prefs.getBoolean(KEY_SOUND_ENABLED, true))
                        currentPersonalCap() else null,
                    message = if (speed == null) "Velocidad GPS sin confirmar" else null))
                if (speed != null && speed > 3 && mutable.value.overlayEditing) window(true, false)
                evaluateSound(speed, limit)
            }
        }
        override fun onProviderEnabled(provider: String) { main.post { if (running) clearReading("Buscando señal GPS…") } }
        override fun onProviderDisabled(provider: String) { main.post { if (running) clearReading("Activa la ubicación del teléfono") } }
        @Deprecated("Legacy API")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> if (!running) begin()
            STOP -> stopSelf()
            OVERLAY -> if (running) window(intent.getBooleanExtra("visible", false), false)
            EDIT -> if (running) {
                val current = mutable.value
                if (current.overlayEditing || (current.speedKmh ?: 0) <= 3) window(true, !current.overlayEditing)
                else display(current.copy(message = "Detén el vehículo para colocar el flotante."))
            }
            else -> if (!running) stopSelf()
        }
        return START_NOT_STICKY
    }
    private fun begin() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            fail("Concede ubicación precisa para iniciar el trayecto."); return
        }
        try {
            stopSoundPreview()
            val notice = notification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(NOTICE, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            else startForeground(NOTICE, notice)
            worker = HandlerThread("limitchime-gps").apply { start() }
            Handler(worker.looper).post { limits = runCatching { OfflineLimits(applicationContext) }.getOrNull() }
            locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, listener, worker.looper)
            running = true
            prefs.registerOnSharedPreferenceChangeListener(alertPrefs)
            val hasGps = locations.isProviderEnabled(LocationManager.GPS_PROVIDER)
            display(DriveState(active = true, message = if (hasGps) "Buscando señal GPS…" else "Activa la ubicación del teléfono"))
        } catch (_: RuntimeException) { fail("No se pudo iniciar la ubicación GPS.") }
    }
    private fun fail(message: String) { terminationMessage = message; mutable.value = DriveState(message = message); stopSelf() }
    private fun display(value: DriveState) { mutable.value = value; overlay?.render(value) }
    private fun clearReading(message: String) {
        main.removeCallbacks(stale)
        display(mutable.value.copy(speedKmh = null, limitKmh = null, limitStatus = null, personalCapKmh = null, message = message))
        evaluateSound(null, null)
    }
    private fun window(show: Boolean, edit: Boolean) {
        if (!show) {
            overlay?.close(); overlay = null
            display(mutable.value.copy(overlayVisible = false, overlayEditing = false)); return
        }
        val controller = overlay ?: runCatching { OverlayController(this) { window(true, false) } }.getOrNull()
        val success = controller?.show(edit) == true
        if (success) overlay = controller else { controller?.close(); overlay = null }
        display(mutable.value.copy(overlayVisible = success, overlayEditing = success && edit,
            message = if (!success) "No se pudo mostrar el flotante. Comprueba el permiso." else mutable.value.message))
    }
    private fun currentPersonalCap(): Int? =
        if (prefs.getBoolean(KEY_PERSONAL_CAP_ENABLED, false)) prefs.getInt(KEY_PERSONAL_CAP_KMH,
            AlertTarget.DEFAULT_PERSONAL).coerceIn(AlertTarget.MIN_PERSONAL, AlertTarget.MAX_PERSONAL) else null

    private fun evaluateSound(speed: Int?, limit: Int?) {
        val target = AlertTarget.pick(limit, currentPersonalCap())
        val now = SystemClock.elapsedRealtime()
        if (previousTarget != target) {
            alertGate.decide(null, null, 0, false, false, now)
            alertSound.stop()
            previousTarget = target
        }
        val margin = if (target?.isPersonal == true) 0 else currentMargin()
        when (alertGate.decide(speed, target?.speedKmh, margin, prefs.getBoolean(KEY_ALERT_REPEAT, false),
            prefs.getBoolean(KEY_SOUND_ENABLED, true), now)) {
            AlertGate.Decision.SILENCE -> alertSound.stop()
            AlertGate.Decision.NONE -> Unit
            AlertGate.Decision.CHIME -> if (target?.isPersonal == true) alertSound.playPersonal { alertValid(target) }
                else alertSound.play(prefs.getString(KEY_SOUND_URI, null)) { alertValid(target) }
        }
    }
    private fun currentMargin() = prefs.getInt(KEY_ALERT_MARGIN, DEFAULT_ALERT_MARGIN)
    private fun alertValid(target: AlertTarget?): Boolean {
        val reading = state.value
        return target != null && running && prefs.getBoolean(KEY_SOUND_ENABLED, true) &&
            AlertTarget.pick(reading.limitKmh, currentPersonalCap()) == target &&
            reading.speedKmh != null && reading.speedKmh >=
                AlertGate.threshold(target.speedKmh, if (target.isPersonal) 0 else currentMargin())
    }
    @Suppress("DEPRECATION")
    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Trayecto activo", NotificationManager.IMPORTANCE_LOW))
        val click = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val end = PendingIntent.getService(this, 2, Intent(this, DriveService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_limitchime)
            .setContentTitle("LimitChime").setContentText("Trayecto activo · ubicación GPS")
            .setContentIntent(click).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Finalizar", end).build()).build()
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig); overlay?.reposition()
    }
    override fun onDestroy() {
        running = false
        main.removeCallbacksAndMessages(null)
        runCatching { locations.removeUpdates(listener) }
        if (::worker.isInitialized) Handler(worker.looper).post { runCatching { limits?.close() }; worker.quitSafely() }
        overlay?.close(); overlay = null
        prefs.unregisterOnSharedPreferenceChangeListener(alertPrefs)
        alertSound.stop()
        mutable.value = DriveState(message = terminationMessage)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}

/** Main-thread player shared by on-road alerts and the settings preview. */
private class SoundCue(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var tone: ToneGenerator? = null
    private val release = Runnable { stop() }

    fun stop() {
        main.removeCallbacks(release)
        val oldPlayer = player
        val oldTone = tone
        player = null
        tone = null
        oldPlayer?.let { runCatching { it.release() } }
        oldTone?.let { runCatching { it.release() } }
    }

    fun play(source: String?, allowed: () -> Boolean): Boolean {
        stop()
        if (!allowed()) return false
        if (source.isNullOrBlank()) return beep()
        return try {
            val fresh = MediaPlayer().also { player = it }
            fresh.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            fresh.setDataSource(context, Uri.parse(source))
            fresh.setOnPreparedListener {
                if (player === fresh) {
                    if (allowed()) {
                        runCatching { fresh.start() }.onFailure { stop(); beep() }
                    } else stop()
                }
            }
            fresh.setOnCompletionListener { if (player === fresh) stop() }
            fresh.setOnErrorListener { _, _, _ ->
                if (player === fresh) {
                    stop()
                    if (allowed()) beep()
                }
                true
            }
            fresh.prepareAsync()
            main.postDelayed(release, 3_000L)
            true
        } catch (_: Exception) {
            stop()
            allowed() && beep()
        }
    }

    fun playPersonal(allowed: () -> Boolean): Boolean {
        stop()
        return allowed() && beep(ToneGenerator.TONE_PROP_BEEP, 160)
    }

    private fun beep(kind: Int = ToneGenerator.TONE_PROP_BEEP2, duration: Int = 345): Boolean {
        val buzzer = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 55) }.getOrNull() ?: return false
        tone = buzzer
        val started = runCatching { buzzer.startTone(kind, duration) }.getOrDefault(false)
        if (started) main.postDelayed(release, 500L) else stop()
        return started
    }
}
