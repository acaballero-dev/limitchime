package dev.acaballero.limitchime

import android.content.Context
import android.content.SharedPreferences
import android.location.Location
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.net.URL
import java.net.URLEncoder
import java.util.ArrayDeque
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import kotlin.math.*

internal enum class TomTomStatus(val label: String) {
    OFF("TomTom desactivado"), WAITING("TomTom · esperando GPS fiable"), LOOKING("TomTom · consultando"),
    OK("TomTom"), NO_MATCH("TomTom · límite sin confirmar"), NO_KEY("TomTom · guarda una clave válida"),
    AUTH("TomTom · clave o permisos de Snap to Roads no válidos"), RATE_WAIT("TomTom · consulta aplazada"),
    QUOTA("TomTom · cuota del proveedor agotada"), BUDGET("TomTom · tope local de consultas alcanzado"),
    NETWORK("TomTom · sin conexión o servicio no disponible"), INVALID("TomTom · respuesta no válida"),
}
internal data class TomTomReading(
    val limit: Int?, val status: TomTomStatus, val expiresAtMs: Long? = null,
    val confirmedSpeedsKmh: List<Int?> = emptyList(),
)
internal data class TomFix @JvmOverloads constructor(
    val lon: Double, val lat: Double, val heading: Double, val atMs: Long = 0,
    val road: Long? = null, val speedKmh: Int? = null,
)
internal data class TomReply(val status: TomTomStatus, val json: JSONObject? = null)

internal object TomTomWire {
    private const val FIELDS = "{projectedPoints{geometry{type,coordinates},properties{routeIndex,snapResult}}," +
        "route{properties{elementType,privateRoad,confidence,speedLimits{value,unit,type}}}}"
    private const val MAX_REPLY = 128 * 1024
    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8")
    fun endpoint(key: String) = URL("https://api.tomtom.com/snapToRoads/1?key=" + encode(key) +
        "&fields=" + encode(FIELDS) + "&vehicleType=PassengerCar&measurementSystem=auto&offroadMargin=20")

    fun body(points: List<TomFix>): String = JSONObject().put("points", JSONArray().apply {
        for (p in points) put(JSONObject().put("type", "Feature")
            .put("geometry", JSONObject().put("type", "Point")
                .put("coordinates", JSONArray().put(p.lon).put(p.lat)))
            .put("properties", JSONObject().put("heading", p.heading)))
    }).toString()

    fun httpStatus(status: Int) = when (status) {
        200 -> TomTomStatus.OK
        401, 403 -> TomTomStatus.AUTH
        429 -> TomTomStatus.QUOTA
        in 500..599 -> TomTomStatus.NETWORK
        else -> TomTomStatus.INVALID
    }

    /** The key is a documented query argument; all GPS samples are only in the POST body. */
    fun request(
        key: String, points: List<TomFix>, register: (HttpsURLConnection) -> Boolean = { true },
        allowed: () -> Boolean = { true },
    ): TomReply {
        if (!TomTomPrefs.isValidKey(key)) return TomReply(TomTomStatus.NO_KEY)
        var connection: HttpsURLConnection? = null
        return try {
            val c = endpoint(key).openConnection() as HttpsURLConnection
            connection = c
            c.requestMethod = "POST"
            c.connectTimeout = 2_500
            c.readTimeout = 2_500
            c.instanceFollowRedirects = false
            c.useCaches = false
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("Cache-Control", "no-store")
            val payload = body(points).toByteArray(Charsets.UTF_8)
            c.setFixedLengthStreamingMode(payload.size)
            if (!register(c) || !allowed()) return TomReply(TomTomStatus.OFF)
            c.outputStream.use { if (!allowed()) return TomReply(TomTomStatus.OFF) else it.write(payload) }
            val status = httpStatus(c.responseCode)
            if (status != TomTomStatus.OK) return TomReply(status)
            val bytes = ByteArrayOutputStream()
            c.inputStream.use { content ->
                val buffer = ByteArray(4096)
                var n = content.read(buffer)
                while (n >= 0) {
                    if (bytes.size() + n > MAX_REPLY || !allowed()) return TomReply(TomTomStatus.INVALID)
                    bytes.write(buffer, 0, n)
                    n = content.read(buffer)
                }
            }
            val json = runCatching { JSONObject(bytes.toString("UTF-8")) }.getOrNull()
                ?: return TomReply(TomTomStatus.INVALID)
            TomReply(TomTomStatus.OK, json)
        } catch (_: Exception) {
            // HTTP exception messages may contain URL/key. Keep only a fixed status.
            TomReply(TomTomStatus.NETWORK)
        } finally {
            connection?.disconnect()
        }
    }

