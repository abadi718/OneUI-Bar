package com.oneuibar.hook

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import com.oneuibar.common.ONE_UI_VERSION
import com.oneuibar.common.Package
import com.oneuibar.hook.util.DEBUG
import com.oneuibar.hook.util.afterAttach
import com.oneuibar.hook.util.xlog
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.lang.reflect.Field
import java.lang.reflect.Modifier

@SuppressLint("PrivateApi")
object StatusBar {

    @Volatile
    var currentMaxNotificationIcons: Int = 4

    // Statically cached reflection fields
    private var fieldMaxIcons: Field? = null
    private var fieldMMaxStaticIcons: Field? = null

    context(xposedModule: XposedModule, param: XposedModuleInterface.PackageReadyParam)
    fun setStatusBarMaxNotificationIcons(max: Int) = afterAttach {
        currentMaxNotificationIcons = max
        if (param.packageName != Package.SYSTEMUI ||
            max < 0 ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM
        ) return@afterAttach

        if (ONE_UI_VERSION >= 80500) {
            setLockscreenMaxNotificationIcons(max)
            try {
                val notificationIconContainerClass = param.classLoader
                    .loadClass("com.android.systemui.statusbar.phone.NotificationIconContainer")
                xposedModule.hook(
                    notificationIconContainerClass.getDeclaredMethod(
                        "shouldForceOverflow",
                        Int::class.javaPrimitiveType,
                        Float::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType
                    )
                ).intercept { chain ->
                    chain.proceed(arrayOf(chain.args[0], chain.args[1], currentMaxNotificationIcons))
                }
            } catch (t: Throwable) {
                if (DEBUG) xlog(t)
            }

            try {
                val vmClass = param.classLoader
                    .loadClass("com.android.systemui.statusbar.notification.icon.ui.viewmodel.NotificationIconContainerStatusBarViewModel")
                fieldMaxIcons = vmClass.getDeclaredField("maxIcons").apply { isAccessible = true }

                vmClass.declaredConstructors.forEach {
                    xposedModule.hook(it).intercept { chain ->
                        val result = chain.proceed()
                        try {
                            fieldMaxIcons?.setInt(chain.thisObject, Int.MAX_VALUE)
                        } catch (t: Throwable) {
                            if (DEBUG) xlog(t)
                        }
                        result
                    }
                }
            } catch (t: Throwable) {
                if (DEBUG) xlog(t)
            }
            return@afterAttach
        }

        try {
            val notificationIconContainerClass = param.classLoader
                .loadClass("com.android.systemui.statusbar.phone.NotificationIconContainer")
            xposedModule.hook(
                notificationIconContainerClass.getDeclaredMethod(
                    "shouldForceOverflow",
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Float::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
            ).intercept { chain ->
                chain.proceed(arrayOf(chain.args[0], chain.args[1], chain.args[2], currentMaxNotificationIcons))
            }

            fieldMMaxStaticIcons = notificationIconContainerClass.getDeclaredField("mMaxStaticIcons").apply { isAccessible = true }

            xposedModule.hook(
                notificationIconContainerClass.getDeclaredMethod("initResources")
            ).intercept { chain ->
                val result = chain.proceed()
                try {
                    fieldMMaxStaticIcons?.setInt(chain.thisObject, Int.MAX_VALUE)
                } catch (t: Throwable) {
                    if (DEBUG) xlog(t)
                }
                result
            }
        } catch (t: Throwable) {
            if (DEBUG) xlog(t)
        }
    }

    context(xposedModule: XposedModule, param: XposedModuleInterface.PackageReadyParam)
    private fun setLockscreenMaxNotificationIcons(max: Int) {
        try {
            val hookedLoaders = mutableSetOf<ClassLoader>()
            val pluginWrapperClass = param.classLoader
                .loadClass("com.android.systemui.facewidget.plugin.FaceWidgetNotificationControllerWrapper")
            val pluginControllerClass = param.classLoader
                .loadClass("com.android.systemui.plugins.keyguardstatusview.PluginNotificationController")

            xposedModule.hook(
                pluginWrapperClass.getDeclaredMethod("initPlugin", pluginControllerClass, Context::class.java)
            ).intercept { chain ->
                val result = chain.proceed()
                val loader = (chain.args[1] as? Context)?.classLoader ?: return@intercept result
                if (loader in hookedLoaders) return@intercept result
                try {
                    val controllerClass = loader
                        .loadClass("com.samsung.android.app.facewidget.nio.FaceWidgetKeyguardNIOController")
                        .superclass ?: return@intercept result
                    val updateIcons = controllerClass.declaredMethods.single {
                        Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE &&
                                it.parameterTypes.contentEquals(arrayOf(controllerClass, ArrayList::class.java))
                    }
                    val containerField = controllerClass.getDeclaredField("mNotificationContainer")
                        .apply { isAccessible = true }
                    val thresholdField = controllerClass.getDeclaredField("mLockStarThreshold")
                        .apply { isAccessible = true }
                    val activeContainer = ThreadLocal<Any>()

                    val nioContainerClass = loader
                        .loadClass("com.samsung.android.uniform.widget.notification.NotificationIconsOnlyContainer")
                    val getTypeMethod = nioContainerClass.getDeclaredMethod("getNIOType").apply { isAccessible = true }

                    xposedModule.hook(getTypeMethod).intercept { typeChain ->
                        val type = typeChain.proceed()
                        if (activeContainer.get() === typeChain.thisObject) 5 else type
                    }

                    xposedModule.hook(updateIcons).intercept update@{ updateChain ->
                        val controller = updateChain.args[0] ?: return@update updateChain.proceed()
                        val container = containerField.get(controller)

                        // Static direct method invoke (eliminates reflection lookup on each icon cycle)
                        val type = if (container != null) {
                            try {
                                getTypeMethod.invoke(container) as? Int ?: -1
                            } catch (_: Throwable) {
                                -1
                            }
                        } else -1

                        if (type != 0 && type != 2 && type != 3 && type != 5) {
                            return@update updateChain.proceed()
                        }
                        val threshold = thresholdField.getInt(controller)
                        thresholdField.setInt(controller, max)
                        activeContainer.set(container)
                        try {
                            updateChain.proceed()
                        } finally {
                            activeContainer.remove()
                            thresholdField.setInt(controller, threshold)
                        }
                    }
                    hookedLoaders.add(loader)
                } catch (t: Throwable) {
                    if (DEBUG) xlog(t)
                }
                result
            }
        } catch (t: Throwable) {
            if (DEBUG) xlog(t)
        }
    }
}
