package com.oneuibar.hook.util

import android.os.ParcelFileDescriptor
import com.oneuibar.common.IgnoreUnknownKeysJson
import com.oneuibar.common.Preference
import io.github.libxposed.api.XposedModule
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.decodeFromStream

object PreferenceProvider {
    @OptIn(ExperimentalSerializationApi::class)
    context(xposedModule: XposedModule)
    fun loadPreference(): Preference? = try {
        val parcelFileDescriptor = xposedModule.openRemoteFile(Preference.FILE_NAME)
        if (parcelFileDescriptor.statSize <= 0L) {
            parcelFileDescriptor.close()
            return null
        }
        ParcelFileDescriptor.AutoCloseInputStream(parcelFileDescriptor).use { inputStream ->
            IgnoreUnknownKeysJson.decodeFromStream<Preference>(inputStream)
        }
    } catch (_: Exception) {
        null
    } catch (t: Throwable) {
        xlog(t)
        null
    }
}
