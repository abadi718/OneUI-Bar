package com.oneuibar.hook

import com.oneuibar.common.Package
import com.oneuibar.hook.util.PreferenceProvider
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface

class Main : XposedModule() {

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) = with(param) {
        if (!isFirstPackage) return@with
        if (packageName != Package.SYSTEMUI) return@with

        val preference = PreferenceProvider.loadPreference() ?: return@with

        if (preference.modifyStatusBarMaxNotificationIcons) {
            val max = preference.statusBarMaxNotificationIcons
            StatusBar.setStatusBarMaxNotificationIcons(max)
        }

        DualStatusBar.init(preference)
    }
}
