// SPDX-License-Identifier: Apache-2.0
package com.android.settings.homepage

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.ViewQuilt
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.preference.PreferenceFragmentCompat
import com.android.settings.R
import com.android.settings.aurora.AuroraSettingsSyncStore
import com.android.settings.homepage.PrismPreferenceScreenBridge.CapturedPreferenceItem
import kotlin.math.roundToInt
import org.prismengine.core.CollectionRole
import org.prismengine.core.CollectionTopology
import org.prismengine.core.ControlStyle
import org.prismengine.core.LocalPrismAppearance
import org.prismengine.core.LocalPrismRecipe
import org.prismengine.core.NodeLabel
import org.prismengine.core.PrismCollection
import org.prismengine.core.PrismNode
import org.prismengine.core.TextScope
import org.prismengine.core.choreography.ActivityAnchorPayload
import org.prismengine.core.choreography.ChoreographyPresets
import org.prismengine.core.choreography.ChoreographyRole
import org.prismengine.core.choreography.PrismActivityTransitionBridge
import org.prismengine.core.choreography.PrismChoreographyLab
import org.prismengine.qs.AuroraQsContract

/**
 * Unified 6-Domain Settings Information Architecture & Progressive-Disclosure Control Cards.
 *
 * - Groups all top-level Settings entries into 6 clear domains:
 *   1. Connectivity & Devices
 *   2. Appearance & Prism (includes MistOS/RisingOS/Prism QS card + Choreography Lab debug panel)
 *   3. Display & Interaction
 *   4. Apps & Notifications
 *   5. Privacy, Security & Environment
 *   6. System & Device
 * - Every [PrismProgressiveCard] captures its Compose anchor bounds via [onGloballyPositioned]
 *   and passes an [ActivityAnchorPayload] into [PrismActivityTransitionBridge] so navigating to
 *   SubSettings, Prism Studio, QS Studio, or Lockscreen Studio runs Phase 2 Layout Projection.
 */
object AuroraSettingsDomains {

    enum class Domain(val id: String, val titleRes: Int) {
        CONNECTIVITY("domain-connectivity", R.string.aurora_domain_connectivity),
        APPEARANCE("domain-appearance", R.string.aurora_domain_appearance),
        DISPLAY_INTERACTION("domain-display-interaction", R.string.aurora_domain_display_interaction),
        APPS_NOTIFICATIONS("domain-apps-notifications", R.string.aurora_domain_apps_notifications),
        PRIVACY_ENV("domain-privacy-env", R.string.aurora_domain_privacy_env),
        SYSTEM_DEVICE("domain-system-device", R.string.aurora_domain_system_device),
    }

    enum class ControlCardKind {
        PRISM_THEME,
        LIQUID_GLASS,
        QS_PANEL,
        DYNAMIC_CLOCK,
        STATUS_BAR,
        KEY_MAPPER,
        ENV_HIDE,
        EXTERNAL_DISPLAY,
    }

    private val exactKeyDomain: Map<String, Domain> = mapOf(
        // 1. Connectivity & Devices
        "top_level_network" to Domain.CONNECTIVITY,
        "top_level_connected_devices" to Domain.CONNECTIVITY,
        "top_level_accounts" to Domain.CONNECTIVITY,

        // 2. Appearance & Prism Personalization
        "top_level_aurora_settings" to Domain.APPEARANCE,
        "top_level_wallpaper" to Domain.APPEARANCE,
        "top_level_uwu_settings_ext" to Domain.APPEARANCE,

        // 3. Display & Interaction
        "top_level_display" to Domain.DISPLAY_INTERACTION,
        "top_level_sound" to Domain.DISPLAY_INTERACTION,
        "top_level_accessibility" to Domain.DISPLAY_INTERACTION,

        // 4. Apps & Notifications
        "top_level_apps" to Domain.APPS_NOTIFICATIONS,
        "top_level_notifications" to Domain.APPS_NOTIFICATIONS,
        "top_level_wellbeing" to Domain.APPS_NOTIFICATIONS,

        // 5. Privacy, Security & Environment
        "top_level_security" to Domain.PRIVACY_ENV,
        "top_level_privacy" to Domain.PRIVACY_ENV,
        "top_level_location" to Domain.PRIVACY_ENV,
        "top_level_safety_center" to Domain.PRIVACY_ENV,
        "top_level_emergency" to Domain.PRIVACY_ENV,
        "top_level_google" to Domain.PRIVACY_ENV,

        // 6. System & Device
        "top_level_battery" to Domain.SYSTEM_DEVICE,
        "top_level_storage" to Domain.SYSTEM_DEVICE,
        "top_level_system" to Domain.SYSTEM_DEVICE,
        "top_level_about_device" to Domain.SYSTEM_DEVICE,
        "top_level_support" to Domain.SYSTEM_DEVICE,
    )

