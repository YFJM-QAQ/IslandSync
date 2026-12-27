package com.yfjm.islandsync.ui

import android.content.Context

/** 两套 UI 皮肤：Miuix / Material */
enum class AppUiTheme(val label: String) {
    MIUIX("Miuix"),
    CLASSIC("Material"),
}

object UiThemeStore {
    private const val PREFS = "islandsync_ui"
    private const val KEY = "theme"
    private const val KEY_MATERIAL_COLOR = "material_color"
    private const val KEY_THEME_PACK = "theme_pack"
    private const val KEY_NO_MASK = "disable_masks"

    fun get(context: Context): AppUiTheme {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, AppUiTheme.MIUIX.name)
        return runCatching { AppUiTheme.valueOf(raw ?: "") }.getOrDefault(AppUiTheme.MIUIX)
    }

    fun set(context: Context, theme: AppUiTheme) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, theme.name).apply()
    }

    /** Material 自定义主题色；null 表示跟随系统动态色/默认色。 */
    fun materialColor(context: Context): Int? {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return if (prefs.contains(KEY_MATERIAL_COLOR)) prefs.getInt(KEY_MATERIAL_COLOR, 0) else null
    }

    fun setMaterialColor(context: Context, color: Int?) {
        val editor = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
        if (color == null) editor.remove(KEY_MATERIAL_COLOR) else editor.putInt(KEY_MATERIAL_COLOR, color)
        editor.apply()
    }

    fun themePackId(context: Context): String? {
        return context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_THEME_PACK, null)
    }

    fun setThemePackId(context: Context, id: String?) {
        val editor = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
        if (id == null) editor.remove(KEY_THEME_PACK) else editor.putString(KEY_THEME_PACK, id)
        editor.apply()
    }

    fun disableMasks(context: Context): Boolean {
        return context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_NO_MASK, false)
    }

    fun setDisableMasks(context: Context, enabled: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_NO_MASK, enabled).apply()
    }

}
