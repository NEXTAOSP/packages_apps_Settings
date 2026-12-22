// SPDX-License-Identifier: Apache-2.0
package com.android.settings.homepage

import android.app.ActivityOptions
import android.app.settings.SettingsEnums
import android.database.ContentObserver
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.format.Formatter
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.preference.PreferenceScreen
import androidx.recyclerview.widget.RecyclerView
import com.android.settings.R
import com.android.settings.activityembedding.ActivityEmbeddingUtils
import com.android.settings.aurora.AuroraSettingsSyncStore
import com.android.settings.overlay.FeatureFactory
import java.util.WeakHashMap
import kotlinx.coroutines.delay
import org.prismengine.core.BaselineMd3eArchetype
import org.prismengine.core.CollectionRole
import org.prismengine.core.CollectionTopology
import org.prismengine.core.ControlStyle
import org.prismengine.core.LiveTileMeta
import org.prismengine.core.NodeLabel
import org.prismengine.core.PrismArchetype
import org.prismengine.core.PrismCollection
import org.prismengine.core.PrismHost
import org.prismengine.core.PrismNode
import org.prismengine.core.PrismOverlay
import org.prismengine.core.PrismSection
import org.prismengine.core.PrismShell
import org.prismengine.core.PrismWindowAppearance
import org.prismengine.core.ShellTopology
import org.prismengine.core.TileSpan
import org.prismengine.core.choreography.ActivityAnchorPayload
import org.prismengine.core.resolvePrismColorScheme
import org.prismengine.runtime.PackSnapshot
import org.prismengine.runtime.PrismThemePublication
import org.prismengine.runtime.archetype

/**
 * Unified PrismEngine host for the Settings homepage.
 *
 * - Guards against duplicate [ComposeView] attachments via [TAG_PRISM_HOST_VIEW].
 * - Always renders through [PrismHost] (using the active `.prism` theme's real shell, bottom bar,
 *   floating liquid-glass capsule or Win10 Panorama Pivot, typography, icon font, text transforms,
 *   AGSL shaders, and 48-role color scheme) whenever FreeFlow (`aurora_settings_freeflow_enabled`,
 *   default `1`), a non-MD3E topology `.prism` pack, or `prism_settings_force_host=1` is active.
 * - Mutually excludes stock XML homepage views (`View.GONE`) while preserving their pre-hide
 *   visibility, original window/container backgrounds, and status/nav bar icon polarity so
 *   switching to two-pane mode or disabling FreeFlow restores stock chrome cleanly.
 * - Tracks asynchronous [PreferenceController] summary updates even while stock views are
 *   [View.GONE] via a combined `AdapterDataObserver` + [PreferenceScreen] fingerprint watcher.
 * - Organizes "All settings" into the 6 Aurora domains with cross-page synchronized
 *   progressive-disclosure cards backed by [AuroraSettingsSyncStore].
 */
object PrismTopLevelHomepageHost {

    private const val TAG_PRISM_HOST_VIEW = "aurora_prism_homepage_host_view"
    private const val SECURE_FREEFLOW_ENABLED = "aurora_settings_freeflow_enabled"
    private const val SECURE_FORCE_HOST = "prism_settings_force_host"

    private const val SECTION_HOME = "settings-home"
    private const val SECTION_ALL = "settings-all"
    private const val SECTION_AURORA = "settings-aurora"
    private const val SECTION_DEVICE = "settings-device"

    // Prism icon tokens present in md3-expressive/tokens.json iconMap AND valid single Unicode
    // glyphs for themes without an iconFont.
    private const val ICON_HOME = "◫"
    private const val ICON_ALL = "≡"
    private const val ICON_AURORA = "✦"
    private const val ICON_DEVICE = "ⓘ"
    private const val ICON_SEARCH = "⌕"

