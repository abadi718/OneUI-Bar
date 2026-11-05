package com.oneuibar.common

import android.os.SystemProperties
import kotlinx.serialization.json.Json

val ONE_UI_VERSION: Int = try {
    SystemProperties.getInt("ro.build.version.oneui", 0)
} catch (_: Throwable) {
    0
}

val IgnoreUnknownKeysJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    coerceInputValues = true
}
