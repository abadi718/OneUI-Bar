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

    private const val TAG_ROW1 = "OneUIBar_Row1_Container"
    private const val TAG_ROW2 = "OneUIBar_Row2_Container"
    private const val TAG_FULL = "OneUIBar_Full_Container"

    private const val TAG_SLOT_LEFT_TOP = "slot_left_top"
    private const val TAG_SLOT_CENTER_TOP = "slot_center_top"
    private const val TAG_SLOT_RIGHT_TOP = "slot_right_top"

    private const val TAG_SLOT_LEFT_BOTTOM = "slot_left_bottom"
    private const val TAG_SLOT_CENTER_BOTTOM = "slot_center_bottom"
    private const val TAG_SLOT_RIGHT_BOTTOM = "slot_right_bottom"

    private const val TAG_SLOT_LEFT_FULL = "slot_left_full"
    private const val TAG_SLOT_CENTER_FULL = "slot_center_full"
    private const val TAG_SLOT_RIGHT_FULL = "slot_right_full"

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
        val clockId = getId(context, "clock", 0x7e0a02ef)
        val ongoingCallChipId = getId(context, "samsung_ongoing_activity_chip_container", 0x7e0a0b26)
        val ongoingCallPrimaryId = getId(context, "ongoing_activity_chip_primary", 0x7e0a0924)

        val contents = statusBarView.findViewById<ViewGroup>(contentsId) as? RelativeLayout ?: return
        val leftContainer = statusBarView.findViewById<ViewGroup>(leftContainerId)
        val centerContainer = statusBarView.findViewById<ViewGroup>(centerContainerId)
        val rightContainer = statusBarView.findViewById<ViewGroup>(rightContainerId)

        // Find the 4 target views
        val clockView = statusBarView.findViewById<View>(clockId)
        var ongoingCallView = statusBarView.findViewById<View>(ongoingCallChipId)
        if (ongoingCallView == null) {
            ongoingCallView = statusBarView.findViewById<View>(ongoingCallPrimaryId)
        }
        val notifArea = statusBarView.findViewById<View>(notifAreaId)
        val statusIconsView = statusBarView.findViewById<View>(rightContainerId)

        var row1Container = contents.findViewWithTag<RelativeLayout>(TAG_ROW1)
        var row2Container = contents.findViewWithTag<RelativeLayout>(TAG_ROW2)
        var fullContainer = contents.findViewWithTag<RelativeLayout>(TAG_FULL)

        if (!pref.enableDualStatusBar || !isPortrait) {
            // Restore Single Status Bar layout: return all items to stock parents
            restoreAllViewsToOriginalParents()

            // Remove custom containers
            row1Container?.let { contents.removeView(it) }
            row2Container?.let { contents.removeView(it) }
            fullContainer?.let { contents.removeView(it) }

            // Restore Row 1 containers layout parameters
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
        val totalHeightPx = topHeightPx + bottomHeightPx

        // 1. Constrain Samsung native Row 1 containers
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

        // 2. Build or update Slot Containers in contents
        if (row1Container == null) {
            row1Container = createRowContainer(context, TAG_ROW1, topHeightPx, 0)
            contents.addView(row1Container)
            buildSlotsForRow(context, row1Container, TAG_SLOT_LEFT_TOP, TAG_SLOT_CENTER_TOP, TAG_SLOT_RIGHT_TOP)
        } else {
            updateRowContainer(row1Container, topHeightPx, 0)
        }

        if (row2Container == null) {
            row2Container = createRowContainer(context, TAG_ROW2, bottomHeightPx, topHeightPx)
            contents.addView(row2Container)
            buildSlotsForRow(context, row2Container, TAG_SLOT_LEFT_BOTTOM, TAG_SLOT_CENTER_BOTTOM, TAG_SLOT_RIGHT_BOTTOM)
        } else {
            updateRowContainer(row2Container, bottomHeightPx, topHeightPx)
        }

        if (fullContainer == null) {
            fullContainer = createRowContainer(context, TAG_FULL, totalHeightPx, 0)
            contents.addView(fullContainer)
            buildSlotsForRow(context, fullContainer, TAG_SLOT_LEFT_FULL, TAG_SLOT_CENTER_FULL, TAG_SLOT_RIGHT_FULL)
        } else {
            updateRowContainer(fullContainer, totalHeightPx, 0)
        }

        // 3. Place each of the 4 requested items in their designated slots
        val targetMap = mapOf(
            clockView to pref.clockPosition,
            ongoingCallView to pref.ongoingCallPosition,
            notifArea to pref.notificationPosition,
            statusIconsView to pref.statusIconsPosition
        )

        targetMap.forEach { (view, position) ->
            if (view != null) {
                val targetSlot = getSlotForPosition(position, row1Container, row2Container, fullContainer)
                if (targetSlot != null) {
                    placeViewInSlot(view, targetSlot)
                }
            }
        }
    }

    private fun createRowContainer(context: Context, tag: String, height: Int, topMargin: Int): RelativeLayout {
        return RelativeLayout(context).apply {
            this.tag = tag
            clipChildren = false
            clipToPadding = false
            val lp = RelativeLayout.LayoutParams(RelativeLayout.LayoutParams.MATCH_PARENT, height).apply {
                addRule(RelativeLayout.ALIGN_PARENT_TOP)
                this.topMargin = topMargin
            }
            layoutParams = lp
        }
    }

    private fun updateRowContainer(container: RelativeLayout, height: Int, topMargin: Int) {
        (container.layoutParams as? RelativeLayout.LayoutParams)?.let { lp ->
            if (lp.height != height || lp.topMargin != topMargin) {
                lp.height = height
                lp.topMargin = topMargin
                container.layoutParams = lp
            }
        }
    }

    private fun buildSlotsForRow(
        context: Context,
        row: RelativeLayout,
        leftTag: String,
        centerTag: String,
        rightTag: String
    ) {
        // Left Slot
        val leftSlot = LinearLayout(context).apply {
            tag = leftTag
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

        // Center Slot
        val centerSlot = LinearLayout(context).apply {
            tag = centerTag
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

        // Right Slot
        val rightSlot = LinearLayout(context).apply {
            tag = rightTag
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

    private fun getSlotForPosition(
        position: Int,
        row1: RelativeLayout,
        row2: RelativeLayout,
        full: RelativeLayout
    ): ViewGroup? {
        val tag = when (position) {
            StatusBarPosition.LEFT_TOP -> TAG_SLOT_LEFT_TOP
            StatusBarPosition.LEFT_FULL_CENTER -> TAG_SLOT_LEFT_FULL
            StatusBarPosition.LEFT_BOTTOM -> TAG_SLOT_LEFT_BOTTOM
            StatusBarPosition.CENTER_TOP -> TAG_SLOT_CENTER_TOP
            StatusBarPosition.CENTER_FULL_CENTER -> TAG_SLOT_CENTER_FULL
            StatusBarPosition.CENTER_BOTTOM -> TAG_SLOT_CENTER_BOTTOM
            StatusBarPosition.RIGHT_TOP -> TAG_SLOT_RIGHT_TOP
            StatusBarPosition.RIGHT_FULL_CENTER -> TAG_SLOT_RIGHT_FULL
            StatusBarPosition.RIGHT_BOTTOM -> TAG_SLOT_RIGHT_BOTTOM
            else -> TAG_SLOT_LEFT_TOP
        }

        return when (position) {
            StatusBarPosition.LEFT_TOP, StatusBarPosition.CENTER_TOP, StatusBarPosition.RIGHT_TOP ->
                row1.findViewWithTag(tag)
            StatusBarPosition.LEFT_BOTTOM, StatusBarPosition.CENTER_BOTTOM, StatusBarPosition.RIGHT_BOTTOM ->
                row2.findViewWithTag(tag)
            else -> full.findViewWithTag(tag)
        }
    }

    private fun placeViewInSlot(view: View, targetSlot: ViewGroup) {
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

    private fun restoreAllViewsToOriginalParents() {
        originalParentsMap.forEach { (view, pair) ->
            val (originalParent, originalLp) = pair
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