    private class HostChromeController(
        private val activity: SettingsHomepageActivity,
        private val container: ViewGroup,
        private val composeView: ComposeView,
    ) {
        private val contentView: View? = activity.findViewById(android.R.id.content)
        private val savedChildVisibilities = WeakHashMap<View, Int>()
        private val originalDecorBg: Drawable? = activity.window.decorView.background
        private val originalContentBg: Drawable? = contentView?.background
        private val originalContainerBg: Drawable? = container.background
        private val originalLightStatusBars: Boolean
        private val originalLightNavBars: Boolean
        private var backdropOverridden: Boolean = false

        var active: Boolean = false
            private set

        init {
            val controller = WindowInsetsControllerCompat(activity.window, activity.window.decorView)
            originalLightStatusBars = controller.isAppearanceLightStatusBars
            originalLightNavBars = controller.isAppearanceLightNavigationBars

            contentView?.let { content ->
                ViewCompat.setOnApplyWindowInsetsListener(content) { v, windowInsets ->
                    if (active) {
                        // Let Compose draw truly edge-to-edge behind status bar & gesture pill
                        // and receive unconsumed systemBars / displayCutout insets directly.
                        v.setPadding(0, 0, 0, 0)
                        windowInsets
                    } else {
                        val insets = windowInsets.getInsets(
                            WindowInsetsCompat.Type.systemBars() or
                                WindowInsetsCompat.Type.displayCutout(),
                        )
                        v.setPadding(insets.left, 0, insets.right, insets.bottom)
                        activity.findViewById<View?>(R.id.app_bar_container)?.let { appBar ->
                            val topPadding = activity.resources.getDimensionPixelSize(
                                R.dimen.search_bar_container_top_padding,
                            )
                            appBar.setPadding(
                                appBar.paddingLeft,
                                topPadding + insets.top,
                                appBar.paddingRight,
                                appBar.paddingBottom,
                            )
                        }
                        WindowInsetsCompat.CONSUMED
                    }
                }
            }
        }

        fun setActive(enabled: Boolean, force: Boolean = false) {
            if (!force && active == enabled) return
            active = enabled
            composeView.visibility = if (enabled) View.VISIBLE else View.GONE
            for (i in 0 until container.childCount) {
                val child = container.getChildAt(i)
                if (child === composeView) continue
                if (enabled) {
                    if (!savedChildVisibilities.containsKey(child)) {
                        savedChildVisibilities[child] = child.visibility
                    }
                    child.visibility = View.GONE
                } else {
                    val prev = savedChildVisibilities.remove(child) ?: View.VISIBLE
                    child.visibility = prev
                }
            }
            if (!enabled && backdropOverridden) {
                restoreWindowBackdrop()
            }
            contentView?.let { content ->
                if (enabled) {
                    content.setPadding(0, 0, 0, 0)
                }
                ViewCompat.requestApplyInsets(content)
            }
        }

        fun applyWindowBackdrop(bgArgb: Int, lightStatusBar: Boolean, lightNavBar: Boolean) {
            if (!active) return
            backdropOverridden = true
            activity.window.decorView.setBackgroundColor(bgArgb)
            contentView?.setBackgroundColor(bgArgb)
            container.setBackgroundColor(bgArgb)
            val controller = WindowInsetsControllerCompat(activity.window, activity.window.decorView)
            controller.isAppearanceLightStatusBars = lightStatusBar
            controller.isAppearanceLightNavigationBars = lightNavBar
        }

        private fun restoreWindowBackdrop() {
            backdropOverridden = false
            activity.window.decorView.background = originalDecorBg
            contentView?.background = originalContentBg
            container.background = originalContainerBg
            val controller = WindowInsetsControllerCompat(activity.window, activity.window.decorView)
            controller.isAppearanceLightStatusBars = originalLightStatusBars
            controller.isAppearanceLightNavigationBars = originalLightNavBars
        }

        fun detach() {
            if (active) {
                setActive(false, force = true)
            } else if (backdropOverridden) {
                restoreWindowBackdrop()
            }
            contentView?.let { ViewCompat.setOnApplyWindowInsetsListener(it, null) }
        }
    }