    fun distance(aLon: Double, aLat: Double, bLon: Double, bLat: Double): Double =
        111_195 * hypot((aLon - bLon) * cos(Math.toRadians((aLat + bLat) / 2)), aLat - bLat)
    fun headingGap(a: Double, b: Double): Double = abs((a-b+540) % 360 - 180)
    private fun validCoordinates(lon: Double, lat: Double) = lon.isFinite() && lat.isFinite() &&
        lon in -180.0..180.0 && lat in -90.0..90.0

    /** This uses the documented routeIndex, never the first speed limit returned. */
    fun confirmedLimit(json: JSONObject, input: List<TomFix>): Int? {
        val points = json.optJSONArray("projectedPoints") ?: return null
        val route = json.optJSONArray("route") ?: return null
        if (input.size < 3 || input.size != points.length() || route.length() !in 1..512) return null
        val indices = ArrayList<Int>(input.size)
        for (i in input.indices) {
            val point = points.optJSONObject(i) ?: return null
            val props = point.optJSONObject("properties") ?: return null
            if (props.optString("snapResult") != "Matched") return null
            val index = (props.opt("routeIndex") as? Number)?.toDouble() ?: return null
            if (index !in 0.0..(route.length()-1).toDouble() || index != index.toInt().toDouble() ||
                (indices.isNotEmpty() && index.toInt() < indices.last())) return null
            val geom = point.optJSONObject("geometry") ?: return null
            if (geom.optString("type") != "Point") return null
            val coords = geom.optJSONArray("coordinates") ?: return null
            val lon = (coords.opt(0) as? Number)?.toDouble() ?: return null
            val lat = (coords.opt(1) as? Number)?.toDouble() ?: return null
            if (!validCoordinates(lon,lat) || distance(lon,lat,input[i].lon,input[i].lat) > 14.0) return null
            indices.add(index.toInt())
        }
        // If a junction / suspected transition passes several different limits, abstain.
        var result: Int? = null
        for (idx in indices.first()..indices.last()) {
            val props = route.optJSONObject(idx)?.optJSONObject("properties") ?: return null
            val confidence = (props.opt("confidence") as? Number)?.toDouble() ?: return null
            if (confidence !in 0.8..1.0 || props.optString("elementType") != "Road" ||
                props.opt("privateRoad") != false) return null
            val speed = props.optJSONObject("speedLimits") ?: return null
            if (speed.optString("type") != "Maximum" || speed.optString("unit") != "kmph") return null
            val value = (speed.opt("value") as? Number)?.toDouble() ?: return null
            if (value !in 1.0..160.0 || value != value.toInt().toDouble()) return null
            if (result != null && result != value.toInt()) return null
            result = value.toInt()
        }
        return result
    }
}

/**
 * A matched result remains usable near its anchor. Outside that small radius it may
 * last until the next refresh only on the same unique, short OSM map segment.
 * Any turn, ambiguous map match, or change of segment invalidates that extension.
 */
internal data class OnlineLimitWindow @JvmOverloads constructor(
    val speed: Int, val anchor: TomFix, val confirmedSpeedsKmh: List<Int?> = emptyList(),
) {
    fun expiresAt(fix: TomFix, nowMs: Long): Long? {
        val age = nowMs - anchor.atMs
        if (age < 0 || TomTomWire.headingGap(fix.heading, anchor.heading) > 20) return null
        val distance = TomTomWire.distance(fix.lon, fix.lat, anchor.lon, anchor.lat)
        if ((anchor.road != null || fix.road != null) && anchor.road != fix.road) return null
        if (distance <= 23 && age < 5_000) return anchor.atMs + 5_000
        return (anchor.atMs + 13_500).takeIf {
            anchor.road != null && anchor.road == fix.road &&
                age < 13_500 && distance <= 125 && TomTomWire.headingGap(fix.heading, anchor.heading) <= 14
        }
    }

    /** Predict when moving away from this anchor will invalidate the current result. */
    fun remainingForRefresh(fix: TomFix, nowMs: Long, speedMps: Double): Long? {
        if (expiresAt(fix, nowMs) == null || !speedMps.isFinite() || speedMps <= 0.0) return null
        val extended = anchor.road != null && anchor.road == fix.road &&
            TomTomWire.headingGap(fix.heading, anchor.heading) <= 14
        val distance = TomTomWire.distance(fix.lon, fix.lat, anchor.lon, anchor.lat)
        val rangeLeft = (if (extended) 125.0 else 23.0) - distance
        val timeLeft = anchor.atMs + (if (extended) 13_500L else 5_000L) - nowMs
        return minOf(timeLeft, (rangeLeft.coerceAtLeast(0.0) / speedMps * 1_000.0).toLong())
    }
}

