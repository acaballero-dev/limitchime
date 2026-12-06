package dev.acaballero.limitchime

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.location.Location
import android.os.SystemClock
import android.system.Os
import java.io.Closeable
import java.io.File
import java.io.InputStream
import kotlin.math.*

/** Reads only a locally imported pack. Uncertainty is represented by null, never a guess. */
class OfflineLimits(context: Context) : Closeable {
    private val app = context.applicationContext
    private var db: SQLiteDatabase? = null
    private var sourcePath: String? = null
    private var attemptedStamp = -1L
    private var extent: DoubleArray? = null
    var lastStatus: String? = null
        private set
    private var previous: Candidate? = null
    private var previousAt = 0L
    private var previousFix = 0L

    private data class Candidate(val speed: Int?, val distance: Double, val road: Long, val segment: Long)
    /** In-memory only. A nearby parallel way, weak GPS, or a junction cannot extend an online reading. */
    @get:JvmName("getUnambiguousRoad")
    internal var unambiguousRoad: Long? = null
        private set

    @Synchronized
    fun lookup(location: Location): Int? {
        unambiguousRoad = null
        val now = SystemClock.elapsedRealtimeNanos()
        val age = now - location.elapsedRealtimeNanos
        val lat = location.latitude
        val lon = location.longitude
        if (!location.hasAccuracy() || !location.accuracy.isFinite() || location.accuracy !in 0f..18f ||
            age !in 0..4_000_000_000L || !lat.isFinite() || !lon.isFinite() ||
            abs(lat) >= 85 || abs(lon) >= 179.99) return clear("GPS débil o sin señal reciente")
        val source = pack(app)
        val stamp = source.lastModified()
        if (stamp == 0L) {
            db?.close()
            db = null
            attemptedStamp = -1L
            return clear("Sin mapa offline")
        }
        if (attemptedStamp != stamp || sourcePath != source.path) {
            db?.close()
            previous = null
            attemptedStamp = stamp
            sourcePath = source.path
            db = runCatching { open(source) }.getOrNull()
            extent = runCatching { db?.rawQuery(
                "SELECT MIN(x),MAX(x),MIN(y),MAX(y) FROM tiles", null
            )?.use { if (!it.moveToFirst() || it.isNull(0)) null else DoubleArray(4) { i -> it.getDouble(i) } } }.getOrNull()
        }
        val database = db ?: return clear("Mapa offline no disponible")
        extent?.let { bounds ->
            val x = tile(lon)
            val y = tile(lat)
            if (x < bounds[0] - 1 || x > bounds[1] + 1 || y < bounds[2] - 1 || y > bounds[3] + 1)
                return clear("Fuera de la zona cubierta por el mapa")
        }
        val mLat = 111_195.0
        val mLon = mLat * cos(Math.toRadians(lat))
        val radius = max(24.0, location.accuracy.toDouble() + 13.0)
        val bearing = if (location.hasBearing() && location.hasBearingAccuracy() &&
            location.bearingAccuracyDegrees <= 25f && location.hasSpeed() && location.speed >= 3.5f
        ) location.bearing.toDouble().takeIf { it.isFinite() && it >= 0 && it < 360 } else null
        val candidates = ArrayList<Candidate>()
        val bounds = arrayOf(
            tile(lon - radius / mLon).toString(), tile(lon + radius / mLon).toString(),
            tile(lat - radius / mLat).toString(), tile(lat + radius / mLat).toString()
        )
        return try {
            database.rawQuery(
                """SELECT DISTINCT s.id,s.road,s.ax,s.ay,s.bx,s.by,s.f,s.b,s.direction
                   FROM tiles AS t JOIN segments AS s ON s.id=t.segment
                   WHERE t.x BETWEEN ? AND ? AND t.y BETWEEN ? AND ? LIMIT 513""",
                bounds
            ).use { cursor ->
                if (cursor.count >= 513) return clear("Demasiadas vías cercanas")
                while (cursor.moveToNext()) {
                    val ax = (cursor.getDouble(2) - lon) * mLon
                    val ay = (cursor.getDouble(3) - lat) * mLat
                    val bx = (cursor.getDouble(4) - lon) * mLon
                    val by = (cursor.getDouble(5) - lat) * mLat
                    val dx = bx - ax
                    val dy = by - ay
                    val lengthSquared = dx * dx + dy * dy
                    if (!lengthSquared.isFinite() || lengthSquared < 0.25) continue
                    val t = (-(ax * dx + ay * dy) / lengthSquared).coerceIn(0.0, 1.0)
                    val distance = hypot(ax + t * dx, ay + t * dy)
                    if (distance > radius) continue
                    val f = if (cursor.isNull(6)) null else cursor.getInt(6).takeIf { it in 1..160 }
                    val b = if (cursor.isNull(7)) null else cursor.getInt(7).takeIf { it in 1..160 }
                    val direction = cursor.getInt(8)
                    val fBearing = ((Math.toDegrees(atan2(dx, dy)) + 360) % 360)
                    val fError = bearing?.let { delta(it, fBearing) }
                    val bError = bearing?.let { delta(it, (fBearing + 180) % 360) }
                    val speed = when {
                        fError == null || bError == null -> when (direction) {
                            1 -> f
                            -1 -> b
                            else -> f.takeIf { f == b }
                        }
                        // A heading pointing away from this segment is useful evidence only
                        // when captured by GPS while moving. Never guess based on a compass.
                        direction != -1 && fError <= 43 -> f
                        direction != 1 && bError <= 43 -> b
                        else -> continue
                    }
                    candidates.add(Candidate(speed, distance, cursor.getLong(1), cursor.getLong(0)))
                }
            }
            val winner = candidates.minByOrNull { it.distance } ?: return clear("No hay una vía fiable cerca")
            if (winner.distance > max(8.0, location.accuracy * 0.9 + 3.0))
                return clear("No hay una vía fiable cerca")
            if (candidates.any { it.distance <= winner.distance + max(7.0, location.accuracy * 0.9) &&
                    it.speed != winner.speed }) return clear("Vías cercanas con límites distintos o desconocidos")
            if (bearing != null && location.accuracy <= 10f && winner.distance <= 8.0 &&
                candidates.none { it.segment != winner.segment && it.distance <= winner.distance + 8.0 }) {
                // Use the OSM way id, not the id of this one vertex-to-vertex
                // geometry piece. A single road is normally split into many
                // pieces, and treating each piece as a new road expires TomTom
                // readings at every OSM node.
                unambiguousRoad = winner.road
            }
            if (winner.speed == null) return clear("La vía no tiene un límite confirmado en el mapa")
            val old = previous
            val continuity = location.elapsedRealtimeNanos > previousFix && now - previousAt <= 5_000_000_000L && old != null && old.road == winner.road && old.speed == winner.speed
            previous = winner
            previousAt = now
            previousFix = location.elapsedRealtimeNanos
            // Two fixes agree before restoring or switching to a known limit.
            lastStatus = if (continuity) null else "Confirmando la vía…"
            if (continuity) winner.speed else null
        } catch (_: RuntimeException) {
            clear("No se pudo consultar el mapa")
        }
    }

