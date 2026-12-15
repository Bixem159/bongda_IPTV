package com.iptv.bongda.tv.data

import android.content.Context
import com.iptv.bongda.tv.model.FetchMode

class SettingsStore(context: Context) {
    companion object {
        const val DEFAULT_CONFIG_URL =
            "https://raw.githubusercontent.com/Bixem159/bongda_IPTV/main/sources.json"
    }

    private val prefs = context.applicationContext.getSharedPreferences("bongda_tv_prefs", Context.MODE_PRIVATE)

    var configUrl: String
        get() = prefs.getString("config_url", DEFAULT_CONFIG_URL)?.trim().orEmpty()
        set(value) = prefs.edit().putString("config_url", value.trim()).apply()

    var backendUrl: String
        get() = prefs.getString("backend_url", "")?.trim().orEmpty()
        set(value) = prefs.edit().putString("backend_url", value.trim().trimEnd('/')).apply()

    var fetchMode: FetchMode
        get() = FetchMode.fromId(prefs.getString("fetch_mode", FetchMode.DIRECT.id))
        set(value) = prefs.edit().putString("fetch_mode", value.id).apply()

    var cachedConfigJson: String
        get() = prefs.getString("cached_config_json", "").orEmpty()
        set(value) = prefs.edit().putString("cached_config_json", value).apply()
}
