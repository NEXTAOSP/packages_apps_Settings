// SPDX-License-Identifier: Apache-2.0
package com.android.settings.aurora

import android.app.Activity
import android.app.settings.SettingsEnums
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.android.settings.R
import com.android.settings.core.SubSettingLauncher
import org.json.JSONObject
import org.prismengine.core.choreography.ActivityAnchorPayload
import org.prismengine.core.choreography.PrismActivityTransitionBridge
import org.prismengine.lockscreen.AuroraLockscreenContract
import org.prismengine.qs.AuroraQsContract

/**
 * Single Source of Truth for Aurora's progressive-disclosure controls shared across:
 *   1. The redesigned 6-domain Settings homepage ("All settings" & "Aurora" tabs),
 *   2. SubSettings / Aurora Settings / System Extensions advanced pages, and
 *   3. Prism Studio, Lockscreen Studio, and MistOS/RisingOS/Prism QS Studio.
 *
 * Every simple toggle or preset chip writes directly to the same Settings.Secure / Settings.System
 * keys observed by SystemUI, Launcher3, PrismThemePublication, and advanced pages, and launches
 * destination Activities via Phase 2 [PrismActivityTransitionBridge] whenever a source anchor
 * payload is supplied.
 */
object AuroraSettingsSyncStore {

    // --- Prism Theme ---
    const val SECURE_PRISM_ACTIVE_PACK = "prism_active_pack_id"
    const val SECURE_PRISM_ENABLED = "aurora_prism_theme_enabled"
    const val PACK_MD3E = "md3-expressive"
    const val PACK_LIQUID_GLASS = "liquid-glass-aurora"
    const val PACK_WIN10_METRO = "win10-metro"

    // --- Liquid Glass / Blur ---
    const val SECURE_LIQUID_GLASS_ENABLED = "aurora_liquid_glass_enabled"
    const val SECURE_LIQUID_GLASS_PRESET = "aurora_liquid_glass_preset" // 0=soft, 1=standard, 2=clear
    const val GLOBAL_DISABLE_WINDOW_BLURS = "disable_window_blurs"

    // --- Dynamic Clock / Lockscreen / AOD (aligned with AuroraLockscreenContract) ---
    const val SECURE_DYNAMIC_CLOCK_ENABLED = AuroraLockscreenContract.KEY_ENABLED
    const val SECURE_DYNAMIC_CLOCK_STYLE = AuroraLockscreenContract.KEY_STYLE

    // --- Status Bar ---
    const val SYSTEM_STATUSBAR_STYLE = "aurora_statusbar_style" // 0=stock, 1=smartisan, 2=win10
    const val SYSTEM_STATUSBAR_CUSTOM_ENABLED = "aurora_statusbar_custom_enabled"

    // --- Key Mapper (decoupled JSON persistence so Settings compiles without optional keymapper pkg) ---
    const val SECURE_KEYMAPPER_CONFIG = "aurora_keymapper_config"
    const val KEYMAPPER_FRAGMENT_CLASS = "com.android.settings.aurora.keymapper.AuroraKeyMapperSettings"
    const val KEYMAPPER_LAB_FRAGMENT_CLASS = "com.android.settings.aurora.keymapper.AuroraKeyFeedbackLabFragment"
    const val VISUAL_STYLE_EDGE_BULGE = "EDGE_BULGE"
    const val VISUAL_STYLE_PRISM_GLASS = "PRISM_GLASS"
    const val VISUAL_STYLE_LIGHT_BAR = "LIGHT_BAR"

    // --- Environment Hide ---
    const val SECURE_ENV_HIDE_ENABLED = "aurora_env_hide_enabled"
    const val SECURE_ENV_HIDE_MODE = "aurora_env_hide_mode" // 0=standard, 1=strict, 2=allowlist

    // --- External Display ---
    const val SECURE_EXT_DISPLAY_ENABLED = "aurora_ext_display_enabled"
    const val SECURE_EXT_DISPLAY_MODE = "aurora_ext_display_mode" // 0=mirror, 1=extend, 2=desktop

