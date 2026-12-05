package dev.acaballero.limitchime

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneOffset
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class TomTomPrefs(context: Context) {
    val preferences = context.applicationContext.getSharedPreferences("tomtom_local", Context.MODE_PRIVATE)
    val hasKey: Boolean get() = preferences.contains("ciphertext")
    val enabled: Boolean get() = hasKey && preferences.getBoolean(ENABLED, false)
    fun toggle(value: Boolean) { preferences.edit().putBoolean(ENABLED, value && hasKey).apply() }
    fun save(value: String): Boolean {
        val refined = value.trim()
        if (!isValidKey(refined)) return false
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val key = existingKey() ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true).build())
            }.generateKey()
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val blob = Base64.encodeToString(cipher.iv + cipher.doFinal(refined.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
            preferences.edit().putString("ciphertext", blob).putBoolean(ENABLED, false).commit()
        }.getOrDefault(false)
    }
    fun forget() {
        preferences.edit().remove("ciphertext").putBoolean(ENABLED, false).apply()
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
    }
    fun readKey(): String? = runCatching {
        val encoded = preferences.getString("ciphertext", null) ?: return null
        val blob = Base64.decode(encoded, Base64.NO_WRAP)
        if (blob.size < 29) return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, existingKey() ?: return null, GCMParameterSpec(128, blob.copyOfRange(0, 12)))
        cipher.doFinal(blob.copyOfRange(12, blob.size)).toString(Charsets.UTF_8).takeIf(::isValidKey)
    }.getOrNull()
    private fun existingKey(): SecretKey? = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        .getKey(ALIAS, null) as? SecretKey

    // Persist only quota counters, not a road ID, a GPS sample, or any location data.
    fun claimRequest(): TomTomStatus? = synchronized(TomTomPrefs::class.java) {
        val date = LocalDate.now(ZoneOffset.UTC)
        val day = date.toString()
        val month = YearMonth.from(date).toString()
        val now = System.currentTimeMillis()
        val count = if (preferences.getString("day", null) == day) preferences.getInt("calls", 0) else 0
        val monthly = if (preferences.getString("month", null) == month) preferences.getInt("month_calls", 0) else 0
        val last = preferences.getLong("last_ms", 0L)
        when {
            count >= DAILY_CAP || monthly >= MONTHLY_CAP -> TomTomStatus.BUDGET
            now - last in 0 until MIN_INTERVAL_MS -> TomTomStatus.RATE_WAIT
            !preferences.edit().putString("day", day).putInt("calls", count + 1)
                .putString("month", month).putInt("month_calls", monthly + 1)
                .putLong("last_ms", now).commit() -> TomTomStatus.NETWORK
            else -> null
        }
    }
    companion object {
        const val ENABLED = "gps_consent"
        const val MIN_INTERVAL_MS = 12_000L
        const val DAILY_CAP = 300
        const val MONTHLY_CAP = 2_000
        private const val ALIAS = "limitchime.tomtom.aes.v1"
        fun isValidKey(input: String) = input.matches(Regex("[A-Za-z0-9._~-]{12,128}"))
    }
}
