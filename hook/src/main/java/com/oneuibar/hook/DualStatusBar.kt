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

    private const val TAG = "OneUIBar"
    private const val TAG_BOTTOM_ROW = "OneUIBar_DualStatusBar_BottomRow"
    private const val TAG_SLOT_LEFT_BOTTOM = "OneUIBar_Slot_Left_Bottom"
    private const val TAG_SLOT_CENTER_BOTTOM = "OneUIBar_Slot_Center_Bottom"
    private const val TAG_SLOT_RIGHT_BOTTOM = "OneUIBar_Slot_Right_Bottom"

    @Volatile
    var currentPreference: Preference = Preference()

    // Pre-calculated cached pixel heights (Zero float math and zero overhead in hot paths)
    @Volatile
    var cachedDensity: Float = 0f
    @Volatile
    var cachedTopHeightPx: Int = 0
    @Volatile
    var cachedBottomHeightPx: Int = 0
    @Volatile
    var cachedTotalHeightPx: Int = 0

    // Cached resource IDs (Resolved once, eliminating repeated Resources.getIdentifier scans)
    private var idContents: Int = 0
    private var idLeftContainer: Int = 0
    private var idCenterContainer: Int = 0
    private var idRightContainer: Int = 0
    private var idLeftClockContainer: Int = 0
    private var idNowBarChipContainer: Int = 0
    private var idNowBarChipPrimary: Int = 0
    private var idNotifArea: Int = 0

    // Layout memoization to prevent layout thrashing and feedback loops
    private data class AppliedState(
        val enabled: Boolean,
        val isPortrait: Boolean,
        val topHeightPx: Int,
        val bottomHeightPx: Int,
        val nowBarPos: Int,
        val notifPos: Int,
        val iconsPos: Int,
        val statusBarViewHash: Int
    )

    @Volatile
    private var lastAppliedState: AppliedState? = null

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
                        val viewContext = statusBarView.context ?: return@let
                        updateCachedHeights(viewContext, newPref)
                        lastAppliedState = null // Invalidate state cache to force live re-application

                        statusBarView.post {
                            val isPortrait = viewContext.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                            applyDualStatusBarLayout(statusBarView, currentPreference, isPortrait)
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
            android.util.Log.e(TAG, "registerPreferenceReceiver error", t)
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
                val pref = currentPreference
                if (!pref.enableDualStatusBar) return@intercept originalHeight

                val context = chain.args[0] as? Context ?: return@intercept originalHeight
                val orientation = context.resources.configuration.orientation
                if (orientation != Configuration.ORIENTATION_PORTRAIT) return@intercept originalHeight

                if (cachedTotalHeightPx > 0) cachedTotalHeightPx else originalHeight
            }

            xposedModule.hook(
                systemBarUtilsClass.getDeclaredMethod(
                    "getStatusBarHeightForRotation",
                    Context::class.java,
                    Int::class.javaPrimitiveType
                )
            ).intercept { chain ->
                val originalHeight = chain.proceed() as Int
                val pref = currentPreference
                if (!pref.enableDualStatusBar) return@intercept originalHeight

                val rotation = chain.args[1] as Int
                // Surface.ROTATION_0 = 0, Surface.ROTATION_180 = 2 (Portrait)
                if (rotation != Surface.ROTATION_0 && rotation != Surface.ROTATION_180) {
                    return@intercept originalHeight
                }

                if (cachedTotalHeightPx > 0) cachedTotalHeightPx else originalHeight
            }
        } catch (t: Throwable) {
            android.util.Log.e(TAG, "hookSystemBarUtils error", t)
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

                if (gardenName == "PhoneStatusBarViewController") {
                    try {
                        val gardenView = gardener.reflect["gardenView"]
                        val statusBarView = (gardenView?.reflect?.get("mView") as? ViewGroup)
                            ?: (gardener.reflect["heightContainer"] as? ViewGroup)
                        val context = statusBarView?.context

                        if (context != null) {
                            ensureResourceIds(context)
                            updateCachedHeights(context, pref)
                            val isPortrait = context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

                            if (pref.enableDualStatusBar && isPortrait) {
                                model.reflect["totalHeight"] = cachedTotalHeightPx
                            }

                            phoneStatusBarViewRef = WeakReference(statusBarView)
                            // BATTERY OPTIMIZATION: Only apply if configuration / settings actually changed!
                            // Never trigger redundant layouts or layoutParams updates inside updateGarden!
                            applyDualStatusBarLayoutIfDirty(statusBarView, pref, isPortrait)
                        }
                    } catch (t: Throwable) {
                        xlog(t)
                    }
                }

                chain.proceed()
            }
        } catch (t: Throwable) {
            android.util.Log.e(TAG, "hookIndicatorGardener error", t)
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
                        val context = statusBarView.context
                        if (context != null) {
                            ensureResourceIds(context)
                            updateCachedHeights(context, currentPreference)
                            val isPortrait = context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                            applyDualStatusBarLayout(statusBarView, currentPreference, isPortrait)
                        }
                    }
                } catch (t: Throwable) {
                    xlog(t)
                }
                result
            }
        } catch (t: Throwable) {
            android.util.Log.e(TAG, "hookPhoneStatusBarViewController error", t)
        }
    }

    private fun updateCachedHeights(context: Context, pref: Preference) {
        val density = context.resources.displayMetrics.density
        cachedDensity = density
        val topPx = (pref.dualStatusBarTopHeightDp * density).toInt()
        val bottomPx = (pref.dualStatusBarBottomHeightDp * density).toInt()
        cachedTopHeightPx = topPx
        cachedBottomHeightPx = bottomPx
        cachedTotalHeightPx = topPx + bottomPx
    }

    private fun ensureResourceIds(context: Context) {
        if (idContents != 0) return
        idContents = getId(context, "status_bar_contents", 0x7e0a0d58)
        idLeftContainer = getId(context, "status_bar_left_container", 0x7e0a0d5d)
        idCenterContainer = getId(context, "status_bar_center_container", 0x7e0a0d56)
        idRightContainer = getId(context, "system_icon_area", 0x7e0a0e80)
        idLeftClockContainer = getId(context, "left_clock_container", 0x7e0a06d6)
        idNowBarChipContainer = getId(context, "samsung_ongoing_activity_chip_container", 0x7e0a0b26)
        idNowBarChipPrimary = getId(context, "ongoing_activity_chip_primary", 0x7e0a0924)
        idNotifArea = getId(context, "notification_icon_area", 0x7e0a08ec)
    }

    private fun applyDualStatusBarLayoutIfDirty(
        statusBarView: ViewGroup,
        pref: Preference,
        isPortrait: Boolean
    ) {
        val viewHash = System.identityHashCode(statusBarView)
        val currentState = AppliedState(
            enabled = pref.enableDualStatusBar,
            isPortrait = isPortrait,
            topHeightPx = cachedTopHeightPx,
            bottomHeightPx = cachedBottomHeightPx,
            nowBarPos = pref.nowBarPosition,
            notifPos = pref.notificationPosition,
            iconsPos = pref.statusIconsPosition,
            statusBarViewHash = viewHash
        )

        // If layout state has not changed, return immediately without touching views
        if (lastAppliedState == currentState) {
            // Check dynamic child views (Now Bar / Notifications) only if they need to be moved to Row 2
            // but are not yet in their target slot
            checkDynamicChildrenPlacement(statusBarView, pref)
            return
        }

        applyDualStatusBarLayout(statusBarView, pref, isPortrait)
        lastAppliedState = currentState
    }

    private fun checkDynamicChildrenPlacement(statusBarView: ViewGroup, pref: Preference) {
        if (!pref.enableDualStatusBar) return
        val contents = statusBarView.findViewById<ViewGroup>(idContents) as? RelativeLayout ?: return
        val bottomRow = contents.findViewWithTag<RelativeLayout>(TAG_BOTTOM_ROW) ?: return

        val bottomLeftSlot = bottomRow.findViewWithTag<LinearLayout>(TAG_SLOT_LEFT_BOTTOM)
        val bottomCenterSlot = bottomRow.findViewWithTag<LinearLayout>(TAG_SLOT_CENTER_BOTTOM)
        val bottomRightSlot = bottomRow.findViewWithTag<LinearLayout>(TAG_SLOT_RIGHT_BOTTOM)

        // Check Now Bar chip
        val nowBarPos = pref.nowBarPosition
        if (isRow2Position(nowBarPos)) {
            val target = when {
                isRightPosition(nowBarPos) -> bottomRightSlot
                isCenterPosition(nowBarPos) -> bottomCenterSlot
                else -> bottomLeftSlot
            }
            if (target != null) {
                var nowBarView = statusBarView.findViewById<View>(idNowBarChipContainer)
                if (nowBarView == null) {
                    nowBarView = statusBarView.findViewById<View>(idNowBarChipPrimary)
                }
                if (nowBarView != null && nowBarView.parent !== target) {
                    moveViewToTarget(nowBarView, target)
                }
            }
        }

        // Check Notifications Area
        val notifPos = pref.notificationPosition
        if (isRow2Position(notifPos)) {
            val target = when {
                isRightPosition(notifPos) -> bottomRightSlot
                isCenterPosition(notifPos) -> bottomCenterSlot
                else -> bottomLeftSlot
            }
            if (target != null) {
                val notifArea = statusBarView.findViewById<View>(idNotifArea)
                if (notifArea != null && notifArea.parent !== target) {
                    moveViewToTarget(notifArea, target)
                }
            }
        }
    }

    fun applyDualStatusBarLayout(
        statusBarView: ViewGroup,
        pref: Preference,
        isPortrait: Boolean
    ) {
        try {
            val context = statusBarView.context ?: return
            ensureResourceIds(context)
            updateCachedHeights(context, pref)

            val contents = statusBarView.findViewById<ViewGroup>(idContents) as? RelativeLayout ?: return
            val leftContainer = statusBarView.findViewById<ViewGroup>(idLeftContainer)
            val centerContainer = statusBarView.findViewById<ViewGroup>(idCenterContainer)
            val rightContainer = statusBarView.findViewById<ViewGroup>(idRightContainer)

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
            val topHeightPx = cachedTopHeightPx
            val bottomHeightPx = cachedBottomHeightPx

            // 1. Constrain Samsung native Row 1 containers (Guarded against layout thrashing)
            updateContainerLpIfNeeded(
                view = leftContainer,
                targetHeight = topHeightPx,
                targetTopMargin = 0,
                centerHorizontal = false,
                alignStart = true,
                alignEnd = false
            )

            updateContainerLpIfNeeded(
                view = centerContainer,
                targetHeight = topHeightPx,
                targetTopMargin = 0,
                centerHorizontal = true,
                alignStart = false,
                alignEnd = false
            )

            // 2. Position Status Icons (system_icon_area):
            // IMPORTANT: Never detach system_icon_area from status_bar_contents!
            val isIconsRow2 = isRow2Position(pref.statusIconsPosition)
            val isIconsLeft = isLeftPosition(pref.statusIconsPosition)
            updateContainerLpIfNeeded(
                view = rightContainer,
                targetHeight = if (isIconsRow2) bottomHeightPx else topHeightPx,
                targetTopMargin = if (isIconsRow2) topHeightPx else 0,
                centerHorizontal = false,
                alignStart = isIconsLeft,
                alignEnd = !isIconsLeft
            )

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

            // 4. Clock is intentionally kept 100% stock native in Row 1
            val leftClockContainer = statusBarView.findViewById<ViewGroup>(idLeftClockContainer)
            if (leftClockContainer != null) {
                restoreViewToOriginalParent(leftClockContainer)
            }

            // 5. Position Now Bar (Ongoing Call, Media, Live Activity Chip):
            var nowBarView = statusBarView.findViewById<View>(idNowBarChipContainer)
            if (nowBarView == null) {
                nowBarView = statusBarView.findViewById<View>(idNowBarChipPrimary)
            }
            if (nowBarView != null) {
                val nowBarPos = pref.nowBarPosition
                if (isRow2Position(nowBarPos)) {
                    val target = when {
                        isRightPosition(nowBarPos) -> bottomRightSlot
                        isCenterPosition(nowBarPos) -> bottomCenterSlot
                        else -> bottomLeftSlot
                    }
                    if (target != null) {
                        moveViewToTarget(nowBarView, target)
                    }
                } else {
                    restoreViewToOriginalParent(nowBarView)
                }
            }

            // 6. Position Current Notifications:
            val notifArea = statusBarView.findViewById<View>(idNotifArea)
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
                    restoreViewToOriginalParent(notifArea)
                }
            }
        } catch (t: Throwable) {
            android.util.Log.e(TAG, "applyDualStatusBarLayout error", t)
        }
    }

    private fun updateContainerLpIfNeeded(
        view: View?,
        targetHeight: Int,
        targetTopMargin: Int,
        centerHorizontal: Boolean,
        alignStart: Boolean,
        alignEnd: Boolean
    ) {
        if (view == null) return
        val lp = view.layoutParams as? RelativeLayout.LayoutParams ?: return
        saveContainerLp(view)

        val rules = lp.rules
        val hasAlignTop = rules[RelativeLayout.ALIGN_PARENT_TOP] != 0
        val hasCenterHoriz = rules[RelativeLayout.CENTER_HORIZONTAL] != 0
        val hasAlignStart = rules[RelativeLayout.ALIGN_PARENT_START] != 0
        val hasAlignEnd = rules[RelativeLayout.ALIGN_PARENT_END] != 0

        val heightMatches = lp.height == targetHeight
        val marginMatches = lp.topMargin == targetTopMargin
        val alignTopMatches = hasAlignTop
        val centerMatches = hasCenterHoriz == centerHorizontal
        val startMatches = hasAlignStart == alignStart
        val endMatches = hasAlignEnd == alignEnd

        // BATTERY OPTIMIZATION:
        // If layout params are already identical, NEVER call view.layoutParams = lp!
        // Calling setLayoutParams triggers requestLayout() on the whole hierarchy.
        if (heightMatches && marginMatches && alignTopMatches && centerMatches && startMatches && endMatches) {
            return
        }

        lp.height = targetHeight
        lp.topMargin = targetTopMargin
        lp.addRule(RelativeLayout.ALIGN_PARENT_TOP)

        if (centerHorizontal) {
            lp.removeRule(RelativeLayout.CENTER_IN_PARENT)
            lp.removeRule(RelativeLayout.CENTER_VERTICAL)
            lp.addRule(RelativeLayout.CENTER_HORIZONTAL)
        } else {
            lp.removeRule(RelativeLayout.CENTER_HORIZONTAL)
        }

        if (alignStart) {
            lp.removeRule(RelativeLayout.ALIGN_PARENT_END)
            lp.addRule(RelativeLayout.ALIGN_PARENT_START)
        } else {
            lp.removeRule(RelativeLayout.ALIGN_PARENT_START)
        }

        if (alignEnd) {
            lp.removeRule(RelativeLayout.ALIGN_PARENT_START)
            lp.addRule(RelativeLayout.ALIGN_PARENT_END)
        } else {
            lp.removeRule(RelativeLayout.ALIGN_PARENT_END)
        }

        view.layoutParams = lp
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
        if (view.parent === targetSlot) return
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

    private fun restoreViewToOriginalParent(view: View) {
        val original = originalParentsMap[view] ?: return
        val (originalParent, originalLp) = original
        if (view.parent !== originalParent) {
            (view.parent as? ViewGroup)?.removeView(view)
            if (view.parent == null) {
                originalParent.addView(view, originalLp)
            }
        }
        originalParentsMap.remove(view)
    }

    private fun restoreAllViews() {
        val entries = originalParentsMap.entries.toList()
        for (entry in entries) {
            val view = entry.key
            val (originalParent, originalLp) = entry.value
            if (view.parent !== originalParent) {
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
        if (original is RelativeLayout.LayoutParams) {
            val current = view.layoutParams as? RelativeLayout.LayoutParams
            if (current != null && (current.height != original.height || current.topMargin != original.topMargin)) {
                view.layoutParams = RelativeLayout.LayoutParams(original)
            }
        } else {
            (view.layoutParams as? RelativeLayout.LayoutParams)?.let { lp ->
                if (lp.height != ViewGroup.LayoutParams.MATCH_PARENT || lp.topMargin != 0) {
                    lp.height = ViewGroup.LayoutParams.MATCH_PARENT
                    lp.topMargin = 0
                    lp.removeRule(RelativeLayout.ALIGN_PARENT_TOP)
                    view.layoutParams = lp
                }
            }
        }
    }

    private fun getId(context: Context, name: String, fallback: Int): Int {
        val resId = context.resources.getIdentifier(name, "id", context.packageName)
        return if (resId != 0) resId else fallback
    }
}
