package com.zapret.tv.data

import android.content.Context
import android.content.SharedPreferences
import com.zapret.tv.BuildConfig

class Prefs(context: Context) {
    companion object {
        const val DEFAULT_APK_MANIFEST_URL =
            "https://api.github.com/repos/slauka888/zapret-tv/releases/latest"
        const val DEFAULT_DEVELOPER_APK_MANIFEST_URL =
            "https://api.github.com/repos/slauka888/zapret-tv/releases?per_page=20"
    }

    private val sp    private val sp: SharedPreferences = context.getSharedPreferences("zapret_tv", Context.MODE_PRIVATE)

    var selectedStrategy: String
        get() = sp.getString("strategy", "flowseal") ?: "flowseal"
        set(value) = sp.edit().putString("strategy", value).apply()

    var enabledServices: Set<String>
        get() = sp.getStringSet("enabled_services", null)
            ?: setOf("youtube", "discord", "telegram", "google", "cloudflare", "social")
        set(value) = sp.edit().putStringSet("enabled_services", HashSet(value)).apply()

    var customServicesJson: String
        get() = sp.getString("custom_services", "[]") ?: "[]"
        set(value) = sp.edit().putString("custom_services", value).apply()

    var dns: String
        get() = sp.getString("dns", "1.1.1.1")?.takeIf { it.isNotBlank() } ?: "1.1.1.1"
        set(value) = sp.edit().putString("dns", value.trim()).apply()

    var ipv6: Boolean
        get() = sp.getBoolean("ipv6", false)
        set(value) = sp.edit().putBoolean("ipv6", value).apply()

    var autoStart: Boolean
        get() = sp.getBoolean("auto_start", false)
        set(value) = sp.edit().putBoolean("auto_start", value).apply()

    var autoUpdate: Boolean
        get() = sp.getBoolean("auto_update", true)
        set(value) = sp.edit().putBoolean("auto_update", value).apply()

    var autoTest: Boolean
        get() = sp.getBoolean("auto_test", false)
        set(value) = sp.edit().putBoolean("auto_test", value).apply()

    var pendingAutoTest: Boolean
        get() = sp.getBoolean("pending_auto_test", false)
        set(value) = sp.edit().putBoolean("pending_auto_test", value).apply()

    var testTimeoutMs: Int
        get() = sp.getInt("test_timeout", 2200)
        set(value) = sp.edit().putInt("test_timeout", value).apply()

    var listsBaseUrl: String
        get() = sp.getString("lists_base_url", "") ?: ""
        set(value) = sp.edit().putString("lists_base_url", value.trim()).apply()

    var strategiesUrl: String
        get() = sp.getString("strategies_url", "") ?: ""
        set(value) = sp.edit().putString("strategies_url", value.trim()).apply()

    var sitesBaseUrl: String
        get() = sp.getString("sites_base_url", "") ?: ""
        set(value) = sp.edit().putString("sites_base_url", value.trim()).apply()

    /**
     * True when the effective source is the channel-specific built-in default.
     * Migrate a previously saved Stable URL to Developer for debug builds.
     */
    val usesDefaultApkManifestUrl: Boolean
        get() {
            if (!sp.contains("apk_manifest_url")) return true
            val saved = sp.getString("apk_manifest_url", "")?.trim()?.trimEnd('/') ?: ""
            return BuildConfig.DEBUG && saved == DEFAULT_APK_MANIFEST_URL
        }

    var apkManifestUrl: String
        get() {
            if (!sp.contains("apk_manifest_url")) {
                return if (BuildConfig.DEBUG) DEFAULT_DEVELOPER_APK_MANIFEST_URL else DEFAULT_APK_MANIFEST_URL
            }
            val saved = sp.getString("apk_manifest_url", "") ?: ""
            // Old Developer installs may have a persisted Stable Releases URL.
            if (BuildConfig.DEBUG && saved.trim().trimEnd('/') == DEFAULT_APK_MANIFEST_URL) {
                return DEFAULT_DEVELOPER_APK_MANIFEST_URL
            }
            return saved
        }
        set(value) = sp.edit().putString("apk_manifest_url", value.trim()).apply()

    /** Remove a custom override and restore the correct Stable/Developer channel URL. */
    fun resetApkManifestUrlToDefault() {
        sp.edit().remove("apk_manifest_url").apply()
    }

    var listsUpdatedAt: Long
        get() = sp.getLong("lists_updated_at", 0L)
        set(value) = sp.edit().putLong("lists_updated_at", value).apply()

    var strategiesUpdatedAt: Long
        get() = sp.getLong("strategies_updated_at", 0L)
        set(value) = sp.edit().putLong("strategies_updated_at", value).apply()

    var sitesUpdatedAt: Long
        get() = sp.getLong("sites_updated_at", 0L)
        set(value) = sp.edit().putLong("sites_updated_at", value).apply()

    var lastAutoUpdate: Long
        get() = sp.getLong("last_auto_update", 0L)
        set(value) = sp.edit().putLong("last_auto_update", value).apply()

    var lastTestAt: Long
        get() = sp.getLong("last_test_at", 0L)
        set(value) = sp.edit().putLong("last_test_at", value).apply()

    var lastTestSummary: String
        get() = sp.getString("last_test_summary", "") ?: ""
        set(value) = sp.edit().putString("last_test_summary", value).apply()

    var apkReadyVersion: String
        get() = sp.getString("apk_ready_version", "") ?: ""
        set(value) = sp.edit().putString("apk_ready_version", value).apply()

    var apkReadyNotes: String
        get() = sp.getString("apk_ready_notes", "") ?: ""
        set(value) = sp.edit().putString("apk_ready_notes", value).apply()

    var batteryPromptShown: Boolean
        get() = sp.getBoolean("battery_prompt_shown", false)
        set(value) = sp.edit().putBoolean("battery_prompt_shown", value).apply()

    var donateShown: Boolean
        get() = sp.getBoolean("donate_shown", false)
        set(value) = sp.edit().putBoolean("donate_shown", value).apply()

    var proxyOnly: Boolean
        get() = sp.getBoolean("proxy_only", false)
        set(value) = sp.edit().putBoolean("proxy_only", value).apply()

    /** Режим локального SOCKS5-прокси ByeDPI без VpnService (Вариант А). */
    var proxyMode: Boolean
        get() = sp.getBoolean("proxy_mode", false)
        set(value) = sp.edit().putBoolean("proxy_mode", value).apply()

    /** Порт локального SOCKS5-прокси. */
    var proxyPort: Int
        get() = sp.getInt("proxy_port", 1080)
        set(value) = sp.edit().putInt("proxy_port", value).apply()

    var smartTubePromptShown: Boolean
        get() = sp.getBoolean("smart_tube_prompt_shown", false)
        set(value) = sp.edit().putBoolean("smart_tube_prompt_shown", value).apply()

    var blockQuic: Boolean
        get() = sp.getBoolean("block_quic", true)
        set(value) = sp.edit().putBoolean("block_quic", value).apply()

    /** Включена ли стратегия (по умолчанию true). */
    fun getStrategyEnabled(id: String): Boolean = sp.getBoolean("strategy_enabled_$id", true)

    fun setStrategyEnabled(id: String, enabled: Boolean) {
        sp.edit().putBoolean("strategy_enabled_$id", enabled).apply()
    }
}