    private const val PRISM_STUDIO_PKG = "org.prismengine.studio"
    private const val PRISM_STUDIO_ACTIVITY = "org.prismengine.studio.MainActivity"

    data class State(
        val prismEnabled: Boolean,
        val prismPackId: String,
        val liquidGlassEnabled: Boolean,
        val liquidGlassPreset: Int,
        val dynamicClockEnabled: Boolean,
        val dynamicClockStyle: Int,
        val lockscreenConfig: AuroraLockscreenContract.Config,
        val qsConfig: AuroraQsContract.Config,
        val statusBarCustomEnabled: Boolean,
        val statusBarStyle: Int,
        val keyMapperEnabled: Boolean,
        val keyMapperVisualStyle: String,
        val keyMapperActiveRules: Int,
        val envHideEnabled: Boolean,
        val envHideMode: Int,
        val extDisplayEnabled: Boolean,
        val extDisplayMode: Int,
    ) {
        val prismPresetIndex: Int
            get() = when (prismPackId) {
                PACK_LIQUID_GLASS -> 1
                PACK_WIN10_METRO -> 2
                else -> 0
            }

        val qsPresetIndex: Int
            get() = when (qsConfig.prismPreset) {
                AuroraQsContract.PRESET_MIST_FROSTED -> 1
                AuroraQsContract.PRESET_PRISM_LIQUID_GLASS -> 2
                AuroraQsContract.PRESET_IOS_FUSION -> 3
                else -> 0
            }

        val qsCustomEnabled: Boolean
            get() = qsConfig.qsStyle != AuroraQsContract.QS_STYLE_A17 ||
                qsConfig.prismPreset != AuroraQsContract.PRESET_STOCK_A17 ||
                qsConfig.widgetsEnabled

        val keyMapperPresetIndex: Int
            get() = when (keyMapperVisualStyle) {
                VISUAL_STYLE_PRISM_GLASS -> 1
                VISUAL_STYLE_LIGHT_BAR -> 2
                else -> 0
            }
    }

    private data class KeyMapperSummary(
        val enabled: Boolean,
        val visualStyle: String,
        val activeRules: Int,
    )

    private val observedSecureKeys: List<String> = buildList {
        add(SECURE_PRISM_ACTIVE_PACK)
        add(SECURE_PRISM_ENABLED)
        add(SECURE_LIQUID_GLASS_ENABLED)
        add(SECURE_LIQUID_GLASS_PRESET)
        addAll(AuroraLockscreenContract.ALL_SECURE_KEYS)
        addAll(AuroraQsContract.ALL_SECURE_KEYS)
        add(SECURE_KEYMAPPER_CONFIG)
        add(SECURE_ENV_HIDE_ENABLED)
        add(SECURE_ENV_HIDE_MODE)
        add(SECURE_EXT_DISPLAY_ENABLED)
        add(SECURE_EXT_DISPLAY_MODE)
    }.distinct()

    private val observedSystemKeys: List<String> = buildList {
        add(SYSTEM_STATUSBAR_STYLE)
        add(SYSTEM_STATUSBAR_CUSTOM_ENABLED)
        addAll(AuroraQsContract.ALL_SYSTEM_KEYS)
    }.distinct()

