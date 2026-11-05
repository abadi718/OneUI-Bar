package com.oneuibar.hook

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.view.Gravity
import android.view.Surface
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.RelativeLayout
import com.oneuibar.common.Action
import com.oneuibar.common.Package
import com.oneuibar.common.Preference
import com.oneuibar.hook.util.PreferenceProvider
import com.oneuibar.hook.util.afterAttach
import com.oneuibar.hook.util.reflect
import com.oneuibar.hook.util.xlog
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.lang.ref.WeakReference
import java.util.WeakHashMap

@SuppressLint("PrivateApi", "DiscouragedApi")
object DualStatusBar {

    private const val BOTTOM_ROW_TAG = "OneUIBar_DualStatusBar_BottomRow"

    @Volatile
    var currentPreference: Preference = Preference()

    private var phoneStatusBarViewRef: WeakReference<ViewGroup>? = null
    private val originalNotifParentMap = WeakHashMap<View, Pair<ViewGroup, ViewGroup.LayoutParams>>()
    private val originalContainerLpMap = WeakHashMap<View, ViewGroup.LayoutParams>()

    context(xposedModule: XposedModule, param: XposedModuleInterface.PackageReadyParam)
    fun init(initialPreference: Preference) = afterAttach {
        if (param.packageName != Package.SYSTEMUI) return@afterAttach
        currentPreference = initialPreference

        // Register broadcast listener for live settings updates without reboot
        registerPreferenceReceiver(this)

        // 1. Hook SystemBarUtils to resize the status bar window in WindowManager & insets
        hookSystemBarUtils()

        // 2. Hook Samsung's IndicatorBasicGardener to handle layout & dimension changes
        hookIndicatorGardener()

        // 3. Hook PhoneStatusBarViewController to attach and configure dual rows
        hookPhoneStatusBarViewController()
    }