    fun domainForKey(key: String): Domain {
        exactKeyDomain[key]?.let { return it }
        val lower = key.lowercase()
        return when {
            lower.contains("network") || lower.contains("wifi") || lower.contains("bluetooth") ||
                lower.contains("connected") || lower.contains("sim") || lower.contains("account") ->
                Domain.CONNECTIVITY

            lower.contains("aurora") || lower.contains("prism") || lower.contains("wallpaper") ||
                lower.contains("theme") || lower.contains("uwu") || lower.contains("clock") ||
                lower.contains("lockscreen") || lower.contains("qs") ->
                Domain.APPEARANCE

            lower.contains("display") || lower.contains("sound") || lower.contains("audio") ||
                lower.contains("access") || lower.contains("gesture") || lower.contains("keymapper") ->
                Domain.DISPLAY_INTERACTION

            lower.contains("app") || lower.contains("notif") || lower.contains("wellbeing") ->
                Domain.APPS_NOTIFICATIONS

            lower.contains("security") || lower.contains("privacy") || lower.contains("location") ||
                lower.contains("safety") || lower.contains("emergency") || lower.contains("google") ||
                lower.contains("hide") || lower.contains("spoof") ->
                Domain.PRIVACY_ENV

            else -> Domain.SYSTEM_DEVICE
        }
    }

    fun buildSixDomainCollections(
        context: Context,
        fragment: PreferenceFragmentCompat,
        allItems: List<CapturedPreferenceItem>,
        itemsByKey: Map<String, CapturedPreferenceItem>,
        syncState: AuroraSettingsSyncStore.State,
        isTileGrid: Boolean,
    ): List<PrismCollection> {
        val grouped = LinkedHashMap<Domain, MutableList<CapturedPreferenceItem>>()
        Domain.values().forEach { grouped[it] = mutableListOf() }
        allItems.forEach { item ->
            grouped.getValue(domainForKey(item.key)) += item
        }

        val collections = mutableListOf<PrismCollection>()
        Domain.values().forEach { domain ->
            val domainItems = grouped.getValue(domain)
            val progressiveKinds = progressiveCardsFor(domain)
            if (domainItems.isEmpty() && progressiveKinds.isEmpty()) return@forEach

            if (!isTileGrid && progressiveKinds.isNotEmpty()) {
                collections += PrismCollection(
                    id = "${domain.id}-controls",
                    title = context.getString(domain.titleRes),
                    nodes = progressiveKinds.map { kind ->
                        progressiveCardNode(
                            context = context,
                            kind = kind,
                            syncState = syncState,
                            itemsByKey = itemsByKey,
                            fragment = fragment,
                        )
                    } + if (domain == Domain.APPEARANCE) {
                        listOf(
                            choreographyLabNode(
                                context = context,
                                itemsByKey = itemsByKey,
                                fragment = fragment,
                            ),
                        )
                    } else {
                        emptyList()
                    },
                    role = CollectionRole.PrimaryControls,
                )
            }

            if (domainItems.isNotEmpty()) {
                collections += PrismCollection(
                    id = domain.id,
                    title = if (!isTileGrid && progressiveKinds.isNotEmpty()) null else context.getString(domain.titleRes),
                    nodes = domainItems.map { item ->
                        PrismPreferenceScreenBridge.toPrismNode(
                            fragment = fragment,
                            item = item,
                            iconSizeDp = if (isTileGrid) 34 else 40,
                        )
                    },
                    role = CollectionRole.PrimaryControls,
                )
            }
        }
        return collections
    }

