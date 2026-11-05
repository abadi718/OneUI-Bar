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
import com.oneuibar.common.StatusBarPosition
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

    private const val TAG_BOTTOM_ROW = "OneUIBar_DualStatusBar_BottomRow"
    private const val TAG_SLOT_LEFT_BOTTOM = "OneUIBar_Slot_Left_Bottom"
    private const val TAG_SLOT_CENTER_BOTTOM = "OneUIBar_Slot_Center_Bottom"
    private const val TAG_SLOT_RIGHT_BOTTOM = "OneUIBar_Slot_Right_Bottom"

    @Volatile
    var currentPreference: Preference = Preference()

    private var phoneStatusBarViewRef: WeakReference<ViewGroup>? = null
    private val originalParentsMap = WeakHashMap<View, Pair<ViewGroup, ViewGroup.LayoutParams>>()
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
            android.util.Log.e("OneUIBar", "applyDualStatusBarLayout error", t)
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
                val topHeightPx = (pref.dualStatusBarTopHeightDp * density).toInt()
                val bottomHeightPx = (pref.dualStatusBarBottomHeightDp * density).toInt()
                topHeightPx + bottomHeightPx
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
                val topHeightPx = (pref.dualStatusBarTopHeightDp * density).toInt()
                val bottomHeightPx = (pref.dualStatusBarBottomHeightDp * density).toInt()
                topHeightPx + bottomHeightPx
            }
        } catch (t: Throwable) {
            android.util.Log.e("OneUIBar", "applyDualStatusBarLayout error", t)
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
                            val topHeightPx = (pref.dualStatusBarTopHeightDp * density).toInt()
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
            android.util.Log.e("OneUIBar", "applyDualStatusBarLayout error", t)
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
            android.util.Log.e("OneUIBar", "applyDualStatusBarLayout error", t)
        }
    }

    fun applyDualStatusBarLayout(statusBarView: ViewGroup, pref: Preference) {
        try {
            val context = statusBarView.context ?: return
            val isPortrait = context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
            val density = context.resources.displayMetrics.density

            // Resolve Resource IDs dynamically with fallback to public One UI 8.5/9 IDs
            val contentsId = getId(context, "status_bar_contents", 0x7e0a0d58)
            val leftContainerId = getId(context, "status_bar_left_container", 0x7e0a0d5d)
            val centerContainerId = getId(context, "status_bar_center_container", 0x7e0a0d56)
            val rightContainerId = getId(context, "system_icon_area", 0x7e0a0e80)

            val contents = statusBarView.findViewById<ViewGroup>(contentsId) as? RelativeLayout ?: return
            val leftContainer = statusBarView.findViewById<ViewGroup>(leftContainerId)
            val centerContainer = statusBarView.findViewById<ViewGroup>(centerContainerId)
            val rightContainer = statusBarView.findViewById<ViewGroup>(rightContainerId)

            var bottomRow = contents.findViewWithTag<RelativeLayout>(TAG_BOTTOM_ROW)

            if (!pref.enableDualStatusBar || !isPortrait) {
                // Restore Single Status Bar layout: return all items to stock parents
                restoreAllViews()

                // Remove custom bottom row
                bottomRow?.let { contents.removeView(it) }

                // Restore native Row 1 containers layout parameters
                restoreContainerLp(leftContainer)
                restoreContainerLp(centerContainer)
                restoreContainerLp(rightContainer)
                return
            }

            // --- DUAL STATUS BAR ACTIVE ---
            val topHeightPx = (pref.dualStatusBarTopHeightDp * density).toInt()
            val bottomHeightPx = (pref.dualStatusBarBottomHeightDp * density).toInt()

            // 1. Constrain Samsung native Row 1 containers
            leftContainer?.let { view ->
                saveContainerLp(view)
                val lp = (view.layoutParams as? RelativeLayout.LayoutParams) ?: return@let
                lp.height = topHeightPx
                lp.topMargin = 0
                lp.addRule(RelativeLayout.ALIGN_PARENT_TOP)
                view.layoutParams = lp
            }

            centerContainer?.let { view ->
                saveContainerLp(view)
                val lp = (view.layoutParams as? RelativeLayout.LayoutParams) ?: return@let
                lp.height = topHeightPx
                lp.topMargin = 0
                lp.removeRule(RelativeLayout.CENTER_IN_PARENT)
                lp.removeRule(RelativeLayout.CENTER_VERTICAL)
                lp.addRule(RelativeLayout.CENTER_HORIZONTAL)
                lp.addRule(RelativeLayout.ALIGN_PARENT_TOP)
                view.layoutParams = lp
            }

            // 2. Position Status Icons (system_icon_area):
            // IMPORTANT: Never detach system_icon_area from status_bar_contents!
            // Adjust its RelativeLayout.LayoutParams to move between Row 1 and Row 2.
            rightContainer?.let { view ->
                saveContainerLp(view)
                val lp = (view.layoutParams as? RelativeLayout.LayoutParams) ?: return@let
                val isRow2 = isRow2Position(pref.statusIconsPosition)
                val isLeft = isLeftPosition(pref.statusIconsPosition)

                if (isRow2) {
                    lp.height = bottomHeightPx
                    lp.topMargin = topHeightPx
                } else {
                    lp.height = topHeightPx
                    lp.topMargin = 0
                }
                lp.addRule(RelativeLayout.ALIGN_PARENT_TOP)
                if (isLeft) {
                    lp.removeRule(RelativeLayout.ALIGN_PARENT_END)
                    lp.addRule(RelativeLayout.ALIGN_PARENT_START)
                } else {
                    lp.removeRule(RelativeLayout.ALIGN_PARENT_START)
                    lp.addRule(RelativeLayout.ALIGN_PARENT_END)
                }
                view.layoutParams = lp
            }

            // 3. Setup Row 2 (Bottom Row) Container
            if (bottomRow == null) {
                bottomRow = RelativeLayout(context).apply {
                    tag = TAG_BOTTOM_ROW
                    clipChildren = false
                    clipToPadding = false
                    val lp = RelativeLayout.LayoutParams(
                        RelativeLayout.LayoutParams.MATCH_PARENT,
                        bottomHeightPx
                    ).apply {
                        addRule(RelativeLayout.ALIGN_PARENT_TOP)
                        topMargin = topHeightPx
                    }
                    layoutParams = lp
                }
                contents.addView(bottomRow)
                setupBottomRowSlots(context, bottomRow)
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

            val bottomLeftSlot = bottomRow.findViewWithTag<LinearLayout>(TAG_SLOT_LEFT_BOTTOM)
            val bottomCenterSlot = bottomRow.findViewWithTag<LinearLayout>(TAG_SLOT_CENTER_BOTTOM)
            val bottomRightSlot = bottomRow.findViewWithTag<LinearLayout>(TAG_SLOT_RIGHT_BOTTOM)

            // 4. Position Clock:
            // Target left_clock_container (0x7e0a06d6) which contains the clock View
            val leftClockContainer = statusBarView.findViewById<ViewGroup>(getId(context, "left_clock_container", 0x7e0a06d6))
            if (leftClockContainer != null) {
                val clockPos = pref.clockPosition
                if (isRow2Position(clockPos)) {
                    val target = when {
                        isRightPosition(clockPos) -> bottomRightSlot
                        isCenterPosition(clockPos) -> bottomCenterSlot
                        else -> bottomLeftSlot
                    }
                    if (target != null) {
                        moveViewToTarget(leftClockContainer, target)
                    }
                } else {
                    // Restore to native parent in Row 1 (status_bar_left_container)
                    restoreViewToOriginalParent(leftClockContainer)
                }
            }

            // 5. Position Ongoing Call Chip:
            var ongoingCall = statusBarView.findViewById<View>(getId(context, "samsung_ongoing_activity_chip_container", 0x7e0a0b26))
            if (ongoingCall == null) {
                ongoingCall = statusBarView.findViewById<View>(getId(context, "ongoing_activity_chip_primary", 0x7e0a0924))
            }
            if (ongoingCall != null) {
                val callPos = pref.ongoingCallPosition
                if (isRow2Position(callPos)) {
                    val target = when {
                        isRightPosition(callPos) -> bottomRightSlot
                        isCenterPosition(callPos) -> bottomCenterSlot
                        else -> bottomLeftSlot
                    }
                    if (target != null) {
                        moveViewToTarget(ongoingCall, target)
                    }
                } else {
                    // Restore to native parent in Row 1
                    restoreViewToOriginalParent(ongoingCall)
                }
            }

            // 6. Position Current Notifications:
            val notifArea = statusBarView.findViewById<View>(getId(context, "notification_icon_area", 0x7e0a08ec))
            if (notifArea != null) {
                val notifPos = pref.notificationPosition
                if (isRow2Position(notifPos)) {
                    val target = when {
                        isRightPosition(notifPos) -> bottomRightSlot
                        isCenterPosition(notifPos) -> bottomCenterSlot
                        else -> bottomLeftSlot
                    }
                    if (target != null) {
                        moveViewToTarget(notifArea, target)
                    }
                } else {
                    // Restore to native parent in Row 1 (start_side_notif_and_chip_container)
                    restoreViewToOriginalParent(notifArea)
                }
            }
        } catch (t: Throwable) {
            android.util.Log.e("OneUIBar", "applyDualStatusBarLayout error", t)
        }
    }

    private fun setupBottomRowSlots(context: Context, row: RelativeLayout) {
        val leftSlot = LinearLayout(context).apply {
            tag = TAG_SLOT_LEFT_BOTTOM
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            val lp = RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.MATCH_PARENT
            ).apply {
                addRule(RelativeLayout.ALIGN_PARENT_START)
                addRule(RelativeLayout.CENTER_VERTICAL)
            }
            layoutParams = lp
        }
        row.addView(leftSlot)

        val centerSlot = LinearLayout(context).apply {
            tag = TAG_SLOT_CENTER_BOTTOM
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
            val lp = RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.MATCH_PARENT
            ).apply {
                addRule(RelativeLayout.CENTER_HORIZONTAL)
                addRule(RelativeLayout.CENTER_VERTICAL)
            }
            layoutParams = lp
        }
        row.addView(centerSlot)

        val rightSlot = LinearLayout(context).apply {
            tag = TAG_SLOT_RIGHT_BOTTOM
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            val lp = RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.MATCH_PARENT
            ).apply {
                addRule(RelativeLayout.ALIGN_PARENT_END)
                addRule(RelativeLayout.CENTER_VERTICAL)
            }
            layoutParams = lp
        }
        row.addView(rightSlot)
    }

    private fun isRow2Position(position: Int): Boolean {
        return position == StatusBarPosition.LEFT_BOTTOM ||
                position == StatusBarPosition.CENTER_BOTTOM ||
                position == StatusBarPosition.RIGHT_BOTTOM
    }

    private fun isRightPosition(position: Int): Boolean {
        return position == StatusBarPosition.RIGHT_TOP ||
                position == StatusBarPosition.RIGHT_BOTTOM ||
                position == StatusBarPosition.RIGHT_FULL_CENTER
    }

    private fun isCenterPosition(position: Int): Boolean {
        return position == StatusBarPosition.CENTER_TOP ||
                position == StatusBarPosition.CENTER_BOTTOM ||
                position == StatusBarPosition.CENTER_FULL_CENTER
    }

    private fun isLeftPosition(position: Int): Boolean {
        return position == StatusBarPosition.LEFT_TOP ||
                position == StatusBarPosition.LEFT_BOTTOM ||
                position == StatusBarPosition.LEFT_FULL_CENTER
    }

    private fun moveViewToTarget(view: View, targetSlot: ViewGroup) {
        if (view.parent != targetSlot) {
            val currentParent = view.parent as? ViewGroup
            if (currentParent != null) {
                if (!originalParentsMap.containsKey(view)) {
                    originalParentsMap[view] = Pair(currentParent, view.layoutParams)
                }
                currentParent.removeView(view)
            }
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            ).apply {
                gravity = Gravity.CENTER_VERTICAL
            }
            targetSlot.addView(view, lp)
        }
    }

    private fun restoreViewToOriginalParent(view: View) {
        val original = originalParentsMap[view] ?: return
        val (originalParent, originalLp) = original
        if (view.parent != originalParent) {
            (view.parent as? ViewGroup)?.removeView(view)
            if (view.parent == null) {
                originalParent.addView(view, originalLp)
            }
            originalParentsMap.remove(view)
        }
    }

    private fun restoreAllViews() {
        val entries = originalParentsMap.entries.toList()
        for (entry in entries) {
            val view = entry.key
            val (originalParent, originalLp) = entry.value
            if (view.parent != originalParent) {
                (view.parent as? ViewGroup)?.removeView(view)
                if (view.parent == null) {
                    originalParent.addView(view, originalLp)
                }
            }
        }
        originalParentsMap.clear()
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
                lp.topMargin = 0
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