    @JvmStatic
    fun attach(
        activity: SettingsHomepageActivity,
        mainFragmentProvider: () -> TopLevelSettings?,
    ) {
        val container = activity.findViewById<ViewGroup>(R.id.settings_homepage_container) ?: return

        // Guard against duplicate ComposeView attachment across re-invocations or config changes.
        val existing = container.findViewWithTag<ComposeView?>(TAG_PRISM_HOST_VIEW)
        val composeView = existing ?: ComposeView(activity).apply {
            tag = TAG_PRISM_HOST_VIEW
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            container.addView(
                this,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
        }

        val chrome = HostChromeController(activity, container, composeView)
        val initialActive = !ActivityEmbeddingUtils.isAlreadyEmbedded(activity) &&
            (isFreeFlowEnabled(activity) || isForcePrismHostEnabled(activity))
        chrome.setActive(initialActive, force = true)

        composeView.setContent {
            PrismTopLevelOverlay(
                activity = activity,
                chrome = chrome,
                mainFragmentProvider = mainFragmentProvider,
            )
        }
    }

    internal fun isFreeFlowEnabled(activity: SettingsHomepageActivity): Boolean =
        runCatching {
            Settings.Secure.getInt(activity.contentResolver, SECURE_FREEFLOW_ENABLED, 1) != 0
        }.getOrDefault(true)

    internal fun isForcePrismHostEnabled(activity: SettingsHomepageActivity): Boolean =
        runCatching {
            Settings.Secure.getInt(activity.contentResolver, SECURE_FORCE_HOST, 0) != 0
        }.getOrDefault(false)

    private fun hasCustomPrismTopology(archetype: PrismArchetype, packId: String?): Boolean {
        if (archetype === BaselineMd3eArchetype) return false
        if (packId != null && packId != BaselineMd3eArchetype.ID) return true
        val recipe = archetype.recipe
        return (recipe.shell != ShellTopology.BottomBar && recipe.shell != ShellTopology.FloatingCapsule) ||
            recipe.collection != CollectionTopology.GroupedCards ||
            recipe.controls != ControlStyle.Expressive
    }

    @Composable
    private fun PrismTopLevelOverlay(
        activity: SettingsHomepageActivity,
        chrome: HostChromeController,
        mainFragmentProvider: () -> TopLevelSettings?,
    ) {
        val configuration = LocalConfiguration.current
        val updates = remember(activity.applicationContext) {
            PrismThemePublication.observe(activity.applicationContext)
        }
        val snapshot by updates.collectAsState(initial = PackSnapshot())
        val archetype = remember(snapshot, activity.packageName) {
            runCatching { snapshot.archetype(activity.packageName) }.getOrDefault(BaselineMd3eArchetype)
        }
        val appearance = remember(snapshot, activity.packageName) {
            snapshot.pack?.resolveForApp(activity.packageName)?.appearance
                ?: BaselineMd3eArchetype.appearance
        }
        val resolvedColors = resolvePrismColorScheme(appearance)
        val pageBackground = remember(resolvedColors, archetype.recipe.collection) {
            if (archetype.recipe.collection == CollectionTopology.GroupedCards) {
                resolvedColors.surfaceContainer
            } else {
                resolvedColors.background
            }
        }

        var refreshTick by remember { mutableIntStateOf(0) }
        var toggleTick by remember { mutableIntStateOf(0) }

        DisposableEffect(activity) {
            val mainHandler = Handler(Looper.getMainLooper())
            val lifecycleObserver = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME || event == Lifecycle.Event.ON_START) {
                    refreshTick++
                    toggleTick++
                }
            }
            val fmCallback = object : FragmentManager.FragmentLifecycleCallbacks() {
                override fun onFragmentViewCreated(
                    fm: FragmentManager,
                    f: Fragment,
                    v: View,
                    savedInstanceState: android.os.Bundle?,
                ) {
                    if (f is TopLevelSettings) refreshTick++
                }

                override fun onFragmentStarted(fm: FragmentManager, f: Fragment) {
                    if (f is TopLevelSettings) refreshTick++
                }

                override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
                    if (f is TopLevelSettings) refreshTick++
                }
            }
            val settingsObserver = object : ContentObserver(mainHandler) {
                override fun onChange(selfChange: Boolean) {
                    toggleTick++
                }
            }
            activity.lifecycle.addObserver(lifecycleObserver)
            activity.supportFragmentManager.registerFragmentLifecycleCallbacks(fmCallback, false)
            runCatching {
                activity.contentResolver.registerContentObserver(
                    Settings.Secure.getUriFor(SECURE_FREEFLOW_ENABLED),
                    false,
                    settingsObserver,
                )
                activity.contentResolver.registerContentObserver(
                    Settings.Secure.getUriFor(SECURE_FORCE_HOST),
                    false,
                    settingsObserver,
                )
            }
            onDispose {
                activity.lifecycle.removeObserver(lifecycleObserver)
                activity.supportFragmentManager.unregisterFragmentLifecycleCallbacks(fmCallback)
                runCatching { activity.contentResolver.unregisterContentObserver(settingsObserver) }
                if (activity.isFinishing || activity.isDestroyed) {
                    chrome.detach()
                }
            }
        }

        val fragment = mainFragmentProvider()
        val adapter = remember(fragment, refreshTick) {
            runCatching { fragment?.listView?.adapter }.getOrNull()
        }
        DisposableEffect(adapter) {
            if (adapter == null) {
                onDispose {}
            } else {
                val mainHandler = Handler(Looper.getMainLooper())
                var scheduled = false
                val bump = Runnable {
                    scheduled = false
                    refreshTick++
                }
                fun scheduleBump() {
                    if (!scheduled) {
                        scheduled = true
                        mainHandler.postDelayed(bump, 40L)
                    }
                }
                val dataObserver = object : RecyclerView.AdapterDataObserver() {
                    override fun onChanged() = scheduleBump()
                    override fun onItemRangeChanged(positionStart: Int, itemCount: Int) = scheduleBump()
                    override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = scheduleBump()
                    override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = scheduleBump()
                    override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) = scheduleBump()
                }
                runCatching { adapter.registerAdapterDataObserver(dataObserver) }
                onDispose {
                    mainHandler.removeCallbacks(bump)
                    runCatching { adapter.unregisterAdapterDataObserver(dataObserver) }
                }
            }
        }

        val isTwoPane = remember(toggleTick, refreshTick, configuration) {
            ActivityEmbeddingUtils.isAlreadyEmbedded(activity)
        }
        val forceHost = remember(toggleTick) { isForcePrismHostEnabled(activity) }
        val freeFlowEnabled = remember(toggleTick) { isFreeFlowEnabled(activity) }
        val customPackActive = snapshot.pack != null &&
            hasCustomPrismTopology(archetype, snapshot.pack?.manifest?.id)
        val hostActive = !isTwoPane && (freeFlowEnabled || forceHost || customPackActive)

        LaunchedEffect(hostActive, configuration) {
            chrome.setActive(hostActive)
        }
        if (!hostActive) return

        // Async PreferenceController summary watcher: when stock RecyclerView is View.GONE,
        // some controllers finish loading summaries asynchronously without triggering an
        // adapter layout pass. Poll the lightweight PreferenceScreen fingerprint briefly after
        // lifecycle/config triggers so summaries stay live with near-zero idle cost.
        val screen = fragment?.preferenceScreen
        LaunchedEffect(screen, toggleTick, configuration) {
            if (screen == null) return@LaunchedEffect
            var lastHash = PrismPreferenceScreenBridge.computeScreenFingerprint(screen)
            val delaysMs = longArrayOf(120L, 250L, 500L, 1000L, 2000L)
            for (waitMs in delaysMs) {
                delay(waitMs)
                val nextHash = PrismPreferenceScreenBridge.computeScreenFingerprint(screen)
                if (nextHash != lastHash) {
                    lastHash = nextHash
                    refreshTick++
                }
            }
        }

        SideEffect {
            val winAppearance = PrismWindowAppearance.of(resolvedColors.copy(surface = pageBackground))
            chrome.applyWindowBackdrop(
                bgArgb = pageBackground.toArgb(),
                lightStatusBar = winAppearance.statusBarIconsDark,
                lightNavBar = winAppearance.navigationBarIconsDark,
            )
        }

        val groups = remember(screen, refreshTick) {
            PrismPreferenceScreenBridge.snapshotGroups(screen)
        }
        if (fragment == null || groups.isEmpty()) {
            // Keep stock XML views hidden behind the matching Prism backdrop while TopLevelSettings
            // completes its initial preference inflation so no stock flash can ever occur.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(pageBackground),
            )
            return
        }

        val syncState = AuroraSettingsSyncStore.rememberState()
        val telemetry = rememberDeviceTelemetry(refreshTick)
        var selectedSection by rememberSaveable { mutableStateOf(SECTION_HOME) }
        var isEditMode by rememberSaveable { mutableStateOf(false) }
        var gridSpecs by remember { mutableStateOf(FreeFlowGridStore.load(activity)) }
        var activeOverlay by remember { mutableStateOf<PrismOverlay?>(null) }

        fun updateGrid(next: List<FreeFlowCardSpec>) {
            gridSpecs = next
            FreeFlowGridStore.save(activity, next)
        }

        val triggerSearch = remember(activity) {
            {
                val intent = runCatching {
                    FeatureFactory.featureFactory.searchFeatureProvider
                        .buildSearchIntent(
                            activity.applicationContext,
                            SettingsEnums.SETTINGS_HOMEPAGE,
                        )
                }.getOrNull()
                val launched = if (intent != null) {
                    runCatching {
                        val options = ActivityOptions.makeCustomAnimation(activity, 0, 0).toBundle()
                        activity.startActivity(intent, options)
                        true
                    }.getOrDefault(false)
                } else {
                    false
                }
                if (!launched) {
                    activity.findViewById<View?>(R.id.search_action_bar)?.performClick()
                }
                Unit
            }
        }

        val searchAction = remember(activity, triggerSearch) {
            PrismNode.Action(
                label = NodeLabel(
                    id = "search",
                    title = activity.getString(R.string.search_settings),
                    icon = ICON_SEARCH,
                ),
                invoke = triggerSearch,
            )
        }

        val allItems = remember(groups) { groups.flatMap { it.items } }
        val itemsByKey = remember(allItems) { allItems.associateBy { it.key } }
        val isTileGrid = archetype.recipe.collectionFor(CollectionRole.PrimaryControls) ==
            CollectionTopology.TileGrid

        val openAddShortcutOverlay: () -> Unit = {
            val activeKeys = gridSpecs.map { it.key }.toSet()
            val candidates = allItems.filter { it.key !in activeKeys }
            val dismiss = { activeOverlay = null }
            activeOverlay = if (candidates.isEmpty()) {
                PrismOverlay.Dialog(
                    title = activity.getString(R.string.aurora_ff_add_card_title),
                    message = activity.getString(R.string.aurora_ff_all_cards_added),
                    onDismiss = dismiss,
                )
            } else {
                PrismOverlay.Sheet(
                    title = activity.getString(R.string.aurora_ff_add_card_title),
                    collection = PrismCollection(
                        id = "add-shortcut-candidates",
                        title = null,
                        nodes = candidates.map { item ->
                            PrismNode.Action(
                                label = NodeLabel(
                                    id = "add-${item.key}",
                                    title = item.title,
                                    subtitle = item.summary,
                                ),
                                invoke = {
                                    updateGrid(gridSpecs + FreeFlowCardSpec(item.key, FreeFlowCardSize.SMALL))
                                    activeOverlay = null
                                },
                                enabled = item.enabled,
                                iconContent = PrismPreferenceScreenBridge.preferenceIconSlot(item.preference),
                            )
                        },
                        role = CollectionRole.PrimaryControls,
                    ),
                    onDismiss = dismiss,
                )
            }
        }

        val sections = buildMultiSectionPrismHomepage(
            activity = activity,
            fragment = fragment,
            allItems = allItems,
            itemsByKey = itemsByKey,
            gridSpecs = gridSpecs,
            syncState = syncState,
            telemetry = telemetry,
            isEditMode = isEditMode,
            isTileGrid = isTileGrid,
            onToggleEditMode = { isEditMode = !isEditMode },
            onResetGrid = { gridSpecs = FreeFlowGridStore.reset(activity) },
            onOpenAddDialog = openAddShortcutOverlay,
            onResizeCard = { key ->
                updateGrid(
                    gridSpecs.map { spec ->
                        if (spec.key == key) spec.copy(size = spec.size.next()) else spec
                    },
                )
            },
            onMoveCard = { index, delta ->
                val target = index + delta
                if (target in gridSpecs.indices) {
                    val mutable = gridSpecs.toMutableList()
                    val moved = mutable.removeAt(index)
                    mutable.add(target, moved)
                    updateGrid(mutable)
                }
            },
            onRemoveCard = { key ->
                updateGrid(gridSpecs.filterNot { it.key == key })
            },
            onSelectSection = { target ->
                if (target != SECTION_HOME) isEditMode = false
                selectedSection = target
            },
        )
        if (sections.isEmpty()) return

        val effectiveSelected = if (sections.any { it.id == selectedSection }) {
            selectedSection
        } else {
            sections.first().id
        }

        val shell = PrismShell(
            title = activity.getString(R.string.settings_label),
            sections = sections,
            selectedSection = effectiveSelected,
            onSelectSection = { next ->
                if (next != SECTION_HOME) isEditMode = false
                selectedSection = next
            },
            commands = listOf(searchAction),
            overlay = activeOverlay,
        )
        val resourceLoader = remember(snapshot.pack) {
            { name: String -> snapshot.pack?.resource(name) }
        }
        PrismHost(
            shell = shell,
            archetype = archetype,
            resourceLoader = resourceLoader,
        )
    }

    private fun buildMultiSectionPrismHomepage(
        activity: SettingsHomepageActivity,
        fragment: TopLevelSettings,
        allItems: List<PrismPreferenceScreenBridge.CapturedPreferenceItem>,
        itemsByKey: Map<String, PrismPreferenceScreenBridge.CapturedPreferenceItem>,
        gridSpecs: List<FreeFlowCardSpec>,
        syncState: AuroraSettingsSyncStore.State,
        telemetry: DeviceTelemetry,
        isEditMode: Boolean,
        isTileGrid: Boolean,
        onToggleEditMode: () -> Unit,
        onResetGrid: () -> Unit,
        onOpenAddDialog: () -> Unit,
        onResizeCard: (String) -> Unit,
        onMoveCard: (Int, Int) -> Unit,
        onRemoveCard: (String) -> Unit,
        onSelectSection: (String) -> Unit,
    ): List<PrismSection> {
        // 6-domain Settings Information Architecture with cross-page synced progressive cards.
        val allCollections = AuroraSettingsDomains.buildSixDomainCollections(
            context = activity,
            fragment = fragment,
            allItems = allItems,
            itemsByKey = itemsByKey,
            syncState = syncState,
            isTileGrid = isTileGrid,
        )
        if (allCollections.isEmpty()) return emptyList()

        val triggerItemWithAnchor: (PrismPreferenceScreenBridge.CapturedPreferenceItem, ActivityAnchorPayload?) -> Unit = { item, anchor ->
            PrismPreferenceScreenBridge.triggerPreference(fragment, item.preference, anchor)
        }
        val triggerItem: (PrismPreferenceScreenBridge.CapturedPreferenceItem) -> Unit = { item ->
            triggerItemWithAnchor(item, null)
        }

        // 1. Home section
        val homeCollections = if (isTileGrid) {
            val quickNodes = gridSpecs.mapNotNull { spec ->
                val item = itemsByKey[spec.key] ?: return@mapNotNull null
                PrismNode.Action(
                    label = NodeLabel(
                        id = "quick-${item.key}",
                        title = item.title,
                        subtitle = item.summary,
                    ),
                    invoke = { triggerItem(item) },
                    liveTile = LiveTileMeta(preferredSpan = spec.size.toTileSpan(), metric = item.summary),
                    enabled = item.enabled,
                    iconContent = PrismPreferenceScreenBridge.preferenceIconSlot(item.preference, sizeDp = 34),
                )
            }
            if (quickNodes.isEmpty()) {
                emptyList()
            } else {
                listOf(
                    PrismCollection(
                        id = "quick-grid",
                        title = activity.getString(R.string.aurora_ff_quick_grid_title),
                        nodes = quickNodes,
                        role = CollectionRole.PrimaryControls,
                    ),
                )
            }
        } else {
            listOf(
                PrismCollection(
                    id = "home-hero",
                    title = null,
                    nodes = listOf(
                        PrismNode.Custom(
                            label = NodeLabel(
                                id = "home-hero-carousel",
                                title = activity.getString(R.string.aurora_ff_hero_aurora_title),
                            ),
                        ) {
                            PrismHeroCarouselBlock(
                                telemetry = telemetry,
                                onAuroraClick = {
                                    val auroraPref = itemsByKey["top_level_aurora_settings"]
                                    if (auroraPref != null) triggerItem(auroraPref)
                                    else onSelectSection(SECTION_AURORA)
                                },
                                onDeviceClick = { onSelectSection(SECTION_DEVICE) },
                                onStorageClick = {
                                    val storagePref = itemsByKey["top_level_storage"]
                                    if (storagePref != null) triggerItem(storagePref)
                                    else onSelectSection(SECTION_DEVICE)
                                },
                            )
                        },
                    ),
                    role = CollectionRole.PrimaryControls,
                ),
                PrismCollection(
                    id = "home-quick-grid",
                    title = null,
                    nodes = listOf(
                        PrismNode.Custom(
                            label = NodeLabel(
                                id = "home-quick-grid-widget",
                                title = activity.getString(R.string.aurora_ff_quick_grid_title),
                            ),
                        ) {
                            PrismQuickGridBlock(
                                itemsByKey = itemsByKey,
                                gridSpecs = gridSpecs,
                                isEditMode = isEditMode,
                                onToggleEditMode = onToggleEditMode,
                                onResetGrid = onResetGrid,
                                onOpenAddDialog = onOpenAddDialog,
                                onResizeCard = onResizeCard,
                                onMoveCard = onMoveCard,
                                onRemoveCard = onRemoveCard,
                                onTriggerItem = triggerItemWithAnchor,
                            )
                        },
                    ),
                    role = CollectionRole.PrimaryControls,
                ),
                PrismCollection(
                    id = "home-browse-all",
                    title = null,
                    nodes = listOf(
                        PrismNode.Action(
                            label = NodeLabel(
                                id = "home-open-all-settings",
                                title = activity.getString(R.string.aurora_ff_view_all_settings),
                                icon = ICON_ALL,
                            ),
                            invoke = { onSelectSection(SECTION_ALL) },
                        ),
                    ),
                    role = CollectionRole.PrimaryControls,
                ),
            )
        }

        // 2. Aurora Suite section (Banner + progressive deck + featured entries)
        val preferredAuroraKeys = listOf(
            "top_level_aurora_settings",
            "top_level_uwu_settings_ext",
            "top_level_wallpaper",
            "top_level_display",
        )
        val auroraItems = preferredAuroraKeys.mapNotNull { itemsByKey[it] } +
            allItems.filter { item ->
                item.key !in preferredAuroraKeys &&
                    (
                        item.key.contains("aurora", ignoreCase = true) ||
                            item.key.contains("uwu", ignoreCase = true) ||
                            item.key.contains("prism", ignoreCase = true)
                        )
            }
        val auroraNodes = auroraItems.map { item ->
            val fallbackDesc = when (item.key) {
                "top_level_aurora_settings" -> activity.getString(R.string.aurora_ff_hub_aurora_settings_desc)
                "top_level_uwu_settings_ext" -> activity.getString(R.string.aurora_ff_hub_uwu_ext_desc)
                "top_level_wallpaper" -> activity.getString(R.string.aurora_ff_hub_wallpaper_desc)
                "top_level_display" -> activity.getString(R.string.aurora_ff_hub_display_desc)
                else -> item.summary
            }
            PrismNode.Action(
                label = NodeLabel(
                    id = "aurora-${item.key}",
                    title = item.title,
                    subtitle = item.summary ?: fallbackDesc,
                ),
                invoke = { triggerItem(item) },
                liveTile = LiveTileMeta(preferredSpan = TileSpan.Wide, metric = item.summary ?: fallbackDesc),
                enabled = item.enabled,
                iconContent = PrismPreferenceScreenBridge.preferenceIconSlot(
                    item.preference,
                    sizeDp = if (isTileGrid) 34 else 40,
                ),
            )
        }
        val auroraCollections = buildList {
            if (!isTileGrid) {
                add(
                    PrismCollection(
                        id = "aurora-banner",
                        title = null,
                        nodes = listOf(
                            PrismNode.Custom(
                                label = NodeLabel(
                                    id = "aurora-hub-banner",
                                    title = activity.getString(R.string.aurora_ff_hub_header_title),
                                ),
                            ) {
                                PrismAuroraHubBanner()
                            },
                        ),
                        role = CollectionRole.PrimaryControls,
                    ),
                )
                add(
                    AuroraSettingsDomains.buildAuroraHubProgressiveCollection(
                        context = activity,
                        itemsByKey = itemsByKey,
                        fragment = fragment,
                        syncState = syncState,
                    ),
                )
            }
            if (auroraNodes.isNotEmpty()) {
                add(
                    PrismCollection(
                        id = "aurora-hub",
                        title = if (isTileGrid) activity.getString(R.string.aurora_ff_hub_header_title) else null,
                        nodes = auroraNodes,
                        role = CollectionRole.PrimaryControls,
                    ),
                )
            }
        }

        // 3. Device section
        val usedStr = Formatter.formatShortFileSize(activity, telemetry.usedBytes)
        val totalStr = Formatter.formatShortFileSize(activity, telemetry.totalBytes)
        val deviceQuickNodes = listOf(
            "top_level_about_device",
            "top_level_system",
            "top_level_battery",
            "top_level_storage",
        ).mapNotNull { key ->
            itemsByKey[key]?.let { item ->
                PrismNode.Action(
                    label = NodeLabel(
                        id = "dev-${item.key}",
                        title = item.title,
                        subtitle = item.summary,
                    ),
                    invoke = { triggerItem(item) },
                    liveTile = LiveTileMeta(preferredSpan = TileSpan.Wide, metric = item.summary),
                    enabled = item.enabled,
                    iconContent = PrismPreferenceScreenBridge.preferenceIconSlot(
                        item.preference,
                        sizeDp = if (isTileGrid) 34 else 40,
                    ),
                )
            }
        }
        val deviceCollections = if (isTileGrid) {
            listOf(
                PrismCollection(
                    id = "device-overview",
                    title = telemetry.model,
                    nodes = buildList {
                        add(
                            PrismNode.Metric(
                                label = NodeLabel(id = "device-model", title = telemetry.model),
                                value = activity.getString(
                                    R.string.aurora_ff_device_android_version,
                                    telemetry.androidVersion,
                                    telemetry.apiLevel,
                                ),
                                liveTile = LiveTileMeta(preferredSpan = TileSpan.Banner),
                            ),
                        )
                        add(
                            PrismNode.Metric(
                                label = NodeLabel(
                                    id = "device-battery",
                                    title = activity.getString(R.string.aurora_ff_device_battery_label),
                                ),
                                value = if (telemetry.isCharging) {
                                    activity.getString(
                                        R.string.aurora_ff_device_battery_charging,
                                        telemetry.batteryLevel,
                                    )
                                } else {
                                    activity.getString(
                                        R.string.aurora_ff_device_battery_discharging,
                                        telemetry.batteryLevel,
                                        telemetry.batteryTempC,
                                    )
                                },
                                liveTile = LiveTileMeta(preferredSpan = TileSpan.Wide),
                            ),
                        )
                        add(
                            PrismNode.Metric(
                                label = NodeLabel(
                                    id = "device-storage",
                                    title = activity.getString(R.string.aurora_ff_device_storage_label),
                                ),
                                value = activity.getString(
                                    R.string.aurora_ff_device_storage_summary,
                                    usedStr,
                                    totalStr,
                                    telemetry.usedPercent,
                                ),
                                liveTile = LiveTileMeta(preferredSpan = TileSpan.Wide),
                            ),
                        )
                        addAll(deviceQuickNodes)
                    },
                    role = CollectionRole.PrimaryControls,
                ),
            )
        } else {
            buildList {
                add(
                    PrismCollection(
                        id = "device-telemetry",
                        title = null,
                        nodes = listOf(
                            PrismNode.Custom(
                                label = NodeLabel(id = "device-overview-card", title = telemetry.model),
                            ) {
                                PrismDeviceOverviewBlock(
                                    telemetry = telemetry,
                                    onBatteryClick = { itemsByKey["top_level_battery"]?.let(triggerItem) },
                                    onSystemClick = { itemsByKey["top_level_system"]?.let(triggerItem) },
                                    onStorageClick = { itemsByKey["top_level_storage"]?.let(triggerItem) },
                                )
                            },
                        ),
                        role = CollectionRole.PrimaryControls,
                    ),
                )
                if (deviceQuickNodes.isNotEmpty()) {
                    add(
                        PrismCollection(
                            id = "device-shortcuts",
                            title = null,
                            nodes = deviceQuickNodes,
                            role = CollectionRole.PrimaryControls,
                        ),
                    )
                }
            }
        }

        val sections = mutableListOf<PrismSection>()
        if (homeCollections.isNotEmpty()) {
            sections += PrismSection(
                id = SECTION_HOME,
                title = activity.getString(R.string.aurora_ff_tab_home),
                icon = ICON_HOME,
                collections = homeCollections,
            )
        }
        sections += PrismSection(
            id = SECTION_ALL,
            title = activity.getString(R.string.aurora_ff_tab_all),
            icon = ICON_ALL,
            collections = allCollections,
        )
        if (auroraCollections.isNotEmpty()) {
            sections += PrismSection(
                id = SECTION_AURORA,
                title = activity.getString(R.string.aurora_ff_tab_aurora),
                icon = ICON_AURORA,
                collections = auroraCollections,
            )
        }
        if (deviceCollections.isNotEmpty()) {
            sections += PrismSection(
                id = SECTION_DEVICE,
                title = activity.getString(R.string.aurora_ff_tab_device),
                icon = ICON_DEVICE,
                collections = deviceCollections,
            )
        }
        return sections
    }
}
