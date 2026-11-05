package com.oneuibar.common

import kotlinx.serialization.Serializable

@Serializable
data class Preference(
    val modifyStatusBarMaxNotificationIcons: Boolean = false,
    val statusBarMaxNotificationIcons: Int = DEFAULT_ICONS,
    // Dual Status Bar
    val enableDualStatusBar: Boolean = false,
    val dualStatusBarTopHeightDp: Int = DEFAULT_ROW_HEIGHT_DP,
    val dualStatusBarBottomHeightDp: Int = DEFAULT_ROW_HEIGHT_DP,
    val dualStatusBarNotificationRow: Int = 1 // 0 = Top, 1 = Bottom (recommended for punch-hole cutout)
) {
    companion object {
        const val FILE_NAME = "preference.json"
        const val MIN_ICONS = 1
        const val MAX_ICONS = 20
        const val DEFAULT_ICONS = 4
        const val MIN_ROW_HEIGHT_DP = 16
        const val MAX_ROW_HEIGHT_DP = 40
        const val DEFAULT_ROW_HEIGHT_DP = 24
    }
}
