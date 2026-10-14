package necom.eduvn.cloudfolder.data.prefs

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

// Tùy chọn giao diện lưu trên máy (SharedPreferences): chế độ sáng/tối và kiểu xem lưới/danh sách
// của từng thư mục. Không đồng bộ lên cloud.
@Singleton
class AppPrefs @Inject constructor(
    @ApplicationContext context: Context
) {
    private val prefs = context.getSharedPreferences("cloudfolder_prefs", Context.MODE_PRIVATE)

    enum class ThemeMode(val nightMode: Int, val label: String) {
        SYSTEM(AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM, "Theo hệ thống"),
        LIGHT(AppCompatDelegate.MODE_NIGHT_NO, "Sáng"),
        DARK(AppCompatDelegate.MODE_NIGHT_YES, "Tối")
    }

    var themeMode: ThemeMode
        get() = ThemeMode.entries.getOrElse(prefs.getInt(KEY_THEME, 0)) { ThemeMode.SYSTEM }
        set(value) {
            prefs.edit().putInt(KEY_THEME, value.ordinal).apply()
            AppCompatDelegate.setDefaultNightMode(value.nightMode)
        }

    // Áp dụng chế độ sáng/tối đã lưu khi khởi động app.
    fun applyTheme() = AppCompatDelegate.setDefaultNightMode(themeMode.nightMode)

    // Lựa chọn lưới/danh sách được nhớ theo từng thư mục ("" = Tệp của tôi).
    fun isGridView(folderId: String): Boolean = prefs.getBoolean(KEY_GRID_PREFIX + folderId, false)

    fun setGridView(folderId: String, grid: Boolean) {
        prefs.edit().putBoolean(KEY_GRID_PREFIX + folderId, grid).apply()
    }

    private companion object {
        const val KEY_THEME = "theme_mode"
        const val KEY_GRID_PREFIX = "grid_"
    }
}
