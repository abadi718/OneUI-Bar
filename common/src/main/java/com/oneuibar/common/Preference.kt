package com.oneuibar.common

import kotlinx.serialization.Serializable

object StatusBarPosition {
    const val LEFT_TOP = 0
    const val LEFT_FULL_CENTER = 1
    const val LEFT_BOTTOM = 2
    const val CENTER_TOP = 3
    const val CENTER_FULL_CENTER = 4
    const val CENTER_BOTTOM = 5
    const val RIGHT_TOP = 6
    const val RIGHT_FULL_CENTER = 7
    const val RIGHT_BOTTOM = 8

    val ALL_POSITIONS = listOf(
        LEFT_TOP,
        LEFT_FULL_CENTER,
        LEFT_BOTTOM,
        CENTER_TOP,
        CENTER_FULL_CENTER,
        CENTER_BOTTOM,
        RIGHT_TOP,
        RIGHT_FULL_CENTER,
        RIGHT_BOTTOM
    )

    fun getDisplayName(position: Int): String = when (position) {
        LEFT_TOP -> "Left Top"
        LEFT_FULL_CENTER -> "Left Full Center"
        LEFT_BOTTOM -> "Left Bottom"
        CENTER_TOP -> "Center Top"
        CENTER_FULL_CENTER -> "Center Full Center"
        CENTER_BOTTOM -> "Center Bottom"
        RIGHT_TOP -> "Right Top"
        RIGHT_FULL_CENTER -> "Right Full Center"
        RIGHT_BOTTOM -> "Right Bottom"
        else -> "Left Top"
    }
}

@Serializable
data class Preference(
    val modifyStatusBarMaxNotificationIcons: Boolean = false,
    val statusBarMaxNotificationIcons: Int = DEFAULT_ICONS,
    // Dual Status Bar
    val enableDualStatusBar: Boolean = false,
    val dualStatusBarTopHeightDp: Int = DEFAULT_TOP_HEIGHT_DP,
    val dualStatusBarBottomHeightDp: Int = DEFAULT_BOTTOM_HEIGHT_DP,
    val dualStatusBarNotificationRow: Int = 1, // 0 = Top, 1 = Bottom (legacy toggle)
    // Custom View Positions
    val nowBarPosition: Int = StatusBarPosition.LEFT_TOP,
    val notificationPosition: Int = StatusBarPosition.LEFT_BOTTOM,
    val statusIconsPosition: Int = StatusBarPosition.RIGHT_TOP,
    val ongoingCallPosition: Int = StatusBarPosition.LEFT_TOP, // legacy alias for nowBarPosition
    val clockPosition: Int = StatusBarPosition.LEFT_TOP // legacy
) {
    companion object {
        const val FILE_NAME = "preference.json"
        const val MIN_ICONS = 1
        const val MAX_ICONS = 20
        const val DEFAULT_ICONS = 4
        const val MIN_ROW_HEIGHT_DP = 16
        const val MAX_ROW_HEIGHT_DP = 70
        const val DEFAULT_TOP_HEIGHT_DP = 36
        const val DEFAULT_BOTTOM_HEIGHT_DP = 28
        const val DEFAULT_ROW_HEIGHT_DP = 32
    }
}