    fun buildAuroraHubProgressiveCollection(
        context: Context,
        itemsByKey: Map<String, CapturedPreferenceItem>,
        fragment: PreferenceFragmentCompat,
        syncState: AuroraSettingsSyncStore.State,
    ): PrismCollection {
        val allKinds = listOf(
            ControlCardKind.PRISM_THEME,
            ControlCardKind.LIQUID_GLASS,
            ControlCardKind.QS_PANEL,
            ControlCardKind.DYNAMIC_CLOCK,
            ControlCardKind.STATUS_BAR,
            ControlCardKind.KEY_MAPPER,
            ControlCardKind.ENV_HIDE,
            ControlCardKind.EXTERNAL_DISPLAY,
        )
        return PrismCollection(
            id = "aurora-progressive-deck",
            title = context.getString(R.string.aurora_pc_deck_title),
            nodes = allKinds.map { kind ->
                progressiveCardNode(
                    context = context,
                    kind = kind,
                    syncState = syncState,
                    itemsByKey = itemsByKey,
                    fragment = fragment,
                )
            } + choreographyLabNode(
                context = context,
                itemsByKey = itemsByKey,
                fragment = fragment,
            ),
            role = CollectionRole.PrimaryControls,
        )
    }

    private fun progressiveCardsFor(domain: Domain): List<ControlCardKind> = when (domain) {
        Domain.APPEARANCE -> listOf(
            ControlCardKind.PRISM_THEME,
            ControlCardKind.LIQUID_GLASS,
            ControlCardKind.QS_PANEL,
            ControlCardKind.DYNAMIC_CLOCK,
            ControlCardKind.STATUS_BAR,
        )
        Domain.DISPLAY_INTERACTION -> listOf(
            ControlCardKind.KEY_MAPPER,
            ControlCardKind.EXTERNAL_DISPLAY,
        )
        Domain.PRIVACY_ENV -> listOf(
            ControlCardKind.ENV_HIDE,
        )
        else -> emptyList()
    }

    private fun triggerFallbackKey(
        itemsByKey: Map<String, CapturedPreferenceItem>,
        fragment: PreferenceFragmentCompat,
        anchor: ActivityAnchorPayload?,
        vararg keys: String,
    ) {
        for (k in keys) {
            itemsByKey[k]?.let { item ->
                PrismPreferenceScreenBridge.triggerPreference(fragment, item.preference, anchor)
                return
            }
        }
    }