    fun read(context: Context): State {
        val cr = context.contentResolver
        val packId = readSecureString(cr, SECURE_PRISM_ACTIVE_PACK, PACK_MD3E)
        val prismEnabled = readSecureInt(cr, SECURE_PRISM_ENABLED, 1) != 0
        val blurDisabled = runCatching {
            Settings.Global.getInt(cr, GLOBAL_DISABLE_WINDOW_BLURS, 0) != 0
        }.getOrDefault(false)
        val glassEnabled = readSecureInt(cr, SECURE_LIQUID_GLASS_ENABLED, if (blurDisabled) 0 else 1) != 0
        val glassPreset = readSecureInt(cr, SECURE_LIQUID_GLASS_PRESET, 1).coerceIn(0, 2)
        val lsConfig = AuroraLockscreenContract.read(cr)
        val qsConfig = AuroraQsContract.read(cr)
        val sbEnabled = readSystemInt(cr, SYSTEM_STATUSBAR_CUSTOM_ENABLED, 1) != 0
        val sbStyle = readSystemInt(cr, SYSTEM_STATUSBAR_STYLE, 0).coerceIn(0, 2)
        val km = readKeyMapperSummary(cr)
        val envEnabled = readSecureInt(cr, SECURE_ENV_HIDE_ENABLED, 0) != 0
        val envMode = readSecureInt(cr, SECURE_ENV_HIDE_MODE, 0).coerceIn(0, 2)
        val extEnabled = readSecureInt(cr, SECURE_EXT_DISPLAY_ENABLED, 1) != 0
        val extMode = readSecureInt(cr, SECURE_EXT_DISPLAY_MODE, 1).coerceIn(0, 2)

        return State(
            prismEnabled = prismEnabled,
            prismPackId = packId,
            liquidGlassEnabled = glassEnabled,
            liquidGlassPreset = glassPreset,
            dynamicClockEnabled = lsConfig.enabled,
            dynamicClockStyle = lsConfig.style.coerceIn(0, AuroraLockscreenContract.STYLE_VERTICAL),
            lockscreenConfig = lsConfig,
            qsConfig = qsConfig,
            statusBarCustomEnabled = sbEnabled,
            statusBarStyle = sbStyle,
            keyMapperEnabled = km.enabled,
            keyMapperVisualStyle = km.visualStyle,
            keyMapperActiveRules = km.activeRules,
            envHideEnabled = envEnabled,
            envHideMode = envMode,
            extDisplayEnabled = extEnabled,
            extDisplayMode = extMode,
        )
    }