    context(xposedModule: XposedModule)
    private fun registerPreferenceReceiver(context: Context) {
        try {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent?.action != Action.PREFERENCE_CHANGED) return
                    val newPref = PreferenceProvider.loadPreference() ?: return
                    currentPreference = newPref
                    StatusBar.currentMaxNotificationIcons = newPref.statusBarMaxNotificationIcons

                    phoneStatusBarViewRef?.get()?.let { statusBarView ->
                        statusBarView.post {
                            applyDualStatusBarLayout(statusBarView, currentPreference)
                            statusBarView.requestLayout()
                        }
                    }
                }
            }
            val filter = IntentFilter(Action.PREFERENCE_CHANGED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                context.registerReceiver(receiver, filter)
            }
        } catch (t: Throwable) {
            xlog(t)
        }
    }

    context(xposedModule: XposedModule, param: XposedModuleInterface.PackageReadyParam)
    private fun hookSystemBarUtils() {
        try {
            val systemBarUtilsClass = param.classLoader.loadClass("com.android.internal.policy.SystemBarUtils")

            xposedModule.hook(
                systemBarUtilsClass.getDeclaredMethod("getStatusBarHeight", Context::class.java)
            ).intercept { chain ->
                val originalHeight = chain.proceed() as Int
                val context = chain.args[0] as? Context ?: return@intercept originalHeight
                val pref = currentPreference
                if (!pref.enableDualStatusBar) return@intercept originalHeight

                val orientation = context.resources.configuration.orientation
                if (orientation != Configuration.ORIENTATION_PORTRAIT) return@intercept originalHeight

                val density = context.resources.displayMetrics.density
                val bottomHeightPx = (pref.dualStatusBarBottomHeightDp * density).toInt()
                originalHeight + bottomHeightPx
            }

            xposedModule.hook(
                systemBarUtilsClass.getDeclaredMethod(
                    "getStatusBarHeightForRotation",
                    Context::class.java,
                    Int::class.javaPrimitiveType
                )
            ).intercept { chain ->
                val originalHeight = chain.proceed() as Int
                val context = chain.args[0] as? Context ?: return@intercept originalHeight
                val rotation = chain.args[1] as Int
                val pref = currentPreference
                if (!pref.enableDualStatusBar) return@intercept originalHeight

                // Surface.ROTATION_0 = 0, Surface.ROTATION_180 = 2 (Portrait)
                if (rotation != Surface.ROTATION_0 && rotation != Surface.ROTATION_180) {
                    return@intercept originalHeight
                }

                val density = context.resources.displayMetrics.density
                val bottomHeightPx = (pref.dualStatusBarBottomHeightDp * density).toInt()
                originalHeight + bottomHeightPx
            }
        } catch (t: Throwable) {
            xlog(t)
        }
    }

    context(xposedModule: XposedModule, param: XposedModuleInterface.PackageReadyParam)
    private fun hookIndicatorGardener() {
        try {
            val indicatorBasicGardenerClass = param.classLoader
                .loadClass("com.android.systemui.statusbar.phone.IndicatorBasicGardener")
            val indicatorGardenModelClass = param.classLoader
                .loadClass("com.android.systemui.statusbar.phone.IndicatorGardenModel")
            val indicatorGardenInputPropertiesClass = param.classLoader
                .loadClass("com.android.systemui.statusbar.phone.IndicatorGardenInputProperties")

            xposedModule.hook(
                indicatorBasicGardenerClass.getDeclaredMethod(
                    "updateGarden",
                    indicatorGardenModelClass,
                    indicatorGardenInputPropertiesClass
                )
            ).intercept { chain ->
                val gardener = chain.thisObject
                val gardenName = gardener.reflect["gardenName"] as? String
                val model = chain.args[0]
                val pref = currentPreference

                if (gardenName == "PhoneStatusBarViewController" && pref.enableDualStatusBar) {
                    try {
                        val gardenView = gardener.reflect["gardenView"]
                        val statusBarView = (gardenView?.reflect?.get("mView") as? ViewGroup)
                            ?: (gardener.reflect["heightContainer"] as? ViewGroup)
                        val context = statusBarView?.context
                        if (context != null &&
                            context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                        ) {
                            val density = context.resources.displayMetrics.density
                            val defaultResId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
                            val defaultHeightPx = if (defaultResId != 0) {
                                context.resources.getDimensionPixelSize(defaultResId)
                            } else {
                                (24 * density).toInt()
                            }
                            val topHeightPx = maxOf(defaultHeightPx, (pref.dualStatusBarTopHeightDp * density).toInt())
                            val bottomHeightPx = (pref.dualStatusBarBottomHeightDp * density).toInt()
                            model.reflect["totalHeight"] = topHeightPx + bottomHeightPx
                        }
                    } catch (t: Throwable) {
                        xlog(t)
                    }
                }

                val result = chain.proceed()

                if (gardenName == "PhoneStatusBarViewController") {
                    try {
                        val gardenView = gardener.reflect["gardenView"]
                        val statusBarView = (gardenView?.reflect?.get("mView") as? ViewGroup)
                            ?: (gardener.reflect["heightContainer"] as? ViewGroup)
                        if (statusBarView != null) {
                            phoneStatusBarViewRef = WeakReference(statusBarView)
                            applyDualStatusBarLayout(statusBarView, currentPreference)
                        }
                    } catch (t: Throwable) {
                        xlog(t)
                    }
                }

                result
            }
        } catch (t: Throwable) {
            xlog(t)
        }
    }

    context(xposedModule: XposedModule, param: XposedModuleInterface.PackageReadyParam)
    private fun hookPhoneStatusBarViewController() {
        try {
            val controllerClass = param.classLoader
                .loadClass("com.android.systemui.statusbar.phone.PhoneStatusBarViewController")

            xposedModule.hook(
                controllerClass.getDeclaredMethod("onViewAttached")
            ).intercept { chain ->
                val result = chain.proceed()
                try {
                    val controller = chain.thisObject
                    val statusBarView = controller.reflect["mView"] as? ViewGroup
                    if (statusBarView != null) {
                        phoneStatusBarViewRef = WeakReference(statusBarView)
                        applyDualStatusBarLayout(statusBarView, currentPreference)
                    }
                } catch (t: Throwable) {
                    xlog(t)
                }
                result
            }
        } catch (t: Throwable) {
            xlog(t)
        }
    }

    fun applyDualStatusBarLayout(statusBarView: ViewGroup, pref: Preference) {
        val context = statusBarView.context ?: return
        val isPortrait = context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val density = context.resources.displayMetrics.density

        // Resolve Resource IDs dynamically with fallback to public One UI 8.5/9 IDs
        val contentsId = getId(context, "status_bar_contents", 0x7e0a0d58)
        val leftContainerId = getId(context, "status_bar_left_container", 0x7e0a0d5d)
        val centerContainerId = getId(context, "status_bar_center_container", 0x7e0a0d56)
        val rightContainerId = getId(context, "system_icon_area", 0x7e0a0e80)
        val notifAreaId = getId(context, "notification_icon_area", 0x7e0a08ec)

        val contents = statusBarView.findViewById<ViewGroup>(contentsId) as? RelativeLayout ?: return
        val leftContainer = statusBarView.findViewById<ViewGroup>(leftContainerId)
        val centerContainer = statusBarView.findViewById<ViewGroup>(centerContainerId)
        val rightContainer = statusBarView.findViewById<ViewGroup>(rightContainerId)
        val notifArea = statusBarView.findViewById<ViewGroup>(notifAreaId)

        var bottomRow = contents.findViewWithTag<LinearLayout>(BOTTOM_ROW_TAG)

        if (!pref.enableDualStatusBar || !isPortrait) {
            // Restore Single Status Bar layout
            if (bottomRow != null) {
                if (notifArea != null && notifArea.parent == bottomRow) {
                    val original = originalNotifParentMap[notifArea]
                    if (original != null) {
                        bottomRow.removeView(notifArea)
                        original.first.addView(notifArea, original.second)
                    }
                }
                contents.removeView(bottomRow)
            }

            // Restore Row 1 containers height to MATCH_PARENT
            restoreContainerLp(leftContainer)
            restoreContainerLp(centerContainer)
            restoreContainerLp(rightContainer)
            return
        }

        // --- DUAL STATUS BAR ACTIVE ---
        val defaultResId = context.resources.getIdentifier("status_bar_height", "dimen", "android")
        val defaultHeightPx = if (defaultResId != 0) {
            context.resources.getDimensionPixelSize(defaultResId)
        } else {
            (24 * density).toInt()
        }

        val topHeightPx = maxOf(defaultHeightPx, (pref.dualStatusBarTopHeightDp * density).toInt())
        val bottomHeightPx = (pref.dualStatusBarBottomHeightDp * density).toInt()

        // 1. Constrain Row 1 containers
        leftContainer?.let { view ->
            saveContainerLp(view)
            val lp = (view.layoutParams as? RelativeLayout.LayoutParams) ?: return@let
            lp.height = topHeightPx
            lp.addRule(RelativeLayout.ALIGN_PARENT_TOP)
            view.layoutParams = lp
        }

        centerContainer?.let { view ->
            saveContainerLp(view)
            val lp = (view.layoutParams as? RelativeLayout.LayoutParams) ?: return@let
            lp.height = topHeightPx
            lp.removeRule(RelativeLayout.CENTER_IN_PARENT)
            lp.removeRule(RelativeLayout.CENTER_VERTICAL)
            lp.addRule(RelativeLayout.CENTER_HORIZONTAL)
            lp.addRule(RelativeLayout.ALIGN_PARENT_TOP)
            view.layoutParams = lp
        }

        rightContainer?.let { view ->
            saveContainerLp(view)
            val lp = (view.layoutParams as? RelativeLayout.LayoutParams) ?: return@let
            lp.height = topHeightPx
            lp.addRule(RelativeLayout.ALIGN_PARENT_TOP)
            lp.addRule(RelativeLayout.ALIGN_PARENT_END)
            view.layoutParams = lp
        }

        // 2. Setup Row 2 (Bottom Row)
        if (bottomRow == null) {
            bottomRow = LinearLayout(context).apply {
                tag = BOTTOM_ROW_TAG
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                clipChildren = false
                clipToPadding = false
            }
            val bottomLp = RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                bottomHeightPx
            ).apply {
                addRule(RelativeLayout.ALIGN_PARENT_TOP)
                topMargin = topHeightPx
            }
            contents.addView(bottomRow, bottomLp)
        } else {
            val lp = (bottomRow.layoutParams as? RelativeLayout.LayoutParams)
                ?: RelativeLayout.LayoutParams(RelativeLayout.LayoutParams.MATCH_PARENT, bottomHeightPx)
            if (lp.height != bottomHeightPx || lp.topMargin != topHeightPx) {
                lp.height = bottomHeightPx
                lp.topMargin = topHeightPx
                lp.addRule(RelativeLayout.ALIGN_PARENT_TOP)
                bottomRow.layoutParams = lp
            }
        }

        // 3. Notification icons placement
        if (notifArea != null) {
            if (pref.dualStatusBarNotificationRow == 1) {
                // Move notification icons to Bottom Row (full display width)
                if (notifArea.parent != bottomRow) {
                    val currentParent = notifArea.parent as? ViewGroup
                    if (currentParent != null) {
                        originalNotifParentMap[notifArea] = Pair(currentParent, notifArea.layoutParams)
                        currentParent.removeView(notifArea)
                        val lp = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.MATCH_PARENT
                        ).apply {
                            gravity = Gravity.START or Gravity.CENTER_VERTICAL
                        }
                        bottomRow.addView(notifArea, lp)
                    }
                }
            } else {
                // Preference is Top Row: restore to original parent if it was in bottomRow
                if (notifArea.parent == bottomRow) {
                    val original = originalNotifParentMap[notifArea]
                    if (original != null) {
                        bottomRow.removeView(notifArea)
                        original.first.addView(notifArea, original.second)
                    }
                }
            }
        }
    }

    private fun saveContainerLp(view: View) {
        if (!originalContainerLpMap.containsKey(view)) {
            val lp = view.layoutParams
            if (lp is RelativeLayout.LayoutParams) {
                originalContainerLpMap[view] = RelativeLayout.LayoutParams(lp)
            }
        }
    }

    private fun restoreContainerLp(view: View?) {
        if (view == null) return
        val original = originalContainerLpMap[view]
        if (original != null) {
            view.layoutParams = RelativeLayout.LayoutParams(original as RelativeLayout.LayoutParams)
        } else {
            (view.layoutParams as? RelativeLayout.LayoutParams)?.let { lp ->
                lp.height = ViewGroup.LayoutParams.MATCH_PARENT
                lp.removeRule(RelativeLayout.ALIGN_PARENT_TOP)
                view.layoutParams = lp
            }
        }
    }

    private fun getId(context: Context, name: String, fallback: Int): Int {
        val resId = context.resources.getIdentifier(name, "id", context.packageName)
        return if (resId != 0) resId else fallback
    }
}
