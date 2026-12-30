package com.xunting.ui.theme

import android.content.Context

/**
 * 纯 UI 层日夜主题偏好持久化：
 * 使用独立 SharedPreferences("hearth_ui_prefs")，严禁污染 XuntingPreferences / AppSettings / 外置备份结构。
 */
object HearthThemeStore {
    private const val PREFS_NAME = "hearth_ui_prefs"
    private const val KEY_DARK_MODE = "dark_mode"

    fun readDarkMode(context: Context): Boolean = runCatching {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_DARK_MODE, false)
    }.getOrDefault(false)

    fun writeDarkMode(context: Context, darkMode: Boolean) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_DARK_MODE, darkMode)
                .apply()
        }
    }
}