internal object TomTomRefresh {
    private const val FALLBACK_INTERVAL_MS = 12_000L
    private const val RESPONSE_HEADROOM_MS = 2_700L
    fun due(lastQuery: Long?, nowMs: Long, confirmed: OnlineLimitWindow?, fix: TomFix, speedMps: Double): Boolean {
        val elapsed = lastQuery?.let { nowMs - it } ?: return true
        if (elapsed < TomTomPrefs.MIN_INTERVAL_MS) return false
        if (elapsed >= FALLBACK_INTERVAL_MS) return true
        val remaining = confirmed?.remainingForRefresh(fix, nowMs, speedMps) ?: return false
        return remaining <= RESPONSE_HEADROOM_MS
    }
}

internal class TomTomProvider(context: Context) : Closeable {
    private val appContext = context.applicationContext
    private val config = TomTomPrefs(appContext)
    private val samples = ArrayDeque<TomFix>(4)
    private val executor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "limitchime-tomtom").apply { isDaemon = true }
    }
    private var generation = 0L
    private var closed = false
    private var pending = false
    private var activeConnection: HttpsURLConnection? = null
    private var status = TomTomStatus.WAITING
    private var lastQueryMs: Long? = null
    private var freshConfirmedSpeeds: List<Int?> = emptyList()
    private var pauseMs = 0L
    private var recent: OnlineLimitWindow? = null

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == TomTomPrefs.ENABLED || key == "ciphertext") {
            synchronized(this) {
                pauseMs = 0
                clear()
            }
        }
    }
    init { config.preferences.registerOnSharedPreferenceChangeListener(prefListener) }

    @Synchronized
    fun lookup(location: Location, unambiguousRoad: Long? = null): TomTomReading {
        if (closed || !config.enabled) {
            clear()
            return TomTomReading(null, TomTomStatus.OFF)
        }
        val now = SystemClock.elapsedRealtime()
        val at = location.elapsedRealtimeNanos / 1_000_000L
        if (!location.hasAccuracy() || location.accuracy !in 0.1f..15f ||
            !location.hasBearing() || location.bearing !in 0f..<360f || !location.hasBearingAccuracy() ||
            location.bearingAccuracyDegrees !in 0f..30f || !location.hasSpeed() ||
            location.speed !in 2.5f..65f || now - at !in 0..4_000L ||
            location.latitude !in -85.0..85.0 || location.longitude !in -179.9..179.9) {
            clear()
            return TomTomReading(null, TomTomStatus.WAITING)
        }
        val speedIsReliable = !location.hasSpeedAccuracy() || location.speedAccuracyMetersPerSecond in 0f..3f
        val speedKmh = (location.speed * 3.6f).takeIf { speedIsReliable && it.isFinite() && it <= 400f }?.roundToInt()
        val p = TomFix(location.longitude, location.latitude, location.bearing.toDouble(), at, unambiguousRoad, speedKmh)
        val old = samples.peekLast()
        if (old != null && (at - old.atMs > 6_000 || TomTomWire.headingGap(p.heading, old.heading) > 36 ||
            TomTomWire.distance(p.lon,p.lat,old.lon,old.lat) > 105 ||
            (old.road != p.road && (old.road != null || p.road != null)))) clear()
        val previous = samples.peekLast()
        if (previous == null || at > previous.atMs &&
            TomTomWire.distance(p.lon,p.lat,previous.lon,previous.lat) >= 5) {
            samples.addLast(p)
            while (samples.size > 3 || (samples.peekFirst()?.let { at-it.atMs > 12_000 } == true)) samples.removeFirst()
        }
        val known = recent
        val expiresAt = known?.expiresAt(p, now)
        val value = known?.speed.takeIf { expiresAt != null }
        if (value == null) recent = null
        if (!pending && now >= pauseMs && samples.size == 3 &&
            samples.peekLast()?.atMs == at && (samples.peekFirst()?.let { at-it.atMs } ?: 0L) >= 1_600 &&
            TomTomRefresh.due(lastQueryMs, now, recent, p, location.speed.toDouble())) {
            pending = true
            val ticket = generation
            val input = samples.toList()
            lastQueryMs = now
            DiagnosticLog.record(appContext, "tomtom.request_queued points=${input.size}")
            executor.execute { submit(ticket, input) }
        }
        val ui = when {
            value != null -> TomTomStatus.OK
            pending -> TomTomStatus.LOOKING
            status == TomTomStatus.OK -> TomTomStatus.NO_MATCH
            else -> status
        }
        val confirmedSpeeds = if (value != null) freshConfirmedSpeeds.also { freshConfirmedSpeeds = emptyList() }
            else emptyList()
        if (value == null) freshConfirmedSpeeds = emptyList()
        return TomTomReading(value, ui, expiresAt, confirmedSpeeds)
    }

    private fun submit(ticket: Long, input: List<TomFix>) {
        fun valid() = synchronized(this) { !closed && generation == ticket && config.enabled }
        if (!valid()) return
        val requestStartedAt = SystemClock.elapsedRealtime()
        DiagnosticLog.record(appContext, "tomtom.request_started points=${input.size}")
        val key = config.readKey()
        val reply = if (key == null) TomReply(TomTomStatus.NO_KEY) else {
            val throttle = config.claimRequest()
            if (throttle != null) TomReply(throttle)
            else TomTomWire.request(key, input, register = { c ->
                synchronized(this) {
                    if (!valid()) false else { activeConnection = c; true }
                }
            }, allowed = ::valid)
        }
        val limit = reply.json?.let { TomTomWire.confirmedLimit(it,input) }
        synchronized(this) {
            if (!valid()) return
            activeConnection = null
            pending = false
            val now = SystemClock.elapsedRealtime()
            status = if (reply.status == TomTomStatus.OK && limit == null) TomTomStatus.NO_MATCH else reply.status
            pauseMs = when (status) {
                TomTomStatus.AUTH, TomTomStatus.NO_KEY -> Long.MAX_VALUE // reset by key/consent change
                TomTomStatus.QUOTA, TomTomStatus.BUDGET -> now + 30 * 60_000
                TomTomStatus.NETWORK, TomTomStatus.INVALID -> now + 60_000
                else -> 0
            }
            val latest = samples.peekLast()
            val anchor = input.last()
            if (limit != null && latest != null && now - anchor.atMs in 0..5_000) {
                val match = OnlineLimitWindow(limit, anchor, input.map { it.speedKmh })
                if (match.expiresAt(latest, now) != null) {
                    recent = match
                    freshConfirmedSpeeds = match.confirmedSpeedsKmh
                }
            } else if (status == TomTomStatus.NO_MATCH) {
                recent = null
                freshConfirmedSpeeds = emptyList()
            }
            DiagnosticLog.record(appContext,
                "tomtom.response status=$status matched=${limit != null} duration_ms=${now - requestStartedAt}" +
                    " evidence_samples=${if (limit != null) input.count { it.speedKmh != null } else 0}" +
                    " reading_retained=${recent != null}")
        }
    }

    @Synchronized
    fun clear() {
        if (samples.isEmpty() && !pending && recent == null) return
        generation++
        activeConnection?.disconnect()
        activeConnection = null
        samples.clear()
        recent = null
        freshConfirmedSpeeds = emptyList()
        pending = false
    }

    @Synchronized
    override fun close() {
        closed = true
        clear()
        config.preferences.unregisterOnSharedPreferenceChangeListener(prefListener)
        executor.shutdownNow()
    }

    companion object {
        /** Explicit settings action. Sends only the two public points in TomTom documentation. */
        fun testConnection(context: Context, candidateKey: String? = null): TomTomStatus {
            val prefs = TomTomPrefs(context)
            val key = candidateKey?.trim()?.takeIf(String::isNotEmpty) ?: prefs.readKey()
                ?: return TomTomStatus.NO_KEY
            if (!TomTomPrefs.isValidKey(key)) return TomTomStatus.NO_KEY
            prefs.claimRequest()?.let { return it }
            val sample = listOf(TomFix(4.6104919036936565,52.37576529649988,0.0),
                TomFix(4.614096792595859,52.38341473290629,0.0))
            return TomTomWire.request(key,sample).status
        }
    }
}