    private fun clear(status: String? = null): Int? {
        lastStatus = status
        previous = null
        previousAt = 0L
        previousFix = 0L
        return null
    }

    @Synchronized
    override fun close() {
        db?.close()
        db = null
        attemptedStamp = -1L
        clear()
    }

    companion object {
        private const val KIND = 1279479629 // "LCOM"
        private const val VERSION = 1
        private const val MAX_BYTES = 512L * 1024 * 1024
        private const val TILE_SIZE = 0.002

        private fun delta(a: Double, b: Double): Double = abs((a - b + 540) % 360 - 180)
        private fun tile(value: Double): Int = floor(value / TILE_SIZE).toInt()
        private const val BUNDLED_ASSET = "limitchime-offline.sqlite"
        private fun imported(context: Context) = File(context.noBackupFilesDir, "limitchime-map.sqlite")
        private fun bundled(context: Context) = File(context.noBackupFilesDir, "limitchime-bundled-v3.sqlite")
        private fun pack(context: Context) = imported(context).takeIf { it.isFile } ?: bundled(context)
        fun isInstalled(context: Context): Boolean = pack(context).isFile
        fun isUsingBundled(context: Context): Boolean = !imported(context).isFile && bundled(context).isFile

        /** The build may include a default map; manual imports always take precedence. */
        fun prepareBundled(context: Context) {
            val dst = bundled(context)
            if (dst.isFile || imported(context).isFile || BUNDLED_ASSET !in context.assets.list("").orEmpty()) return
            context.assets.open(BUNDLED_ASSET).use { installTo(dst, it) }
        }

        private fun open(path: File): SQLiteDatabase =
            SQLiteDatabase.openDatabase(path.path, null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)

        /** Synchronously validate and atomically replace an offline pack; call from an IO thread. */
        fun install(context: Context, input: InputStream) = installTo(imported(context), input)

        private fun installTo(dst: File, input: InputStream) {
            val tmp = File.createTempFile("offline-", ".sqlite", dst.parentFile)
            try {
                tmp.outputStream().use { out ->
                    val bytes = ByteArray(64 * 1024)
                    var size = 0L
                    while (true) {
                        val count = input.read(bytes)
                        if (count < 0) break
                        size += count
                        require(size <= MAX_BYTES) { "El mapa supera 512 MB." }
                        out.write(bytes, 0, count)
                    }
                    out.fd.sync()
                }
                open(tmp).use { db ->
                    fun pragma(name: String): Int = db.rawQuery("PRAGMA $name", null).use {
                        check(it.moveToFirst())
                        it.getInt(0)
                    }
                    require(pragma("application_id") == KIND && pragma("user_version") == VERSION) {
                        "Formato de mapa no compatible."
                    }
                    val tables = mutableSetOf<String>()
                    db.rawQuery("SELECT name,type,sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%'", null).use {
                        while (it.moveToNext()) when {
                            it.getString(1) == "table" &&
                                it.getString(0) in setOf("segments", "tiles") &&
                                !it.getString(2).contains("VIRTUAL", ignoreCase = true) -> tables.add(it.getString(0))
                            it.getString(1) == "index" && it.getString(0) == "tiles_by_position" -> Unit
                            else -> throw IllegalArgumentException("Tablas de mapa inesperadas.")
                        }
                    }
                    require(tables.size == 2) { "El mapa no contiene segmentos e índice." }
                    require(db.rawQuery("PRAGMA quick_check(1)", null).use { it.moveToFirst() && it.getString(0) == "ok" }) {
                        "El mapa está dañado."
                    }
                    db.rawQuery(
                        "SELECT s.id,s.road,s.ax,s.ay,s.bx,s.by,s.f,s.b,s.direction FROM tiles t " +
                            "JOIN segments s ON s.id=t.segment WHERE t.x IS NOT NULL AND t.y IS NOT NULL LIMIT 1", null
                    ).use { require(it.moveToFirst()) { "El mapa no tiene vías utilizables." } }
                }
                // POSIX rename is atomic within this app-private directory.
                Os.rename(tmp.absolutePath, dst.absolutePath)
            } finally {
                tmp.delete()
            }
        }
    }
}