    private fun progressiveCardNode(
        context: Context,
        kind: ControlCardKind,
        syncState: AuroraSettingsSyncStore.State,
        itemsByKey: Map<String, CapturedPreferenceItem>,
        fragment: PreferenceFragmentCompat,
    ): PrismNode.Custom {
        val nodeId = "pc-${kind.name.lowercase()}"
        val nodeTitle = when (kind) {
            ControlCardKind.PRISM_THEME -> context.getString(R.string.aurora_pc_prism_title)
            ControlCardKind.LIQUID_GLASS -> context.getString(R.string.aurora_pc_glass_title)
            ControlCardKind.QS_PANEL -> context.getString(R.string.aurora_pc_qs_title)
            ControlCardKind.DYNAMIC_CLOCK -> context.getString(R.string.aurora_pc_clock_title)
            ControlCardKind.STATUS_BAR -> context.getString(R.string.aurora_pc_statusbar_title)
            ControlCardKind.KEY_MAPPER -> context.getString(R.string.aurora_pc_keymapper_title)
            ControlCardKind.ENV_HIDE -> context.getString(R.string.aurora_pc_envhide_title)
            ControlCardKind.EXTERNAL_DISPLAY -> context.getString(R.string.aurora_pc_extdisp_title)
        }
        return PrismNode.Custom(
            label = NodeLabel(id = nodeId, title = nodeTitle),
        ) {
            when (kind) {
                ControlCardKind.PRISM_THEME -> PrismProgressiveCard(
                    sharedKey = nodeId,
                    icon = Icons.Outlined.AutoAwesome,
                    title = stringResource(R.string.aurora_pc_prism_title),
                    subtitle = stringResource(R.string.aurora_pc_prism_subtitle),
                    checked = syncState.prismEnabled,
                    onCheckedChange = { AuroraSettingsSyncStore.setPrismEnabled(context, it) },
                    presets = listOf(
                        stringResource(R.string.aurora_pc_prism_preset_md3e),
                        stringResource(R.string.aurora_pc_prism_preset_glass),
                        stringResource(R.string.aurora_pc_prism_preset_metro),
                    ),
                    selectedPreset = syncState.prismPresetIndex,
                    onSelectPreset = { AuroraSettingsSyncStore.setPrismPreset(context, it) },
                    onOpenAdvanced = { anchor ->
                        AuroraSettingsSyncStore.openPrismThemeAdvanced(
                            context = context,
                            anchor = anchor,
                            fallback = {
                                triggerFallbackKey(
                                    itemsByKey,
                                    fragment,
                                    anchor,
                                    "top_level_aurora_settings",
                                    "top_level_wallpaper",
                                )
                            },
                        )
                    },
                )

                ControlCardKind.LIQUID_GLASS -> PrismProgressiveCard(
                    sharedKey = nodeId,
                    icon = Icons.Outlined.BlurOn,
                    title = stringResource(R.string.aurora_pc_glass_title),
                    subtitle = stringResource(R.string.aurora_pc_glass_subtitle),
                    checked = syncState.liquidGlassEnabled,
                    onCheckedChange = { AuroraSettingsSyncStore.setLiquidGlassEnabled(context, it) },
                    presets = listOf(
                        stringResource(R.string.aurora_pc_glass_preset_soft),
                        stringResource(R.string.aurora_pc_glass_preset_standard),
                        stringResource(R.string.aurora_pc_glass_preset_clear),
                    ),
                    selectedPreset = syncState.liquidGlassPreset,
                    onSelectPreset = { AuroraSettingsSyncStore.setLiquidGlassPreset(context, it) },
                    onOpenAdvanced = { anchor ->
                        AuroraSettingsSyncStore.openLiquidGlassAdvanced(
                            context = context,
                            anchor = anchor,
                            fallback = {
                                triggerFallbackKey(
                                    itemsByKey,
                                    fragment,
                                    anchor,
                                    "top_level_aurora_settings",
                                    "top_level_display",
                                )
                            },
                        )
                    },
                )

                ControlCardKind.QS_PANEL -> {
                    val qs = syncState.qsConfig
                    val modeText = if (qs.panelMode == AuroraQsContract.PANEL_MODE_SEPARATE) {
                        stringResource(R.string.aurora_pc_qs_mode_separate)
                    } else {
                        stringResource(R.string.aurora_pc_qs_mode_together)
                    }
                    PrismProgressiveCard(
                        sharedKey = nodeId,
                        icon = Icons.Outlined.ViewQuilt,
                        title = stringResource(R.string.aurora_pc_qs_title),
                        subtitle = stringResource(
                            R.string.aurora_pc_qs_subtitle,
                            modeText,
                            qs.systemBlurRadiusPct,
                        ),
                        checked = syncState.qsCustomEnabled,
                        onCheckedChange = { AuroraSettingsSyncStore.setQsCustomEnabled(context, it) },
                        presets = listOf(
                            stringResource(R.string.aurora_pc_qs_preset_stock),
                            stringResource(R.string.aurora_pc_qs_preset_mist),
                            stringResource(R.string.aurora_pc_qs_preset_glass),
                            stringResource(R.string.aurora_pc_qs_preset_ios),
                        ),
                        selectedPreset = syncState.qsPresetIndex,
                        onSelectPreset = { AuroraSettingsSyncStore.setQsPresetIndex(context, it) },
                        onOpenAdvanced = { anchor ->
                            AuroraSettingsSyncStore.openQsStudio(
                                context = context,
                                anchor = anchor,
                                fallback = {
                                    triggerFallbackKey(
                                        itemsByKey,
                                        fragment,
                                        anchor,
                                        "top_level_aurora_settings",
                                        "top_level_display",
                                    )
                                },
                            )
                        },
                    )
                }

                ControlCardKind.DYNAMIC_CLOCK -> {
                    val ls = syncState.lockscreenConfig
                    val activeWidgetCount = ls.widgets.count { it != "none" }
                    val clockSubtitle = buildList {
                        add(stringResource(R.string.aurora_pc_clock_subtitle))
                        if (activeWidgetCount > 0) {
                            add(stringResource(R.string.aurora_pc_ls_widgets_badge, activeWidgetCount))
                        }
                        if (ls.edgeLightEnabled) {
                            add(stringResource(R.string.aurora_pc_ls_edge_light_badge))
                        }
                        if (ls.signature.isNotBlank()) {
                            add(stringResource(R.string.aurora_pc_ls_signature_badge, ls.signature))
                        }
                    }.joinToString(" · ")
                    PrismProgressiveCard(
                        sharedKey = nodeId,
                        icon = Icons.Outlined.Schedule,
                        title = stringResource(R.string.aurora_pc_clock_title),
                        subtitle = clockSubtitle,
                        checked = syncState.dynamicClockEnabled,
                        onCheckedChange = { AuroraSettingsSyncStore.setDynamicClockEnabled(context, it) },
                        presets = listOf(
                            stringResource(R.string.aurora_pc_clock_preset_minimal),
                            stringResource(R.string.aurora_pc_clock_preset_dynamic),
                            stringResource(R.string.aurora_pc_clock_preset_bold),
                            stringResource(R.string.aurora_pc_clock_preset_editorial),
                            stringResource(R.string.aurora_pc_clock_preset_vertical),
                        ),
                        selectedPreset = syncState.dynamicClockStyle,
                        onSelectPreset = { AuroraSettingsSyncStore.setDynamicClockStyle(context, it) },
                        onOpenAdvanced = { anchor ->
                            AuroraSettingsSyncStore.openLockscreenStudio(
                                context = context,
                                anchor = anchor,
                                fallback = {
                                    triggerFallbackKey(
                                        itemsByKey,
                                        fragment,
                                        anchor,
                                        "top_level_wallpaper",
                                        "top_level_display",
                                    )
                                },
                            )
                        },
                    )
                }

                ControlCardKind.STATUS_BAR -> PrismProgressiveCard(
                    sharedKey = nodeId,
                    icon = Icons.Outlined.Tune,
                    title = stringResource(R.string.aurora_pc_statusbar_title),
                    subtitle = stringResource(R.string.aurora_pc_statusbar_subtitle),
                    checked = syncState.statusBarCustomEnabled,
                    onCheckedChange = { AuroraSettingsSyncStore.setStatusBarCustomEnabled(context, it) },
                    presets = listOf(
                        stringResource(R.string.aurora_pc_statusbar_preset_stock),
                        stringResource(R.string.aurora_pc_statusbar_preset_smartisan),
                        stringResource(R.string.aurora_pc_statusbar_preset_win10),
                    ),
                    selectedPreset = syncState.statusBarStyle,
                    onSelectPreset = { AuroraSettingsSyncStore.setStatusBarStyle(context, it) },
                    onOpenAdvanced = { anchor ->
                        AuroraSettingsSyncStore.openStatusBarAdvanced(
                            context = context,
                            anchor = anchor,
                            fallback = {
                                triggerFallbackKey(
                                    itemsByKey,
                                    fragment,
                                    anchor,
                                    "top_level_aurora_settings",
                                    "top_level_display",
                                )
                            },
                        )
                    },
                )

                ControlCardKind.KEY_MAPPER -> PrismProgressiveCard(
                    sharedKey = nodeId,
                    icon = Icons.Outlined.Keyboard,
                    title = stringResource(R.string.aurora_pc_keymapper_title),
                    subtitle = stringResource(
                        R.string.aurora_pc_keymapper_subtitle,
                        syncState.keyMapperActiveRules,
                    ),
                    checked = syncState.keyMapperEnabled,
                    onCheckedChange = { AuroraSettingsSyncStore.setKeyMapperEnabled(context, it) },
                    presets = listOf(
                        stringResource(R.string.aurora_pc_keymapper_preset_bulge),
                        stringResource(R.string.aurora_pc_keymapper_preset_prism),
                        stringResource(R.string.aurora_pc_keymapper_preset_lightbar),
                    ),
                    selectedPreset = syncState.keyMapperPresetIndex,
                    onSelectPreset = { AuroraSettingsSyncStore.setKeyMapperVisualPreset(context, it) },
                    onOpenAdvanced = { anchor ->
                        AuroraSettingsSyncStore.openKeyMapperAdvanced(
                            context = context,
                            anchor = anchor,
                            fallback = {
                                triggerFallbackKey(
                                    itemsByKey,
                                    fragment,
                                    anchor,
                                    "top_level_system",
                                    "top_level_accessibility",
                                )
                            },
                        )
                    },
                )

                ControlCardKind.ENV_HIDE -> PrismProgressiveCard(
                    sharedKey = nodeId,
                    icon = Icons.Outlined.Security,
                    title = stringResource(R.string.aurora_pc_envhide_title),
                    subtitle = stringResource(R.string.aurora_pc_envhide_subtitle),
                    checked = syncState.envHideEnabled,
                    onCheckedChange = { AuroraSettingsSyncStore.setEnvHideEnabled(context, it) },
                    presets = listOf(
                        stringResource(R.string.aurora_pc_envhide_preset_standard),
                        stringResource(R.string.aurora_pc_envhide_preset_strict),
                        stringResource(R.string.aurora_pc_envhide_preset_allowlist),
                    ),
                    selectedPreset = syncState.envHideMode,
                    onSelectPreset = { AuroraSettingsSyncStore.setEnvHideMode(context, it) },
                    onOpenAdvanced = { anchor ->
                        AuroraSettingsSyncStore.openEnvHideAdvanced(
                            context = context,
                            anchor = anchor,
                            fallback = {
                                triggerFallbackKey(
                                    itemsByKey,
                                    fragment,
                                    anchor,
                                    "top_level_uwu_settings_ext",
                                    "top_level_security",
                                    "top_level_privacy",
                                )
                            },
                        )
                    },
                )

                ControlCardKind.EXTERNAL_DISPLAY -> PrismProgressiveCard(
                    sharedKey = nodeId,
                    icon = Icons.Outlined.DesktopWindows,
                    title = stringResource(R.string.aurora_pc_extdisp_title),
                    subtitle = stringResource(R.string.aurora_pc_extdisp_subtitle),
                    checked = syncState.extDisplayEnabled,
                    onCheckedChange = { AuroraSettingsSyncStore.setExtDisplayEnabled(context, it) },
                    presets = listOf(
                        stringResource(R.string.aurora_pc_extdisp_preset_mirror),
                        stringResource(R.string.aurora_pc_extdisp_preset_extend),
                        stringResource(R.string.aurora_pc_extdisp_preset_desktop),
                    ),
                    selectedPreset = syncState.extDisplayMode,
                    onSelectPreset = { AuroraSettingsSyncStore.setExtDisplayMode(context, it) },
                    onOpenAdvanced = { anchor ->
                        AuroraSettingsSyncStore.openExternalDisplayAdvanced(
                            context = context,
                            anchor = anchor,
                            fallback = {
                                triggerFallbackKey(
                                    itemsByKey,
                                    fragment,
                                    anchor,
                                    "top_level_connected_devices",
                                    "top_level_display",
                                )
                            },
                        )
                    },
                )
            }
        }
    }

