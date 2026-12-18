package com.inkhtml.app.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.inkhtml.app.model.BrushSettings
import com.inkhtml.app.model.StylusConfig

class PreferencesStore(context: Context) {

    private val prefs = context.getSharedPreferences("inkhtml_prefs", Context.MODE_PRIVATE)
    private val gson = Gson()

    fun getStylusConfig(): StylusConfig {
        val raw = prefs.getString(KEY_STYLUS_CONFIG, null) ?: return StylusConfig()
        return parseStylusConfigJson(raw)
    }

    fun saveStylusConfig(config: StylusConfig) {
        prefs.edit().putString(KEY_STYLUS_CONFIG, gson.toJson(config)).apply()
    }

    fun getBrushSettings(): BrushSettings {
        val raw = prefs.getString(KEY_BRUSH_SETTINGS, null) ?: return BrushSettings()
        return runCatching { gson.fromJson(raw, BrushSettings::class.java) }.getOrNull()
            ?: BrushSettings()
    }

    fun saveBrushSettings(settings: BrushSettings) {
        prefs.edit().putString(KEY_BRUSH_SETTINGS, gson.toJson(settings)).apply()
    }

    fun isSampleInstalled(): Boolean = prefs.getBoolean(KEY_SAMPLE_INSTALLED, false)

    fun setSampleInstalled(installed: Boolean) {
        prefs.edit().putBoolean(KEY_SAMPLE_INSTALLED, installed).apply()
    }

    fun getToolbarPosition(): Pair<Float, Float>? {
        if (!prefs.getBoolean(KEY_TOOLBAR_HAS_POS, false)) return null
        val cx = prefs.getFloat(KEY_TOOLBAR_CX_RATIO, 0.5f)
        val topY = prefs.getFloat(KEY_TOOLBAR_TOP_Y_RATIO, 0.08f)
        return cx to topY
    }

    fun saveToolbarPosition(centerXRatio: Float, topYRatio: Float) {
        prefs.edit()
            .putBoolean(KEY_TOOLBAR_HAS_POS, true)
            .putFloat(KEY_TOOLBAR_CX_RATIO, centerXRatio.coerceIn(0f, 1f))
            .putFloat(KEY_TOOLBAR_TOP_Y_RATIO, topYRatio.coerceIn(0f, 1f))
            .apply()
    }

    fun clearToolbarPosition() {
        prefs.edit()
            .remove(KEY_TOOLBAR_HAS_POS)
            .remove(KEY_TOOLBAR_CX_RATIO)
            .remove(KEY_TOOLBAR_TOP_Y_RATIO)
            .apply()
    }

    fun isToolbarDocked(): Boolean = prefs.getBoolean(KEY_TOOLBAR_DOCKED, false)

    fun setToolbarDocked(docked: Boolean) {
        prefs.edit().putBoolean(KEY_TOOLBAR_DOCKED, docked).apply()
    }

    companion object {
        private val sharedGson = Gson()
        private const val KEY_STYLUS_CONFIG = "stylus_config_v1"
        private const val KEY_BRUSH_SETTINGS = "brush_settings_v1"
        private const val KEY_SAMPLE_INSTALLED = "sample_installed_v1"
        private const val KEY_TOOLBAR_HAS_POS = "toolbar_has_pos_v1"
        private const val KEY_TOOLBAR_CX_RATIO = "toolbar_cx_ratio_v1"
        private const val KEY_TOOLBAR_TOP_Y_RATIO = "toolbar_top_y_ratio_v1"
        private const val KEY_TOOLBAR_DOCKED = "toolbar_docked_v1"

        fun parseStylusConfigJson(raw: String): StylusConfig {
            val parsed = runCatching { sharedGson.fromJson(raw, StylusConfig::class.java) }.getOrNull()
                ?: return StylusConfig()
            val obj = runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()
            val defaults = StylusConfig()
            val revealCount = if (obj?.has("anchorFrameRevealStrokeCount") == true) {
                parsed.anchorFrameRevealStrokeCount.coerceIn(1, 20)
            } else {
                defaults.anchorFrameRevealStrokeCount
            }
            fun level(key: String, value: Int, fallback: Int): Int =
                if (obj?.get(key)?.isJsonPrimitive == true) value.coerceIn(0, 100) else fallback
            return parsed.copy(
                penStability = level("penStability", parsed.penStability, defaults.penStability),
                penSmoothing = level("penSmoothing", parsed.penSmoothing, defaults.penSmoothing),
                penSensitivity = level("penSensitivity", parsed.penSensitivity, defaults.penSensitivity),
                showAnchorFrames = if (obj?.has("showAnchorFrames") == true) parsed.showAnchorFrames else defaults.showAnchorFrames,
                anchorFrameRevealStrokeCount = revealCount,
                autoReturnFromEmptyErase = if (obj?.has("autoReturnFromEmptyErase") == true) parsed.autoReturnFromEmptyErase else defaults.autoReturnFromEmptyErase
            )
        }
    }
}