    @Composable
    fun rememberState(): State {
        val context = LocalContext.current
        var tick by remember { mutableIntStateOf(0) }
        DisposableEffect(context) {
            val cr = context.contentResolver
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    tick++
                }
            }
            observedSecureKeys.forEach { key ->
                runCatching { cr.registerContentObserver(Settings.Secure.getUriFor(key), false, observer) }
            }
            observedSystemKeys.forEach { key ->
                runCatching { cr.registerContentObserver(Settings.System.getUriFor(key), false, observer) }
            }
            runCatching {
                cr.registerContentObserver(Settings.Global.getUriFor(GLOBAL_DISABLE_WINDOW_BLURS), false, observer)
            }
            onDispose { runCatching { cr.unregisterContentObserver(observer) } }
        }
        return remember(tick) { read(context) }
    }

    // --- Write APIs (Synchronized across homepage & advanced pages) ---

    fun setPrismEnabled(context: Context, enabled: Boolean) {
        writeSecureInt(context.contentResolver, SECURE_PRISM_ENABLED, if (enabled) 1 else 0)
        if (!enabled) {
            writeSecureString(context.contentResolver, SECURE_PRISM_ACTIVE_PACK, PACK_MD3E)
        }
    }

    fun setPrismPreset(context: Context, index: Int) {
        val pack = when (index) {
            1 -> PACK_LIQUID_GLASS
            2 -> PACK_WIN10_METRO
            else -> PACK_MD3E
        }
        writeSecureInt(context.contentResolver, SECURE_PRISM_ENABLED, 1)
        writeSecureString(context.contentResolver, SECURE_PRISM_ACTIVE_PACK, pack)
    }

    fun setLiquidGlassEnabled(context: Context, enabled: Boolean) {
        val cr = context.contentResolver
        writeSecureInt(cr, SECURE_LIQUID_GLASS_ENABLED, if (enabled) 1 else 0)
        runCatching {
            Settings.Global.putInt(cr, GLOBAL_DISABLE_WINDOW_BLURS, if (enabled) 0 else 1)
        }
        // Keep MistOS/Prism QS blur radius aligned when toggled from homepage.
        if (enabled) {
            val currentPct = readSecureInt(cr, AuroraQsContract.KEY_SYSTEM_BLUR_RADIUS_PCT, 0)
            if (currentPct <= 0) {
                writeSecureInt(cr, AuroraQsContract.KEY_SYSTEM_BLUR_RADIUS_PCT, 60)
            }
        }
    }

    fun setLiquidGlassPreset(context: Context, preset: Int) {
        val cr = context.contentResolver
        val clamped = preset.coerceIn(0, 2)
        writeSecureInt(cr, SECURE_LIQUID_GLASS_ENABLED, 1)
        writeSecureInt(cr, SECURE_LIQUID_GLASS_PRESET, clamped)
        runCatching { Settings.Global.putInt(cr, GLOBAL_DISABLE_WINDOW_BLURS, 0) }
        val blurPct = when (clamped) {
            0 -> 45
            1 -> 65
            else -> 90
        }
        writeSecureInt(cr, AuroraQsContract.KEY_SYSTEM_BLUR_RADIUS_PCT, blurPct)
    }

    fun setQsCustomEnabled(context: Context, enabled: Boolean) {
        val cr = context.contentResolver
        if (enabled) {
            val current = AuroraQsContract.read(cr)
            val targetPreset = if (current.prismPreset == AuroraQsContract.PRESET_STOCK_A17) {
                AuroraQsContract.PRESET_PRISM_LIQUID_GLASS
            } else {
                current.prismPreset
            }
            AuroraQsContract.applyPreset(context, targetPreset)
        } else {
            AuroraQsContract.applyPreset(context, AuroraQsContract.PRESET_STOCK_A17)
            writeSecureInt(cr, AuroraQsContract.KEY_QS_WIDGETS_ENABLED, 0)
        }
    }

    fun setQsPresetIndex(context: Context, index: Int) {
        val preset = when (index.coerceIn(0, 3)) {
            1 -> AuroraQsContract.PRESET_MIST_FROSTED
            2 -> AuroraQsContract.PRESET_PRISM_LIQUID_GLASS
            3 -> AuroraQsContract.PRESET_IOS_FUSION
            else -> AuroraQsContract.PRESET_STOCK_A17
        }
        AuroraQsContract.applyPreset(context, preset)
    }

    fun setDynamicClockEnabled(context: Context, enabled: Boolean) {
        AuroraLockscreenContract.writeEnabled(context, enabled)
    }

    fun setDynamicClockStyle(context: Context, style: Int) {
        AuroraLockscreenContract.writeStyle(context, style)
    }

    fun setStatusBarCustomEnabled(context: Context, enabled: Boolean) {
        writeSystemInt(context.contentResolver, SYSTEM_STATUSBAR_CUSTOM_ENABLED, if (enabled) 1 else 0)
    }

    fun setStatusBarStyle(context: Context, style: Int) {
        val cr = context.contentResolver
        writeSystemInt(cr, SYSTEM_STATUSBAR_CUSTOM_ENABLED, 1)
        writeSystemInt(cr, SYSTEM_STATUSBAR_STYLE, style.coerceIn(0, 2))
    }

    fun setKeyMapperEnabled(context: Context, enabled: Boolean) {
        updateKeyMapperJson(context.contentResolver) { root ->
            root.put("enabled", enabled)
        }
    }

    fun setKeyMapperVisualPreset(context: Context, index: Int) {
        val style = when (index) {
            1 -> VISUAL_STYLE_PRISM_GLASS
            2 -> VISUAL_STYLE_LIGHT_BAR
            else -> VISUAL_STYLE_EDGE_BULGE
        }
        updateKeyMapperJson(context.contentResolver) { root ->
            root.put("enabled", true)
            root.put("visualStyle", style)
        }
    }

    fun setEnvHideEnabled(context: Context, enabled: Boolean) {
        writeSecureInt(context.contentResolver, SECURE_ENV_HIDE_ENABLED, if (enabled) 1 else 0)
    }

    fun setEnvHideMode(context: Context, mode: Int) {
        val cr = context.contentResolver
        writeSecureInt(cr, SECURE_ENV_HIDE_ENABLED, 1)
        writeSecureInt(cr, SECURE_ENV_HIDE_MODE, mode.coerceIn(0, 2))
    }

    fun setExtDisplayEnabled(context: Context, enabled: Boolean) {
        writeSecureInt(context.contentResolver, SECURE_EXT_DISPLAY_ENABLED, if (enabled) 1 else 0)
    }

    fun setExtDisplayMode(context: Context, mode: Int) {
        val cr = context.contentResolver
        writeSecureInt(cr, SECURE_EXT_DISPLAY_ENABLED, 1)
        writeSecureInt(cr, SECURE_EXT_DISPLAY_MODE, mode.coerceIn(0, 2))
    }

    // --- Advanced Page Launchers (wired to Phase 2 PrismActivityTransitionBridge) ---

    fun launchWithBridge(
        context: Context,
        intent: Intent,
        anchor: ActivityAnchorPayload? = null,
    ): Boolean {
        val activity = context.findActivity()
        return runCatching {
            if (activity != null && anchor != null) {
                PrismActivityTransitionBridge.launchActivity(activity, intent, anchor)
            } else {
                if (activity == null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
            true
        }.getOrDefault(false)
    }

    fun launchSubSettingsFragment(
        context: Context,
        fragmentClassName: String,
        titleRes: Int = 0,
        anchor: ActivityAnchorPayload? = null,
    ): Boolean {
        val launcher = SubSettingLauncher(context)
            .setDestination(fragmentClassName)
            .setSourceMetricsCategory(SettingsEnums.SETTINGS_HOMEPAGE)
        if (titleRes != 0) {
            launcher.setTitleRes(titleRes)
        }
        val intent = runCatching { launcher.toIntent() }.getOrNull() ?: return false
        return launchWithBridge(context, intent, anchor)
    }

    fun openPrismThemeAdvanced(
        context: Context,
        fallback: () -> Unit,
        anchor: ActivityAnchorPayload? = null,
    ) {
        val intent = Intent().apply {
            component = ComponentName(PRISM_STUDIO_PKG, PRISM_STUDIO_ACTIVITY)
        }
        if (!launchWithBridge(context, intent, anchor)) {
            fallback()
        }
    }

    fun openLiquidGlassAdvanced(
        context: Context,
        fallback: () -> Unit,
        anchor: ActivityAnchorPayload? = null,
    ) {
        val intent = Intent().apply {
            component = ComponentName(PRISM_STUDIO_PKG, PRISM_STUDIO_ACTIVITY)
            putExtra("initial_tab", "optics")
        }
        if (!launchWithBridge(context, intent, anchor)) {
            fallback()
        }
    }

    fun openQsStudio(
        context: Context,
        fallback: () -> Unit,
        anchor: ActivityAnchorPayload? = null,
    ) {
        val studioIntent = AuroraQsContract.createStudioIntent()
        if (!launchWithBridge(context, studioIntent, anchor)) {
            fallback()
        }
    }

    fun openLockscreenStudio(
        context: Context,
        fallback: () -> Unit,
        anchor: ActivityAnchorPayload? = null,
    ) {
        val studioIntent = AuroraLockscreenContract.createStudioIntent()
        if (!launchWithBridge(context, studioIntent, anchor)) {
            fallback()
        }
    }

    fun openStatusBarAdvanced(
        context: Context,
        fallback: () -> Unit,
        anchor: ActivityAnchorPayload? = null,
    ) {
        val studioIntent = AuroraQsContract.createStudioIntent().apply {
            putExtra("initial_tab", "statusbar")
        }
        if (!launchWithBridge(context, studioIntent, anchor)) {
            fallback()
        }
    }

    fun openKeyMapperAdvanced(
        context: Context,
        fallback: () -> Unit = {},
        anchor: ActivityAnchorPayload? = null,
    ) {
        val exists = runCatching { Class.forName(KEYMAPPER_FRAGMENT_CLASS) }.isSuccess
        if (exists && launchSubSettingsFragment(context, KEYMAPPER_FRAGMENT_CLASS, R.string.aurora_keymapper_title, anchor)) {
            return
        }
        fallback()
    }

    fun openKeyMapperFeedbackLab(
        context: Context,
        fallback: () -> Unit = {},
        anchor: ActivityAnchorPayload? = null,
    ) {
        val exists = runCatching { Class.forName(KEYMAPPER_LAB_FRAGMENT_CLASS) }.isSuccess
        if (exists && launchSubSettingsFragment(context, KEYMAPPER_LAB_FRAGMENT_CLASS, R.string.aurora_keymapper_lab_title, anchor)) {
            return
        }
        fallback()
    }

    fun openEnvHideAdvanced(
        context: Context,
        fallback: () -> Unit,
        anchor: ActivityAnchorPayload? = null,
    ) {
        fallback()
    }

    fun openExternalDisplayAdvanced(
        context: Context,
        fallback: () -> Unit,
        anchor: ActivityAnchorPayload? = null,
    ) {
        fallback()
    }

    // --- Internal Helpers ---

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }

    private fun readKeyMapperSummary(cr: ContentResolver): KeyMapperSummary {
        val raw = readSecureString(cr, SECURE_KEYMAPPER_CONFIG, "")
        if (raw.isBlank()) {
            return KeyMapperSummary(enabled = false, visualStyle = VISUAL_STYLE_EDGE_BULGE, activeRules = 0)
        }
        return runCatching {
            val obj = JSONObject(raw)
            val enabled = obj.optBoolean("enabled", false)
            val style = obj.optString("visualStyle", VISUAL_STYLE_EDGE_BULGE).ifBlank { VISUAL_STYLE_EDGE_BULGE }
            val rulesArr = obj.optJSONArray("rules")
            var activeCount = 0
            if (rulesArr != null) {
                for (i in 0 until rulesArr.length()) {
                    val item = rulesArr.optJSONObject(i) ?: continue
                    if (item.optBoolean("enabled", true)) activeCount++
                }
            }
            KeyMapperSummary(enabled = enabled, visualStyle = style, activeRules = activeCount)
        }.getOrDefault(KeyMapperSummary(enabled = false, visualStyle = VISUAL_STYLE_EDGE_BULGE, activeRules = 0))
    }

    private fun updateKeyMapperJson(cr: ContentResolver, mutate: (JSONObject) -> Unit) {
        runCatching {
            val raw = readSecureString(cr, SECURE_KEYMAPPER_CONFIG, "")
            val root = if (raw.isNotBlank()) runCatching { JSONObject(raw) }.getOrElse { JSONObject() } else JSONObject()
            mutate(root)
            writeSecureString(cr, SECURE_KEYMAPPER_CONFIG, root.toString())
        }
    }

    private fun readSecureInt(cr: ContentResolver, key: String, def: Int): Int =
        runCatching { Settings.Secure.getInt(cr, key, def) }.getOrDefault(def)

    private fun readSecureString(cr: ContentResolver, key: String, def: String): String =
        runCatching { Settings.Secure.getString(cr, key) }.getOrNull()?.takeIf { it.isNotBlank() } ?: def

    private fun writeSecureInt(cr: ContentResolver, key: String, value: Int) {
        runCatching { Settings.Secure.putInt(cr, key, value) }
    }

    private fun writeSecureString(cr: ContentResolver, key: String, value: String) {
        runCatching { Settings.Secure.putString(cr, key, value) }
    }

    private fun readSystemInt(cr: ContentResolver, key: String, def: Int): Int =
        runCatching { Settings.System.getInt(cr, key, def) }.getOrDefault(def)

    private fun writeSystemInt(cr: ContentResolver, key: String, value: Int) {
        runCatching { Settings.System.putInt(cr, key, value) }
    }
}