    private fun choreographyLabNode(
        context: Context,
        itemsByKey: Map<String, CapturedPreferenceItem>,
        fragment: PreferenceFragmentCompat,
    ): PrismNode.Custom = PrismNode.Custom(
        label = NodeLabel(
            id = "prism-choreography-lab",
            title = context.getString(R.string.aurora_choreo_lab_title),
        ),
    ) {
        ChoreographyLabCard(
            onTestBridgeTransition = { anchor ->
                triggerFallbackKey(
                    itemsByKey,
                    fragment,
                    anchor,
                    "top_level_display",
                    "top_level_about_device",
                    "top_level_system",
                )
            },
        )
    }

    /**
     * Progressive-Disclosure Control Card (Outer simple layer + Phase 2 anchor capture):
     * - Master Toggle + Title/Summary + 3..5 quick preset chips on the card.
     * - Tapping the card captures its live Compose bounds and launches the advanced page
     *   through [PrismActivityTransitionBridge].
     */
    @Composable
    fun PrismProgressiveCard(
        sharedKey: String,
        icon: ImageVector,
        title: String,
        subtitle: String,
        checked: Boolean,
        onCheckedChange: (Boolean) -> Unit,
        presets: List<String>,
        selectedPreset: Int,
        onSelectPreset: (Int) -> Unit,
        onOpenAdvanced: (ActivityAnchorPayload?) -> Unit,
    ) {
        val appearance = LocalPrismAppearance.current
        val recipe = LocalPrismRecipe.current
        val colors = MaterialTheme.colorScheme
        val hostView = LocalView.current
        val density = LocalDensity.current
        var boundsInRoot by remember { mutableStateOf<Rect?>(null) }

        val containerColor = if (recipe.collection == CollectionTopology.GroupedCards) {
            colors.surfaceBright
        } else {
            colors.surfaceContainerHigh
        }
        val cornerDp = if (appearance.corner <= 0f) 0f else appearance.corner.coerceIn(0f, 32f)
        val cornerPx = with(density) { cornerDp.dp.toPx() }
        val pillCorner = if (appearance.corner <= 0f) 0.dp else 999.dp
        val border = if (recipe.controls == ControlStyle.AngularFlat) {
            BorderStroke(1.dp, colors.outlineVariant)
        } else {
            null
        }

        Surface(
            onClick = {
                val anchor = boundsInRoot?.let { rect ->
                    PrismActivityTransitionBridge.captureComposeAnchor(
                        boundsInRoot = rect,
                        rootView = hostView,
                        sharedKey = sharedKey,
                        cornerRadiusPx = cornerPx,
                        surfaceColor = containerColor,
                        contentColor = colors.onSurface,
                        title = title,
                        subtitle = subtitle,
                        role = ChoreographyRole.Card,
                        sourcePageId = "settings_homepage",
                    )
                }
                onOpenAdvanced(anchor)
            },
            shape = RoundedCornerShape(cornerDp.dp),
            color = containerColor,
            border = border,
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords ->
                    boundsInRoot = coords.boundsInRoot()
                },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        shape = if (appearance.corner <= 0f) RoundedCornerShape(0.dp) else CircleShape,
                        color = if (checked) colors.primaryContainer else colors.surfaceContainerHighest,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = if (checked) colors.onPrimaryContainer else colors.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = appearance.text.apply(title, TextScope.Title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight(appearance.headingWeight.coerceIn(500, 700)),
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = appearance.text.apply(subtitle, TextScope.Subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Switch(
                        checked = checked,
                        onCheckedChange = onCheckedChange,
                    )

                    Icon(
                        imageVector = Icons.Outlined.ChevronRight,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }

                if (presets.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        presets.forEachIndexed { idx, label ->
                            val selected = checked && selectedPreset == idx
                            Surface(
                                onClick = { onSelectPreset(idx) },
                                shape = RoundedCornerShape(pillCorner),
                                color = if (selected) {
                                    colors.primaryContainer
                                } else {
                                    colors.surfaceContainerHighest.copy(alpha = 0.72f)
                                },
                                border = if (selected) {
                                    BorderStroke(1.dp, colors.primary.copy(alpha = 0.55f))
                                } else {
                                    null
                                },
                            ) {
                                Text(
                                    text = appearance.text.apply(label, TextScope.Button),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (selected) {
                                        colors.onPrimaryContainer
                                    } else {
                                        colors.onSurfaceVariant
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Interactive Choreography Lab panel embedded inside「外观与 Prism 个性化」(`Domain.APPEARANCE`)
     * so Phase 1 (Compose `PrismChoreographyHost`) and Phase 2 (`PrismActivityTransitionBridge`)
     * transitions can be tuned and verified directly on the redesigned Settings homepage.
     */
    @Composable
    fun ChoreographyLabCard(
        onTestBridgeTransition: (ActivityAnchorPayload?) -> Unit,
    ) {
        val appearance = LocalPrismAppearance.current
        val recipe = LocalPrismRecipe.current
        val colors = MaterialTheme.colorScheme
        val hostView = LocalView.current
        val density = LocalDensity.current
        val lab = PrismChoreographyLab.config

        var cardBounds by remember { mutableStateOf<Rect?>(null) }

        val containerColor = if (recipe.collection == CollectionTopology.GroupedCards) {
            colors.surfaceBright
        } else {
            colors.surfaceContainerHigh
        }
        val cornerDp = if (appearance.corner <= 0f) 0f else appearance.corner.coerceIn(0f, 32f)
        val cornerPx = with(density) { cornerDp.dp.toPx() }
        val pillCorner = if (appearance.corner <= 0f) 0.dp else 999.dp
        val border = BorderStroke(
            width = 1.dp,
            color = if (lab.enabled) colors.primary.copy(alpha = 0.55f) else colors.outlineVariant.copy(alpha = 0.5f),
        )

        val presets = listOf(
            ChoreographyPresets.ID_FLUID_MORPH to stringResource(R.string.aurora_choreo_lab_preset_fluid),
            ChoreographyPresets.ID_CRISP_PROJECTION to stringResource(R.string.aurora_choreo_lab_preset_crisp),
            ChoreographyPresets.ID_LIQUID_BREATH to stringResource(R.string.aurora_choreo_lab_preset_breath),
            ChoreographyPresets.ID_OFF to stringResource(R.string.aurora_choreo_lab_preset_off),
        )
        val slowMoOptions = listOf(0.5f to "0.5×", 1f to "1×", 2f to "2×", 4f to "4×")
        val stiffnessVal = (lab.stiffness ?: 420f).coerceIn(120f, 1200f)
        val dampingVal = (lab.dampingRatio ?: 0.85f).coerceIn(0.45f, 1.20f)
        val arcVal = (lab.arcIntensity ?: 0.14f).coerceIn(0f, 0.40f)
        val delayVal = (lab.baseDelayMs ?: 18f).coerceIn(0f, 60f)

        Surface(
            shape = RoundedCornerShape(cornerDp.dp),
            color = containerColor,
            border = border,
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { coords -> cardBounds = coords.boundsInRoot() },
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        shape = if (appearance.corner <= 0f) RoundedCornerShape(0.dp) else CircleShape,
                        color = if (lab.enabled) colors.tertiaryContainer else colors.surfaceContainerHighest,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Outlined.Tune,
                                contentDescription = null,
                                tint = if (lab.enabled) colors.onTertiaryContainer else colors.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = appearance.text.apply(
                                stringResource(R.string.aurora_choreo_lab_title),
                                TextScope.Title,
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight(appearance.headingWeight.coerceIn(500, 700)),
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = appearance.text.apply(
                                stringResource(R.string.aurora_choreo_lab_subtitle),
                                TextScope.Subtitle,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Switch(
                        checked = lab.enabled,
                        onCheckedChange = { PrismChoreographyLab.setEnabled(it) },
                    )
                }

                // Preset hot-switch chips
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    presets.forEach { (presetId, label) ->
                        val selected = lab.enabled && (lab.presetId ?: ChoreographyPresets.ID_FLUID_MORPH) == presetId
                        Surface(
                            onClick = { PrismChoreographyLab.setPreset(presetId) },
                            shape = RoundedCornerShape(pillCorner),
                            color = if (selected) {
                                colors.primaryContainer
                            } else {
                                colors.surfaceContainerHighest.copy(alpha = 0.72f)
                            },
                            border = if (selected) BorderStroke(1.dp, colors.primary.copy(alpha = 0.6f)) else null,
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }

                AnimatedVisibility(visible = lab.enabled) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.aurora_choreo_lab_stiffness, stiffnessVal.roundToInt()),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurface,
                        )
                        Slider(
                            value = stiffnessVal,
                            onValueChange = { PrismChoreographyLab.setSpring(stiffness = it) },
                            valueRange = 120f..1200f,
                        )

                        Text(
                            text = stringResource(R.string.aurora_choreo_lab_damping, dampingVal),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurface,
                        )
                        Slider(
                            value = dampingVal,
                            onValueChange = { PrismChoreographyLab.setSpring(dampingRatio = it) },
                            valueRange = 0.45f..1.20f,
                        )

                        Text(
                            text = stringResource(R.string.aurora_choreo_lab_arc, arcVal),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurface,
                        )
                        Slider(
                            value = arcVal,
                            onValueChange = { PrismChoreographyLab.setArcIntensity(it) },
                            valueRange = 0f..0.40f,
                        )

                        Text(
                            text = stringResource(R.string.aurora_choreo_lab_delay, delayVal.roundToInt()),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurface,
                        )
                        Slider(
                            value = delayVal,
                            onValueChange = { PrismChoreographyLab.setBaseDelayMs(it) },
                            valueRange = 0f..60f,
                        )

                        // Slow-motion scale row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.aurora_choreo_lab_slowmo),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.onSurface,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                slowMoOptions.forEach { (scale, text) ->
                                    val active = kotlin.math.abs(lab.slowMotionScale - scale) < 0.05f
                                    Surface(
                                        onClick = { PrismChoreographyLab.setSlowMotionScale(scale) },
                                        shape = RoundedCornerShape(pillCorner),
                                        color = if (active) colors.secondaryContainer else colors.surfaceContainerHighest,
                                    ) {
                                        Text(
                                            text = text,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                            color = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        )
                                    }
                                }
                            }
                        }

                        // Anchor wireframe overlay toggle
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.aurora_choreo_lab_wireframes),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Switch(
                                checked = lab.showAnchorWireframes,
                                onCheckedChange = { PrismChoreographyLab.setShowAnchorWireframes(it) },
                            )
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        // Action row: Test Phase 2 Bridge + Reset Lab
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FilledTonalButton(
                                onClick = {
                                    val anchor = cardBounds?.let { rect ->
                                        PrismActivityTransitionBridge.captureComposeAnchor(
                                            boundsInRoot = rect,
                                            rootView = hostView,
                                            sharedKey = "choreography-lab-test-bridge",
                                            cornerRadiusPx = cornerPx,
                                            surfaceColor = containerColor,
                                            contentColor = colors.onSurface,
                                            title = "Choreography Lab",
                                            role = ChoreographyRole.Card,
                                            sourcePageId = "settings_appearance_lab",
                                        )
                                    }
                                    onTestBridgeTransition(anchor)
                                },
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = colors.primaryContainer,
                                    contentColor = colors.onPrimaryContainer,
                                ),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(stringResource(R.string.aurora_choreo_lab_test_bridge))
                            }

                            TextButton(onClick = { PrismChoreographyLab.reset() }) {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(stringResource(R.string.aurora_choreo_lab_reset))
                            }
                        }
                    }
                }
            }
        }
    }
}
