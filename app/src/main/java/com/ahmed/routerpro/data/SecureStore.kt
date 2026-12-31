package com.ahmed.routerpro.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.ahmed.routerpro.model.DslStats
import com.ahmed.routerpro.model.PppoeBackup
import com.ahmed.routerpro.model.QuotaConfig
import com.ahmed.routerpro.model.WifiConfig
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecureStore(context: Context) {
    private val prefs = context.getSharedPreferences("router_pro_secure", Context.MODE_PRIVATE)
    private val keyAlias = "router_pro_aes_master_v1"

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val enc = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + enc.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(enc, 0, combined, iv.size, enc.size)
            Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (_: Exception) {
            ""
        }
    }

    private fun decrypt(encoded: String?): String {
        if (encoded.isNullOrBlank()) return ""
        return try {
            val raw = Base64.decode(encoded, Base64.NO_WRAP)
            if (raw.size <= 12) return ""
            val iv = raw.copyOfRange(0, 12)
            val data = raw.copyOfRange(12, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(data), Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        }
    }

    private fun putSecret(key: String, value: String) {
        prefs.edit().putString(key, encrypt(value)).apply()
    }

    private fun getSecret(key: String): String = decrypt(prefs.getString(key, null))

    fun isDarkMode(): Boolean = prefs.getBoolean("dark_mode", true)
    fun setDarkMode(enabled: Boolean) = prefs.edit().putBoolean("dark_mode", enabled).apply()

    fun isOnboardingDone(): Boolean = prefs.getBoolean("onboarding_done_v2", false)
    fun setOnboardingDone(done: Boolean) = prefs.edit().putBoolean("onboarding_done_v2", done).apply()

    fun getSelectedModel(): String = prefs.getString("selected_model", "كشف تلقائي") ?: "كشف تلقائي"
    fun setSelectedModel(model: String) = prefs.edit().putString("selected_model", model).apply()

    fun getCustomGatewayIp(): String = prefs.getString("custom_gateway", "") ?: ""
    fun getAdminUser(): String = getSecret("admin_user")
    fun getAdminPass(): String = getSecret("admin_pass")
    fun saveAdmin(user: String, pass: String, customGateway: String) {
        putSecret("admin_user", user.trim())
        putSecret("admin_pass", pass)
        prefs.edit().putString("custom_gateway", customGateway.trim()).apply()
    }

    fun getWifiConfig(): WifiConfig {
        val raw = getSecret("wifi_cfg")
        if (raw.isBlank()) return WifiConfig()
        return runCatching {
            val o = JSONObject(raw)
            WifiConfig(
                ssid = o.optString("ssid", ""),
                password = o.optString("password", ""),
                hidden = o.optBoolean("hidden", false),
                maxDevices = o.optInt("maxDevices", 16),
                speedLimitMbps = o.optInt("speedLimitMbps", 0),
                txPowerPct = o.optInt("txPowerPct", 100)
            )
        }.getOrDefault(WifiConfig())
    }

    fun saveWifiConfig(cfg: WifiConfig) {
        val o = JSONObject()
            .put("ssid", cfg.ssid)
            .put("password", cfg.password)
            .put("hidden", cfg.hidden)
            .put("maxDevices", cfg.maxDevices)
            .put("speedLimitMbps", cfg.speedLimitMbps)
            .put("txPowerPct", cfg.txPowerPct)
        putSecret("wifi_cfg", o.toString())
    }

    fun getPppoe(): PppoeBackup {
        val raw = getSecret("pppoe_cfg")
        if (raw.isBlank()) return PppoeBackup()
        return runCatching {
            val o = JSONObject(raw)
            PppoeBackup(
                isp = o.optString("isp", "WE"),
                username = o.optString("username", ""),
                password = o.optString("password", ""),
                note = o.optString("note", "")
            )
        }.getOrDefault(PppoeBackup())
    }

    fun savePppoe(backup: PppoeBackup) {
        val o = JSONObject()
            .put("isp", backup.isp)
            .put("username", backup.username)
            .put("password", backup.password)
            .put("note", backup.note)
        putSecret("pppoe_cfg", o.toString())
    }

    fun getQuota(): QuotaConfig {
        val raw = prefs.getString("quota_cfg", null) ?: return QuotaConfig()
        return runCatching {
            val o = JSONObject(raw)
            QuotaConfig(
                planName = o.optString("planName", "باقة 140 جيجا"),
                totalGb = o.optDouble("totalGb", 140.0),
                usedGb = o.optDouble("usedGb", 0.0),
                renewalDay = o.optInt("renewalDay", 1).coerceIn(1, 31),
                isp = o.optString("isp", "WE"),
                lastSyncedAt = o.optLong("lastSyncedAt", 0L),
                renewalDateText = o.optString("renewalDateText", "")
            )
        }.getOrDefault(QuotaConfig())
    }

    fun saveQuota(cfg: QuotaConfig) {
        val o = JSONObject()
            .put("planName", cfg.planName)
            .put("totalGb", cfg.totalGb)
            .put("usedGb", cfg.usedGb)
            .put("renewalDay", cfg.renewalDay.coerceIn(1, 31))
            .put("isp", cfg.isp)
            .put("lastSyncedAt", cfg.lastSyncedAt)
            .put("renewalDateText", cfg.renewalDateText)
        prefs.edit().putString("quota_cfg", o.toString()).apply()
    }

    fun getDslStats(): DslStats {
        val raw = prefs.getString("dsl_stats", null) ?: return DslStats()
        return runCatching {
            val o = JSONObject(raw)
            DslStats(
                downRateKbps = o.optInt("downRate", 0),
                upRateKbps = o.optInt("upRate", 0),
                downMaxKbps = o.optInt("downMax", 0),
                upMaxKbps = o.optInt("upMax", 0),
                downSnrDb = o.optDouble("downSnr", 0.0),
                upSnrDb = o.optDouble("upSnr", 0.0),
                downAttnDb = o.optDouble("downAttn", 0.0),
                upAttnDb = o.optDouble("upAttn", 0.0),
                packageMbps = o.optInt("pkg", 30)
            )
        }.getOrDefault(DslStats())
    }

    fun saveDslStats(s: DslStats) {
        val o = JSONObject()
            .put("downRate", s.downRateKbps)
            .put("upRate", s.upRateKbps)
            .put("downMax", s.downMaxKbps)
            .put("upMax", s.upMaxKbps)
            .put("downSnr", s.downSnrDb)
            .put("upSnr", s.upSnrDb)
            .put("downAttn", s.downAttnDb)
            .put("upAttn", s.upAttnDb)
            .put("pkg", s.packageMbps)
        prefs.edit().putString("dsl_stats", o.toString()).apply()
    }

    fun getNicknames(): Map<String, String> {
        val raw = prefs.getString("device_nicknames", null) ?: return emptyMap()
        return runCatching {
            val o = JSONObject(raw)
            val map = mutableMapOf<String, String>()
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = o.optString(k, "")
            }
            map
        }.getOrDefault(emptyMap())
    }

    fun setNickname(deviceKey: String, nickname: String) {
        val o = runCatching {
            JSONObject(prefs.getString("device_nicknames", "{}") ?: "{}")
        }.getOrDefault(JSONObject())
        if (nickname.isBlank()) o.remove(deviceKey) else o.put(deviceKey, nickname.trim())
        prefs.edit().putString("device_nicknames", o.toString()).apply()
    }

    fun getKnownDevices(): Set<String> {
        val raw = prefs.getString("known_devices", null) ?: return emptySet()
        return runCatching {
            val arr = JSONArray(raw)
            val set = mutableSetOf<String>()
            for (i in 0 until arr.length()) set.add(arr.getString(i))
            set
        }.getOrDefault(emptySet())
    }

    fun setDeviceTrusted(deviceKey: String, trusted: Boolean) {
        val next = getKnownDevices().toMutableSet()
        if (trusted) next.add(deviceKey) else next.remove(deviceKey)
        val arr = JSONArray()
        next.forEach { arr.put(it) }
        prefs.edit().putString("known_devices", arr.toString()).apply()
    }
}
