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
import com.oneuibar.hook.util.DEBUG
import com.oneuibar.hook.util.PreferenceProvider
import com.oneuibar.hook.util.afterAttach
import com.oneuibar.hook.util.xlog
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.lang.ref.WeakReference
import java.lang.reflect.Field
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

    @Volatile
    var isPortrait: Boolean = true

    // Pre-calculated cached pixel heights (Zero float math and zero overhead in hot paths)
    @Volatile
    var cachedDensity: Float = 0f
    @Volatile
    var cachedTopHeightPx: Int = 0
    @Volatile
    var cachedBottomHeightPx: Int = 0
    @Volatile
    var cachedTotalHeightPx: Int = 0

    // Statically cached reflection fields (Resolved once at init time, 0 runtime reflection lookups)
    private var fieldGardenName: Field? = null
    private var fieldGardenView: Field? = null
    private var fieldModelTotalHeight: Field? = null
    private var fieldInputPropsRotation: Field? = null
    private var fieldInputPropsDensity: Field? = null
    private var fieldViewControllerMView: Field? = null

    // Gardener caching to avoid repeated string comparisons
    private var cachedPhoneStatusBarGardener: Any? = null
    private var lastObservedRotation: Int = -1

    // Cached resource IDs (Resolved once, eliminating repeated Resources.getIdentifier scans)
    private var idFrameworkStatusBarHeight: Int = 0
    private var idFrameworkStatusBarHeightPortrait: Int = 0
    private var idSystemUIStatusBarHeight: Int = 0

    private var idContents: Int = 0
    private var idLeftContainer: Int = 0
    private var idCenterContainer: Int = 0
    private var idRightContainer: Int = 0
    private var idLeftClockContainer: Int = 0
    private var idNowBarChipContainer: Int = 0
    private var idNowBarChipPrimary: Int = 0
    private var idNotifArea: Int = 0

    // Fast primitive layout state tracking (Zero heap allocations during checks)
    private var lastAppliedEnabled: Boolean = false
    private var lastAppliedIsPortrait: Boolean = false
    private var lastAppliedTopHeightPx: Int = -1
    private var lastAppliedBottomHeightPx: Int = -1
    private var lastAppliedNowBarPos: Int = -1
    private var lastAppliedNotifPos: Int = -1
    private var lastAppliedIconsPos: Int = -1
    private var lastAppliedViewHash: Int = 0

    // Dynamic placement flags to eliminate repeated DFS tree traversals
    private var isNowBarInTargetSlot: Boolean = false
    private var isReceiverRegistered: Boolean = false

    // View references
    private var phoneStatusBarViewRef: WeakReference<ViewGroup>? = null
    private var bottomRowRef: WeakReference<RelativeLayout>? = null
    private var slotLeftBottomRef: WeakReference<LinearLayout>? = null
    private var slotCenterBottomRef: WeakReference<LinearLayout>? = null
    private var slotRightBottomRef: WeakReference<LinearLayout>? = null
    private var nowBarViewRef: WeakReference<View>? = null
    private var notifAreaRef: WeakReference<View>? = null

    private val originalParentsMap = WeakHashMap<View, Pair<ViewGroup, ViewGroup.LayoutParams>>()
    private val originalContainerLpMap = WeakHashMap<View, ViewGroup.LayoutParams>()

    context(xposedModule: XposedModule, param: XposedModuleInterface.PackageReadyParam)
    fun init(initialPreference: Preference) = afterAttach {
        if (param.packageName != Package.SYSTEMUI) return@afterAttach
        currentPreference = initialPreference

        // Initialize resource IDs and cached heights immediately
        ensureResourceIds(this)
        updateCachedHeights(this, initialPreference)
        val port = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        isPortrait = port

        // Register broadcast listener for live settings updates without reboot
        registerPreferenceReceiver(this)

        // 1. Hook SystemBarUtils to resize the status bar window in WindowManager & insets
        hookSystemBarUtils()

        // 2. Hook Resources.getDimensionPixelSize to return expanded height for status_bar_height
        hookResources()

        // 3. Hook Samsung's IndicatorBasicGardener to handle layout & dimension changes
        hookIndicatorGardener()

        // 4. Hook PhoneStatusBarViewController to attach and configure dual rows
        hookPhoneStatusBarViewController()

        // 5. Hook PhoneStatusBarView.onConfigurationChanged to handle rotation cleanly
        hookPhoneStatusBarView()
    }

    context(xposedModule: XposedModule)
    private fun registerPreferenceReceiver(context: Context) {
        if (isReceiverRegistered) return
        isReceiverRegistered = true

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
                        val port = viewContext.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                        isPortrait = port

                        statusBarView.post {
                            enforceDualStatusBarBounds(statusBarView, currentPreference, port)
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
            if (DEBUG) android.util.Log.e(TAG, "registerPreferenceReceiver error", t)
        }
    }

    context(xposedModule: XposedModule, param: XposedModuleInterface.PackageReadyParam)
    private fun hookSystemBarUtils() {
        try {
            val systemBarUtilsClass = param.classLoader.loadClass("com.android.internal.policy.SystemBarUtils")

            xposedModule.hook(
                systemBarUtilsClass.getDeclaredMethod("getStatusBarHeight", Context::class.java)
            ).intercept { chain ->
                val pref = currentPreference
                if (!pref.enableDualStatusBar) return@intercept chain.proceed()

                val context = chain.args[0] as? Context ?: return@intercept chain.proceed()
                val port = context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                if (port && cachedTotalHeightPx > 0) {
                    return@intercept cachedTotalHeightPx
                }
                chain.proceed()
            }

            xposedModule.hook(
                systemBarUtilsClass.getDeclaredMethod(
                    "getStatusBarHeightForRotation",
                    Context::class.java,
                    Int::class.javaPrimitiveType
                )
            ).intercept { chain ->
                val pref = currentPreference
                if (!pref.enableDualStatusBar) return@intercept chain.proceed()

                val rotation = chain.args[1] as Int
                val port = (rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180)
                if (port && cachedTotalHeightPx > 0) {
                    return@intercept cachedTotalHeightPx
                }
                chain.proceed()
            }
        } catch (t: Throwable) {
            if (DEBUG) android.util.Log.e(TAG, "hookSystemBarUtils error", t)
        }
    }

    context(xposedModule: XposedModule, param: XposedModuleInterface.PackageReadyParam)
    private fun hookResources() {
        try {
            val resourcesClass = param.classLoader.loadClass("android.content.res.Resources")
            xposedModule.hook(
                resourcesClass.getDeclaredMethod("getDimensionPixelSize", Int::class.javaPrimitiveType)
            ).intercept { chain ->
                val resId = chain.args[0] as Int
                if (resId != 0 && (resId == idFrameworkStatusBarHeight ||
                                    resId == idFrameworkStatusBarHeightPortrait ||
                                    resId == idSystemUIStatusBarHeight)) {
                    val pref = currentPreference
                    if (pref.enableDualStatusBar) {
                        val res = chain.thisObject as? android.content.res.Resources
                        val port = res?.configuration?.orientation == Configuration.ORIENTATION_PORTRAIT
                        if (port && cachedTotalHeightPx > 0) {
                            return@intercept cachedTotalHeightPx
                        }
                    }
                }
                chain.proceed()
            }
        } catch (t: Throwable) {
            if (DEBUG) android.util.Log.e(TAG, "hookResources error", t)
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

            // Static reflection field resolution (executed once, never inside the hook)
            fieldGardenName = indicatorBasicGardenerClass.getDeclaredField("gardenName").apply { isAccessible = true }
            fieldGardenView = indicatorBasicGardenerClass.getDeclaredField("gardenView").apply { isAccessible = true }
            fieldModelTotalHeight = indicatorGardenModelClass.getDeclaredField("totalHeight").apply { isAccessible = true }
            fieldInputPropsRotation = indicatorGardenInputPropertiesClass.getDeclaredField("rotation").apply { isAccessible = true }
            fieldInputPropsDensity = indicatorGardenInputPropertiesClass.getDeclaredField("density").apply { isAccessible = true }

            xposedModule.hook(
                indicatorBasicGardenerClass.getDeclaredMethod(
                    "updateGarden",
                    indicatorGardenModelClass,
                    indicatorGardenInputPropertiesClass
                )
            ).intercept { chain ->
                val gardener = chain.thisObject
                // Fast pointer comparison to identify PhoneStatusBarViewController's gardener
                val isPhoneController = (gardener === cachedPhoneStatusBarGardener) || run {
                    val name = fieldGardenName?.get(gardener) as? String
                    if (name == "PhoneStatusBarViewController") {
                        cachedPhoneStatusBarGardener = gardener
                        true
                    } else false
                }

                if (!isPhoneController) {
                    return@intercept chain.proceed()
                }

                val model = chain.args[0]
                val inputProps = chain.args[1]
                val pref = currentPreference

                // Fast read of rotation from already-computed input properties (0 resources queries)
                val rotation = fieldInputPropsRotation?.getInt(inputProps) ?: 0
                val port = (rotation == Surface.ROTATION_0 || rotation == Surface.ROTATION_180)
                isPortrait = port

                if (pref.enableDualStatusBar && port) {
                    // Update totalHeight via statically cached field (0 reflection lookups)
                    fieldModelTotalHeight?.setInt(model, cachedTotalHeightPx)
                }

                val rotationChanged = (lastObservedRotation != rotation)
                if (rotationChanged) {
                    lastObservedRotation = rotation
                }

                // Proceed with Samsung's updateGarden execution
                val result = chain.proceed()

                // Enforce container heights and clipping after Samsung's updateGarden finishes
                if (pref.enableDualStatusBar && port) {
                    phoneStatusBarViewRef?.get()?.let { sbView ->
                        if (rotationChanged) {
                            enforceDualStatusBarBounds(sbView, pref, port)
                            sbView.post {
                                enforceDualStatusBarBounds(sbView, pref, port)
                            }
                        } else if (isRow2Position(pref.nowBarPosition) && !isNowBarInTargetSlot) {
                            checkNowBarPlacement(sbView, pref)
                        }
                    }
                } else if (rotationChanged) {
                    phoneStatusBarViewRef?.get()?.let { sbView ->
                        applyDualStatusBarLayout(sbView, pref, false)
                    }
                }

                result
            }
        } catch (t: Throwable) {
            if (DEBUG) android.util.Log.e(TAG, "hookIndicatorGardener error", t)
        }
    }

    context(xposedModule: XposedModule, param: XposedModuleInterface.PackageReadyParam)
    private fun hookPhoneStatusBarViewController() {
        try {
            val controllerClass = param.classLoader
                .loadClass("com.android.systemui.statusbar.phone.PhoneStatusBarViewController")
            val viewControllerClass = param.classLoader
                .loadClass("com.android.systemui.util.ViewController")

            fieldViewControllerMView = viewControllerClass.getDeclaredField("mView").apply { isAccessible = true }

            xposedModule.hook(
                controllerClass.getDeclaredMethod("onViewAttached")
            ).intercept { chain ->
                val result = chain.proceed()
                try {
                    val controller = chain.thisObject
                    val statusBarView = fieldViewControllerMView?.get(controller) as? ViewGroup
                    if (statusBarView != null) {
                        phoneStatusBarViewRef = WeakReference(statusBarView)
                        val context = statusBarView.context
                        if (context != null) {
                            ensureResourceIds(context)
                            updateCachedHeights(context, currentPreference)
                            val port = context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
                            isPortrait = port
                            enforceDualStatusBarBounds(statusBarView, currentPreference, port)
                        }
                    }
                } catch (t: Throwable) {
                    if (DEBUG) xlog(t)
                }
                result
            }
        } catch (t: Throwable) {
            if (DEBUG) android.util.Log.e(TAG, "hookPhoneStatusBarViewController error", t)
        }
    }

    context(xposedModule: XposedModule, param: XposedModuleInterface.PackageReadyParam)
    private fun hookPhoneStatusBarView() {
        try {
            val phoneStatusBarViewClass = param.classLoader
                .loadClass("com.android.systemui.statusbar.phone.PhoneStatusBarView")

            xposedModule.hook(
                phoneStatusBarViewClass.getDeclaredMethod("onConfigurationChanged", Configuration::class.java)
            ).intercept { chain ->
                val result = chain.proceed()
                try {
                    val statusBarView = chain.thisObject as? ViewGroup ?: return@intercept result
                    val config = chain.args[0] as? Configuration ?: return@intercept result
                    val port = config.orientation == Configuration.ORIENTATION_PORTRAIT
                    isPortrait = port
                    val pref = currentPreference

                    if (pref.enableDualStatusBar && port) {
                        enforceDualStatusBarBounds(statusBarView, pref, port)
                        // Post-rotation layout refresh to ensure SystemUI's native async passes don't overwrite it
                        statusBarView.post {
                            enforceDualStatusBarBounds(statusBarView, pref, port)
                        }
                    } else {
                        applyDualStatusBarLayout(statusBarView, pref, port)
                    }
                } catch (t: Throwable) {
                    if (DEBUG) xlog(t)
                }
                result
            }
        } catch (t: Throwable) {
            if (DEBUG) android.util.Log.e(TAG, "hookPhoneStatusBarView error", t)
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
        val res = context.resources
        idFrameworkStatusBarHeight = res.getIdentifier("status_bar_height", "dimen", "android")
        idFrameworkStatusBarHeightPortrait = res.getIdentifier("status_bar_height_portrait", "dimen", "android")
        idSystemUIStatusBarHeight = res.getIdentifier("status_bar_height", "dimen", context.packageName)

        idContents = getId(context, "status_bar_contents", 0x7e0a0d58)
        idLeftContainer = getId(context, "status_bar_left_container", 0x7e0a0d5d)
        idCenterContainer = getId(context, "status_bar_center_container", 0x7e0a0d56)
        idRightContainer = getId(context, "system_icon_area", 0x7e0a0e80)
        idLeftClockContainer = getId(context, "left_clock_container", 0x7e0a06d6)
        idNowBarChipContainer = getId(context, "samsung_ongoing_activity_chip_container", 0x7e0a0b26)
        idNowBarChipPrimary = getId(context, "ongoing_activity_chip_primary", 0x7e0a0924)
        idNotifArea = getId(context, "notification_icon_area", 0x7e0a08ec)
    }

    private fun invalidateAppliedState() {
        lastAppliedViewHash = 0
        lastAppliedTopHeightPx = -1
        isNowBarInTargetSlot = false
    }

    private fun resolveTargetSlot(position: Int): ViewGroup? {
        return when {
            isRightPosition(position) -> slotRightBottomRef?.get()
            isCenterPosition(position) -> slotCenterBottomRef?.get()
            else -> slotLeftBottomRef?.get()
        }
    }

    private fun checkNowBarPlacement(statusBarView: ViewGroup, pref: Preference) {
        var nowBar = nowBarViewRef?.get()
        if (nowBar == null) {
            nowBar = statusBarView.findViewById<View>(idNowBarChipContainer)
                ?: statusBarView.findViewById<View>(idNowBarChipPrimary)
        }
        if (nowBar != null) {
            val target = resolveTargetSlot(pref.nowBarPosition)
            if (target != null) {
                moveViewToTarget(nowBar, target)
                nowBarViewRef = WeakReference(nowBar)
                isNowBarInTargetSlot = true
            }
        }
    }

    /**
     * Enforces that PhoneStatusBarView, status_bar_contents, and all parent ViewGroups
     * are expanded to the full 2-line height and that clipping is completely disabled.
     */
    fun enforceDualStatusBarBounds(
        statusBarView: ViewGroup,
        pref: Preference,
        isPort: Boolean
    ) {
        if (!pref.enableDualStatusBar || !isPort) return
        val context = statusBarView.context ?: return
        ensureResourceIds(context)
        updateCachedHeights(context, pref)

        val totalHeight = cachedTotalHeightPx
        if (totalHeight <= 0) return

        // 1. Enforce height and disable clipping on PhoneStatusBarView
        val sbLp = statusBarView.layoutParams
        if (sbLp != null && sbLp.height != totalHeight) {
            sbLp.height = totalHeight
            statusBarView.layoutParams = sbLp
        }
        statusBarView.clipChildren = false
        statusBarView.clipToPadding = false

        // 2. Enforce height and zero margins on status_bar_contents
        val contents = statusBarView.findViewById<ViewGroup>(idContents)
        if (contents != null) {
            val contentsLp = contents.layoutParams as? ViewGroup.MarginLayoutParams
            if (contentsLp != null) {
                var changed = false
                if (contentsLp.height != totalHeight) {
                    contentsLp.height = totalHeight
                    changed = true
                }
                if (contentsLp.topMargin != 0) {
                    contentsLp.topMargin = 0
                    changed = true
                }
                if (contentsLp.bottomMargin != 0) {
                    contentsLp.bottomMargin = 0
                    changed = true
                }
                if (changed) {
                    contents.layoutParams = contentsLp
                }
            }
            contents.clipChildren = false
            contents.clipToPadding = false
        }

        // 3. Disable clipping on all parent ViewGroups up to window decor (e.g. StatusBarWindowView)
        var p = statusBarView.parent
        while (p is ViewGroup) {
            p.clipChildren = false
            p.clipToPadding = false
            if (p.id == android.R.id.content) break
            p = p.parent
        }

        // 4. Force re-application of dual status bar layout (bypass memoized state)
        invalidateAppliedState()
        applyDualStatusBarLayout(statusBarView, pref, isPort)

        statusBarView.requestLayout()
        statusBarView.invalidate()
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

            val viewHash = System.identityHashCode(statusBarView)

            // Strict dirty check: return immediately if state is identical (0 layout mutations, 0 requestLayout)
            if (lastAppliedEnabled == pref.enableDualStatusBar &&
                lastAppliedIsPortrait == isPortrait &&
                lastAppliedTopHeightPx == cachedTopHeightPx &&
                lastAppliedBottomHeightPx == cachedBottomHeightPx &&
                lastAppliedNowBarPos == pref.nowBarPosition &&
                lastAppliedNotifPos == pref.notificationPosition &&
                lastAppliedIconsPos == pref.statusIconsPosition &&
                lastAppliedViewHash == viewHash
            ) {
                return
            }

            val contents = statusBarView.findViewById<ViewGroup>(idContents) as? RelativeLayout ?: return
            val leftContainer = statusBarView.findViewById<ViewGroup>(idLeftContainer)
            val centerContainer = statusBarView.findViewById<ViewGroup>(idCenterContainer)
            val rightContainer = statusBarView.findViewById<ViewGroup>(idRightContainer)

            var bottomRow = bottomRowRef?.get() ?: contents.findViewWithTag<RelativeLayout>(TAG_BOTTOM_ROW)

            if (!pref.enableDualStatusBar || !isPortrait) {
                // Restore Single Status Bar layout: return all items to stock parents
                restoreAllViews()

                // Remove custom bottom row
                bottomRow?.let { contents.removeView(it) }
                bottomRowRef = null
                slotLeftBottomRef = null
                slotCenterBottomRef = null
                slotRightBottomRef = null
                nowBarViewRef = null
                notifAreaRef = null
                isNowBarInTargetSlot = false

                // Restore native Row 1 containers layout parameters
                restoreContainerLp(leftContainer)
                restoreContainerLp(centerContainer)
                restoreContainerLp(rightContainer)

                // Restore contents and statusBarView layout params
                val contentsLp = contents.layoutParams
                if (contentsLp != null && contentsLp.height != ViewGroup.LayoutParams.MATCH_PARENT) {
                    contentsLp.height = ViewGroup.LayoutParams.MATCH_PARENT
                    contents.layoutParams = contentsLp
                }

                lastAppliedEnabled = pref.enableDualStatusBar
                lastAppliedIsPortrait = isPortrait
                lastAppliedTopHeightPx = cachedTopHeightPx
                lastAppliedBottomHeightPx = cachedBottomHeightPx
                lastAppliedNowBarPos = pref.nowBarPosition
                lastAppliedNotifPos = pref.notificationPosition
                lastAppliedIconsPos = pref.statusIconsPosition
                lastAppliedViewHash = viewHash
                return
            }

            // --- DUAL STATUS BAR ACTIVE ---
            val topHeightPx = cachedTopHeightPx
            val bottomHeightPx = cachedBottomHeightPx
            val totalHeight = topHeightPx + bottomHeightPx

            // Enforce height and clipping on PhoneStatusBarView
            statusBarView.clipChildren = false
            statusBarView.clipToPadding = false
            val sbLp = statusBarView.layoutParams
            if (sbLp != null && sbLp.height != totalHeight) {
                sbLp.height = totalHeight
                statusBarView.layoutParams = sbLp
            }

            // Enforce height and zero margins on status_bar_contents
            contents.clipChildren = false
            contents.clipToPadding = false
            val contentsLp = contents.layoutParams as? ViewGroup.MarginLayoutParams
            if (contentsLp != null) {
                var changed = false
                if (contentsLp.height != totalHeight) {
                    contentsLp.height = totalHeight
                    changed = true
                }
                if (contentsLp.topMargin != 0) {
                    contentsLp.topMargin = 0
                    changed = true
                }
                if (contentsLp.bottomMargin != 0) {
                    contentsLp.bottomMargin = 0
                    changed = true
                }
                if (changed) {
                    contents.layoutParams = contentsLp
                }
            }

            // Disable clipping on all parent ViewGroups up to window decor
            var p = statusBarView.parent
            while (p is ViewGroup) {
                p.clipChildren = false
                p.clipToPadding = false
                if (p.id == android.R.id.content) break
                p = p.parent
            }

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
                bottomRow.clipChildren = false
                bottomRow.clipToPadding = false
                val lp = (bottomRow.layoutParams as? RelativeLayout.LayoutParams)
                    ?: RelativeLayout.LayoutParams(RelativeLayout.LayoutParams.MATCH_PARENT, bottomHeightPx)
                if (lp.height != bottomHeightPx || lp.topMargin != topHeightPx) {
                    lp.height = bottomHeightPx
                    lp.topMargin = topHeightPx
                    lp.addRule(RelativeLayout.ALIGN_PARENT_TOP)
                    bottomRow.layoutParams = lp
                }
            }
            bottomRowRef = WeakReference(bottomRow)

            // Cache slot references directly to eliminate repeated DFS tree scans
            if (slotLeftBottomRef?.get() == null) {
                slotLeftBottomRef = WeakReference(bottomRow.findViewWithTag(TAG_SLOT_LEFT_BOTTOM))
            }
            if (slotCenterBottomRef?.get() == null) {
                slotCenterBottomRef = WeakReference(bottomRow.findViewWithTag(TAG_SLOT_CENTER_BOTTOM))
            }
            if (slotRightBottomRef?.get() == null) {
                slotRightBottomRef = WeakReference(bottomRow.findViewWithTag(TAG_SLOT_RIGHT_BOTTOM))
            }

            // 4. Clock is intentionally kept 100% stock native in Row 1
            val leftClockContainer = statusBarView.findViewById<ViewGroup>(idLeftClockContainer)
            if (leftClockContainer != null) {
                restoreViewToOriginalParent(leftClockContainer)
            }

            // 5. Position Now Bar (Ongoing Call, Media, Live Activity Chip):
            var nowBarView = nowBarViewRef?.get()
            if (nowBarView == null) {
                nowBarView = statusBarView.findViewById<View>(idNowBarChipContainer)
                    ?: statusBarView.findViewById<View>(idNowBarChipPrimary)
            }
            if (nowBarView != null) {
                nowBarViewRef = WeakReference(nowBarView)
                val nowBarPos = pref.nowBarPosition
                if (isRow2Position(nowBarPos)) {
                    val target = resolveTargetSlot(nowBarPos)
                    if (target != null) {
                        moveViewToTarget(nowBarView, target)
                        isNowBarInTargetSlot = true
                    }
                } else {
                    restoreViewToOriginalParent(nowBarView)
                    isNowBarInTargetSlot = false
                }
            }

            // 6. Position Current Notifications:
            var notifArea = notifAreaRef?.get()
            if (notifArea == null) {
                notifArea = statusBarView.findViewById<View>(idNotifArea)
            }
            if (notifArea != null) {
                notifAreaRef = WeakReference(notifArea)
                val notifPos = pref.notificationPosition
                if (isRow2Position(notifPos)) {
                    val target = resolveTargetSlot(notifPos)
                    if (target != null) {
                        moveViewToTarget(notifArea, target)
                    }
                } else {
                    restoreViewToOriginalParent(notifArea)
                }
            }

            lastAppliedEnabled = pref.enableDualStatusBar
            lastAppliedIsPortrait = isPortrait
            lastAppliedTopHeightPx = cachedTopHeightPx
            lastAppliedBottomHeightPx = cachedBottomHeightPx
            lastAppliedNowBarPos = pref.nowBarPosition
            lastAppliedNotifPos = pref.notificationPosition
            lastAppliedIconsPos = pref.statusIconsPosition
            lastAppliedViewHash = viewHash
        } catch (t: Throwable) {
            if (DEBUG) android.util.Log.e(TAG, "applyDualStatusBarLayout error", t)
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

        // Strict layout parameter guard:
        // If layout params are already identical, NEVER assign view.layoutParams = lp!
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
        // Prevent duplicate slot views if row already initialized
        if (row.findViewWithTag<View>(TAG_SLOT_LEFT_BOTTOM) != null) return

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
        slotLeftBottomRef = WeakReference(leftSlot)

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
        slotCenterBottomRef = WeakReference(centerSlot)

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
        slotRightBottomRef = WeakReference(rightSlot)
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
