// SPDX-License-Identifier: Apache-2.0
package com.android.settings.homepage

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemProperties
import android.provider.Settings
import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import com.android.settings.R
import com.android.settings.homepage.PrismPreferenceScreenBridge.CapturedPreferenceItem
import org.prismengine.core.CollectionTopology
import org.prismengine.core.ControlStyle
import org.prismengine.core.LocalPrismAppearance
import org.prismengine.core.LocalPrismRecipe
import org.prismengine.core.PrismAppearance
import org.prismengine.core.TextScope
import org.prismengine.core.TileSpan
import org.prismengine.core.choreography.ActivityAnchorPayload
import org.prismengine.core.choreography.ChoreographyRole
import org.prismengine.core.choreography.PrismActivityTransitionBridge

internal enum class FreeFlowCardSize {
    SMALL,
    WIDE,
    TALL,
    ;

    fun next(): FreeFlowCardSize = when (this) {
        SMALL -> WIDE
        WIDE -> TALL
        TALL -> SMALL
    }

    fun toTileSpan(): TileSpan = when (this) {
        SMALL -> TileSpan.Square
        WIDE -> TileSpan.Banner
        TALL -> TileSpan.Square
    }
}

internal data class FreeFlowCardSpec(
    val key: String,
    val size: FreeFlowCardSize,
)

internal data class DeviceTelemetry(
    val model: String,
    val osName: String,
    val androidVersion: String,
    val apiLevel: Int,
    val buildDisplay: String,
    val batteryLevel: Int,
    val isCharging: Boolean,
    val batteryTempC: Float,
    val usedBytes: Long,
    val totalBytes: Long,
    val freeBytes: Long,
) {
    val usedRatio: Float
        get() = if (totalBytes > 0L) (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

    val usedPercent: Int
        get() = (usedRatio * 100f).toInt().coerceIn(0, 100)
}

internal object FreeFlowGridStore {
    private const val PREFS_NAME = "aurora_freeflow_settings_prefs"
    private const val KEY_GRID_SPEC = "grid_spec_v1"
    private const val EMPTY_SENTINEL = "__empty__"

    val defaultSpecs: List<FreeFlowCardSpec> = listOf(
        FreeFlowCardSpec("top_level_network", FreeFlowCardSize.WIDE),
        FreeFlowCardSpec("top_level_connected_devices", FreeFlowCardSize.SMALL),
        FreeFlowCardSpec("top_level_display", FreeFlowCardSize.SMALL),
        FreeFlowCardSpec("top_level_battery", FreeFlowCardSize.SMALL),
        FreeFlowCardSpec("top_level_sound", FreeFlowCardSize.SMALL),
        FreeFlowCardSpec("top_level_apps", FreeFlowCardSize.WIDE),
        FreeFlowCardSpec("top_level_storage", FreeFlowCardSize.SMALL),
        FreeFlowCardSpec("top_level_system", FreeFlowCardSize.SMALL),
    )

    fun load(context: Context): List<FreeFlowCardSpec> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_GRID_SPEC, null)
            ?: return defaultSpecs
        if (raw == EMPTY_SENTINEL) return emptyList()
        if (raw.isBlank()) return defaultSpecs

        val seen = LinkedHashSet<String>()
        val parsed = raw.split(';').mapNotNull { entry ->
            val parts = entry.split(':')
            if (parts.size != 2 || parts[0].isBlank()) return@mapNotNull null
            // Migrate legacy invalid key to the actual top_level_settings.xml key.
            val normalizedKey = if (parts[0] == "top_level_bluetooth") {
                "top_level_connected_devices"
            } else {
                parts[0]
            }
            if (!seen.add(normalizedKey)) return@mapNotNull null
            val size = runCatching { FreeFlowCardSize.valueOf(parts[1]) }
                .getOrDefault(FreeFlowCardSize.SMALL)
            FreeFlowCardSpec(normalizedKey, size)
        }
        return if (parsed.isNotEmpty()) parsed else defaultSpecs
    }

    fun save(context: Context, specs: List<FreeFlowCardSpec>) {
        val encoded = if (specs.isEmpty()) {
            EMPTY_SENTINEL
        } else {
            specs.joinToString(";") { "${it.key}:${it.size.name}" }
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_GRID_SPEC, encoded)
            .apply()
    }

    fun reset(context: Context): List<FreeFlowCardSpec> {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_GRID_SPEC)
            .apply()
        return defaultSpecs
    }
}

internal fun readDeviceTelemetry(context: Context, batteryIntent: Intent? = null): DeviceTelemetry {
    val battery = batteryIntent ?: runCatching {
        context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }.getOrNull()
    val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
    val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
    val pct = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt().coerceIn(0, 100) else 0
    val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
        status == BatteryManager.BATTERY_STATUS_FULL
    val tempTenths = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
    val tempC = tempTenths / 10f

    val (totalBytes, freeBytes) = runCatching {
        val stat = StatFs(Environment.getDataDirectory().path)
        stat.totalBytes to stat.availableBytes
    }.getOrDefault(0L to 0L)
    val usedBytes = (totalBytes - freeBytes).coerceAtLeast(0L)

    val deviceName = runCatching {
        Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)
    }.getOrNull()?.takeIf { it.isNotBlank() }
        ?: Build.MODEL?.takeIf { it.isNotBlank() }
        ?: "Aurora Device"

    val osRelease = runCatching {
        SystemProperties.get("ro.aurora.release", "")
            .ifBlank { SystemProperties.get("ro.uwu.release", "") }
    }.getOrDefault("")
    val osName = if (osRelease.isNotBlank()) "AuroraAOSP $osRelease" else "AuroraAOSP"

    return DeviceTelemetry(
        model = deviceName,
        osName = osName,
        androidVersion = Build.VERSION.RELEASE ?: "",
        apiLevel = Build.VERSION.SDK_INT,
        buildDisplay = Build.DISPLAY ?: "",
        batteryLevel = pct,
        isCharging = charging,
        batteryTempC = tempC,
        usedBytes = usedBytes,
        totalBytes = totalBytes,
        freeBytes = freeBytes,
    )
}

@Composable
internal fun rememberDeviceTelemetry(refreshTick: Int): DeviceTelemetry {
    val context = LocalContext.current
    var telemetry by remember(refreshTick) { mutableStateOf(readDeviceTelemetry(context)) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                telemetry = readDeviceTelemetry(context, intent)
            }
        }
        runCatching {
            context.registerReceiver(
                receiver,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                Context.RECEIVER_NOT_EXPORTED,
            )
        }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    return telemetry
}

@Composable
private fun prismCardContainerColor(): Color {
    val recipe = LocalPrismRecipe.current
    return if (recipe.collection == CollectionTopology.GroupedCards) {
        MaterialTheme.colorScheme.surfaceBright
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
}

@Composable
private fun prismCardBorder(highlighted: Boolean = false): BorderStroke? {
    val recipe = LocalPrismRecipe.current
    val colors = MaterialTheme.colorScheme
    return when {
        highlighted -> BorderStroke(1.5.dp, colors.primary.copy(alpha = 0.7f))
        recipe.controls == ControlStyle.AngularFlat -> BorderStroke(1.dp, colors.outlineVariant)
        else -> null
    }
}

private fun cardCornerDp(appearance: PrismAppearance, boost: Float = 0f): Float {
    if (appearance.corner <= 0f) return 0f
    return (appearance.corner + boost).coerceIn(0f, 36f)
}

private fun pillCornerDp(appearance: PrismAppearance): Float =
    if (appearance.corner <= 0f) 0f else 999f

/**
 * Prism-native Hero Carousel block rendered as a [org.prismengine.core.PrismNode.Custom] node
 * inside the Home section of [org.prismengine.core.PrismHost].
 */
@Composable
internal fun PrismHeroCarouselBlock(
    telemetry: DeviceTelemetry,
    onAuroraClick: () -> Unit,
    onDeviceClick: () -> Unit,
    onStorageClick: () -> Unit,
) {
    val context = LocalContext.current
    val appearance = LocalPrismAppearance.current
    val freeText = remember(telemetry.freeBytes) {
        Formatter.formatShortFileSize(context, telemetry.freeBytes)
    }
    val usedText = remember(telemetry.usedBytes) {
        Formatter.formatShortFileSize(context, telemetry.usedBytes)
    }
    val totalText = remember(telemetry.totalBytes) {
        Formatter.formatShortFileSize(context, telemetry.totalBytes)
    }

    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(appearance.gap.coerceAtLeast(10f).dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        item(key = "hero-aurora") {
            PrismHeroCard(
                badge = appearance.text.apply(
                    stringResource(R.string.aurora_ff_hero_aurora_badge),
                    TextScope.Value,
                ),
                title = appearance.text.apply(
                    stringResource(R.string.aurora_ff_hero_aurora_title),
                    TextScope.Title,
                ),
                subtitle = appearance.text.apply(
                    stringResource(R.string.aurora_ff_hero_aurora_subtitle),
                    TextScope.Subtitle,
                ),
                icon = Icons.Outlined.AutoAwesome,
                brush = Brush.linearGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.primaryContainer,
                        MaterialTheme.colorScheme.tertiaryContainer,
                    ),
                ),
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                onClick = onAuroraClick,
            )
        }
        item(key = "hero-device") {
            PrismHeroCard(
                badge = appearance.text.apply(
                    stringResource(R.string.aurora_ff_hero_device_badge),
                    TextScope.Value,
                ),
                title = appearance.text.apply(telemetry.model, TextScope.Title),
                subtitle = appearance.text.apply(
                    stringResource(
                        R.string.aurora_ff_hero_device_subtitle,
                        telemetry.androidVersion,
                        telemetry.batteryLevel,
                        freeText,
                    ),
                    TextScope.Subtitle,
                ),
                icon = Icons.Outlined.PhoneAndroid,
                brush = Brush.linearGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.secondaryContainer,
                        MaterialTheme.colorScheme.surfaceContainerHighest,
                    ),
                ),
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                onClick = onDeviceClick,
            )
        }
        item(key = "hero-storage") {
            PrismHeroCard(
                badge = appearance.text.apply(
                    stringResource(R.string.aurora_ff_hero_storage_badge),
                    TextScope.Value,
                ),
                title = appearance.text.apply(
                    stringResource(R.string.aurora_ff_hero_storage_title),
                    TextScope.Title,
                ),
                subtitle = appearance.text.apply(
                    stringResource(
                        R.string.aurora_ff_hero_storage_subtitle,
                        usedText,
                        totalText,
                        telemetry.batteryLevel,
                    ),
                    TextScope.Subtitle,
                ),
                icon = Icons.Outlined.Storage,
                brush = Brush.linearGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.tertiaryContainer,
                        MaterialTheme.colorScheme.secondaryContainer,
                    ),
                ),
                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                onClick = onStorageClick,
            )
        }
    }
}

@Composable
private fun PrismHeroCard(
    badge: String,
    title: String,
    subtitle: String,
    icon: ImageVector,
    brush: Brush,
    contentColor: Color,
    onClick: () -> Unit,
) {
    val appearance = LocalPrismAppearance.current
    val shape = RoundedCornerShape(cardCornerDp(appearance, boost = 4f).dp)
    val badgeShape = RoundedCornerShape(pillCornerDp(appearance).dp)
    Surface(
        onClick = onClick,
        shape = shape,
        color = Color.Transparent,
        border = prismCardBorder(),
        modifier = Modifier
            .width(288.dp)
            .height(144.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(brush)
                .padding(18.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = badgeShape,
                        color = contentColor.copy(alpha = 0.14f),
                    ) {
                        Text(
                            text = badge,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = contentColor,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight(appearance.headingWeight.coerceIn(500, 800)),
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = contentColor.copy(alpha = 0.85f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Prism-native customizable quick-access card grid rendered inside the Home section of
 * [org.prismengine.core.PrismHost]. Inherits live [PrismAppearance] tokens (corner, spacing,
 * heading weight, text transforms) and full-size 40dp Expressive icons.
 */
@Composable
internal fun PrismQuickGridBlock(
    itemsByKey: Map<String, CapturedPreferenceItem>,
    gridSpecs: List<FreeFlowCardSpec>,
    isEditMode: Boolean,
    onToggleEditMode: () -> Unit,
    onResetGrid: () -> Unit,
    onOpenAddDialog: () -> Unit,
    onResizeCard: (String) -> Unit,
    onMoveCard: (Int, Int) -> Unit,
    onRemoveCard: (String) -> Unit,
    onTriggerItem: (CapturedPreferenceItem, ActivityAnchorPayload?) -> Unit,
) {
    val appearance = LocalPrismAppearance.current
    val gridGap = appearance.gap.coerceAtLeast(10f).dp
    val cardShape = RoundedCornerShape(cardCornerDp(appearance).dp)
    val pillShape = RoundedCornerShape(pillCornerDp(appearance).dp)
    val resolvedCards = remember(gridSpecs, itemsByKey) {
        gridSpecs.mapNotNull { spec ->
            itemsByKey[spec.key]?.let { item -> spec to item }
        }
    }
    val packedRows = remember(resolvedCards) { packCardsIntoRows(resolvedCards) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(gridGap),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = appearance.text.apply(
                    stringResource(R.string.aurora_ff_quick_grid_title),
                    TextScope.Heading,
                ),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight(appearance.headingWeight.coerceIn(500, 700)),
                color = MaterialTheme.colorScheme.primary,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (isEditMode) {
                    TextButton(onClick = onOpenAddDialog) {
                        Icon(
                            imageVector = Icons.Outlined.Add,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            appearance.text.apply(
                                stringResource(R.string.aurora_ff_add_card),
                                TextScope.Button,
                            ),
                        )
                    }
                    TextButton(onClick = onResetGrid) {
                        Icon(
                            imageVector = Icons.Outlined.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            appearance.text.apply(
                                stringResource(R.string.aurora_ff_reset_grid),
                                TextScope.Button,
                            ),
                        )
                    }
                }
                Surface(
                    onClick = onToggleEditMode,
                    shape = if (appearance.corner <= 0f) RoundedCornerShape(0.dp) else CircleShape,
                    color = if (isEditMode) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        prismCardContainerColor()
                    },
                    border = prismCardBorder(highlighted = isEditMode),
                    modifier = Modifier.size(36.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isEditMode) Icons.Outlined.Check else Icons.Outlined.Edit,
                            contentDescription = stringResource(
                                if (isEditMode) R.string.aurora_ff_edit_done else R.string.aurora_ff_edit_grid,
                            ),
                            tint = if (isEditMode) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }

        AnimatedVisibility(visible = isEditMode) {
            Surface(
                shape = RoundedCornerShape(cardCornerDp(appearance, boost = -4f).coerceAtLeast(0f).dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = appearance.text.apply(
                        stringResource(R.string.aurora_ff_edit_banner),
                        TextScope.Subtitle,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                )
            }
        }

        if (packedRows.isEmpty()) {
            Surface(
                shape = cardShape,
                color = prismCardContainerColor(),
                border = prismCardBorder(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = appearance.text.apply(
                            stringResource(R.string.aurora_ff_empty_grid_title),
                            TextScope.Title,
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = appearance.text.apply(
                            stringResource(R.string.aurora_ff_empty_grid_subtitle),
                            TextScope.Subtitle,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Surface(
                            onClick = onOpenAddDialog,
                            shape = pillShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Add,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = appearance.text.apply(
                                        stringResource(R.string.aurora_ff_add_card),
                                        TextScope.Button,
                                    ),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                        }
                        TextButton(onClick = onResetGrid) {
                            Text(
                                appearance.text.apply(
                                    stringResource(R.string.aurora_ff_reset_grid),
                                    TextScope.Button,
                                ),
                            )
                        }
                    }
                }
            }
        } else {
            packedRows.forEach { row ->
                if (row.size == 1 && row[0].first.size == FreeFlowCardSize.WIDE) {
                    val (spec, item) = row[0]
                    val flatIndex = gridSpecs.indexOfFirst { it.key == spec.key }
                    PrismFreeFlowGridCard(
                        spec = spec,
                        item = item,
                        isEditMode = isEditMode,
                        canMoveUp = flatIndex > 0,
                        canMoveDown = flatIndex in 0 until gridSpecs.lastIndex,
                        onClick = { anchor -> onTriggerItem(item, anchor) },
                        onResize = { onResizeCard(spec.key) },
                        onMoveUp = { if (flatIndex > 0) onMoveCard(flatIndex, -1) },
                        onMoveDown = { if (flatIndex >= 0) onMoveCard(flatIndex, 1) },
                        onRemove = { onRemoveCard(spec.key) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(gridGap),
                    ) {
                        row.forEach { (spec, item) ->
                            val flatIndex = gridSpecs.indexOfFirst { it.key == spec.key }
                            PrismFreeFlowGridCard(
                                spec = spec,
                                item = item,
                                isEditMode = isEditMode,
                                canMoveUp = flatIndex > 0,
                                canMoveDown = flatIndex in 0 until gridSpecs.lastIndex,
                                onClick = { anchor -> onTriggerItem(item, anchor) },
                                onResize = { onResizeCard(spec.key) },
                                onMoveUp = { if (flatIndex > 0) onMoveCard(flatIndex, -1) },
                                onMoveDown = { if (flatIndex >= 0) onMoveCard(flatIndex, 1) },
                                onRemove = { onRemoveCard(spec.key) },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (row.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

private fun packCardsIntoRows(
    cards: List<Pair<FreeFlowCardSpec, CapturedPreferenceItem>>,
): List<List<Pair<FreeFlowCardSpec, CapturedPreferenceItem>>> {
    val rows = mutableListOf<List<Pair<FreeFlowCardSpec, CapturedPreferenceItem>>>()
    val pendingHalf = mutableListOf<Pair<FreeFlowCardSpec, CapturedPreferenceItem>>()
    for (entry in cards) {
        if (entry.first.size == FreeFlowCardSize.WIDE) {
            if (pendingHalf.isNotEmpty()) {
                rows += pendingHalf.toList()
                pendingHalf.clear()
            }
            rows += listOf(entry)
        } else {
            pendingHalf += entry
            if (pendingHalf.size == 2) {
                rows += pendingHalf.toList()
                pendingHalf.clear()
            }
        }
    }
    if (pendingHalf.isNotEmpty()) {
        rows += pendingHalf.toList()
    }
    return rows
}

@Composable
private fun PrismFreeFlowGridCard(
    spec: FreeFlowCardSpec,
    item: CapturedPreferenceItem,
    isEditMode: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onClick: (ActivityAnchorPayload?) -> Unit,
    onResize: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val appearance = LocalPrismAppearance.current
    val cardHeight = when (spec.size) {
        FreeFlowCardSize.SMALL -> 118.dp
        FreeFlowCardSize.WIDE -> 88.dp
        FreeFlowCardSize.TALL -> 160.dp
    }
    val sizeLabel = appearance.text.apply(
        stringResource(
            when (spec.size) {
                FreeFlowCardSize.SMALL -> R.string.aurora_ff_size_small
                FreeFlowCardSize.WIDE -> R.string.aurora_ff_size_wide
                FreeFlowCardSize.TALL -> R.string.aurora_ff_size_tall
            },
        ),
        TextScope.Button,
    )
    val iconDrawable = remember(item.preference) {
        PrismPreferenceScreenBridge.clonePreferenceDrawable(item.preference)
    }
    val hostView = LocalView.current
    val density = LocalDensity.current
    var cardBounds by remember { mutableStateOf<Rect?>(null) }
    val cornerDpVal = cardCornerDp(appearance)
    val cornerPx = with(density) { cornerDpVal.dp.toPx() }
    val cardColor = prismCardContainerColor()
    val contentColor = MaterialTheme.colorScheme.onSurface
    val shape = RoundedCornerShape(cornerDpVal.dp)
    val pillShape = RoundedCornerShape(pillCornerDp(appearance).dp)

    Card(
        onClick = {
            if (!isEditMode && item.enabled) {
                val anchor = cardBounds?.let { rect ->
                    PrismActivityTransitionBridge.captureComposeAnchor(
                        boundsInRoot = rect,
                        rootView = hostView,
                        sharedKey = "quick-${item.key}",
                        cornerRadiusPx = cornerPx,
                        surfaceColor = cardColor,
                        contentColor = contentColor,
                        title = item.title,
                        subtitle = item.summary,
                        role = ChoreographyRole.Card,
                        sourcePageId = "settings_home_grid",
                    )
                }
                onClick(anchor)
            }
        },
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = cardColor),
        border = prismCardBorder(highlighted = isEditMode),
        modifier = modifier
            .height(if (isEditMode) cardHeight + 38.dp else cardHeight)
            .onGloballyPositioned { coords -> cardBounds = coords.boundsInRoot() },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            if (spec.size == FreeFlowCardSize.WIDE) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    PrismPreferenceScreenBridge.PreferenceBadgeIcon(
                        drawable = iconDrawable,
                        sizeDp = 42,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = appearance.text.apply(item.title, TextScope.Title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        item.summary?.let { summary ->
                            Text(
                                text = appearance.text.apply(summary, TextScope.Subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (!isEditMode) {
                        Icon(
                            imageVector = Icons.Outlined.ChevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            } else {
                PrismPreferenceScreenBridge.PreferenceBadgeIcon(
                    drawable = iconDrawable,
                    sizeDp = 40,
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = appearance.text.apply(item.title, TextScope.Title),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    item.summary?.let { summary ->
                        Text(
                            text = appearance.text.apply(summary, TextScope.Subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = if (spec.size == FreeFlowCardSize.TALL) 3 else 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (isEditMode) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        onClick = onResize,
                        shape = pillShape,
                        color = MaterialTheme.colorScheme.primaryContainer,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.AspectRatio,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = sizeLabel,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(
                            onClick = onMoveUp,
                            enabled = canMoveUp,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ArrowUpward,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        IconButton(
                            onClick = onMoveDown,
                            enabled = canMoveDown,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ArrowDownward,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        IconButton(
                            onClick = onRemove,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Close,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Prism-native header banner for the Aurora Suite section.
 */
@Composable
internal fun PrismAuroraHubBanner() {
    val appearance = LocalPrismAppearance.current
    val shape = RoundedCornerShape(cardCornerDp(appearance, boost = 4f).dp)
    Surface(
        shape = shape,
        color = Color.Transparent,
        border = prismCardBorder(),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.primaryContainer,
                            MaterialTheme.colorScheme.tertiaryContainer,
                        ),
                    ),
                )
                .padding(20.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    imageVector = Icons.Outlined.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(26.dp),
                )
                Text(
                    text = appearance.text.apply(
                        stringResource(R.string.aurora_ff_hub_header_title),
                        TextScope.Title,
                    ),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight(appearance.headingWeight.coerceIn(500, 800)),
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Text(
                    text = appearance.text.apply(
                        stringResource(R.string.aurora_ff_hub_header_subtitle),
                        TextScope.Subtitle,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                )
            }
        }
    }
}

/**
 * Prism-native live Device overview cards rendered inside the Device section of [org.prismengine.core.PrismHost].
 */
@Composable
internal fun PrismDeviceOverviewBlock(
    telemetry: DeviceTelemetry,
    onBatteryClick: () -> Unit,
    onSystemClick: () -> Unit,
    onStorageClick: () -> Unit,
) {
    val context = LocalContext.current
    val appearance = LocalPrismAppearance.current
    val cardGap = appearance.gap.coerceAtLeast(10f).dp
    val heroShape = RoundedCornerShape(cardCornerDp(appearance, boost = 4f).dp)
    val cardShape = RoundedCornerShape(cardCornerDp(appearance).dp)
    val usedText = remember(telemetry.usedBytes) {
        Formatter.formatShortFileSize(context, telemetry.usedBytes)
    }
    val totalText = remember(telemetry.totalBytes) {
        Formatter.formatShortFileSize(context, telemetry.totalBytes)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(cardGap),
    ) {
        Surface(
            shape = heroShape,
            color = MaterialTheme.colorScheme.primaryContainer,
            border = prismCardBorder(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PhoneAndroid,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(26.dp),
                    )
                    Text(
                        text = appearance.text.apply(telemetry.model, TextScope.Title),
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight(appearance.headingWeight.coerceIn(500, 800)),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = appearance.text.apply(
                        stringResource(
                            R.string.aurora_ff_device_android_version,
                            telemetry.androidVersion,
                            telemetry.apiLevel,
                        ),
                        TextScope.Subtitle,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.88f),
                )
                if (telemetry.buildDisplay.isNotBlank()) {
                    Text(
                        text = appearance.text.apply(
                            "${stringResource(R.string.aurora_ff_device_build_label)}: ${telemetry.buildDisplay}",
                            TextScope.Value,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.72f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(cardGap),
        ) {
            Card(
                onClick = onBatteryClick,
                shape = cardShape,
                colors = CardDefaults.cardColors(containerColor = prismCardContainerColor()),
                border = prismCardBorder(),
                modifier = Modifier.weight(1f),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.BatteryChargingFull,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = appearance.text.apply(
                            stringResource(R.string.aurora_ff_device_battery_label),
                            TextScope.Subtitle,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = appearance.text.apply(
                            if (telemetry.isCharging) {
                                stringResource(
                                    R.string.aurora_ff_device_battery_charging,
                                    telemetry.batteryLevel,
                                )
                            } else {
                                stringResource(
                                    R.string.aurora_ff_device_battery_discharging,
                                    telemetry.batteryLevel,
                                    telemetry.batteryTempC,
                                )
                            },
                            TextScope.Value,
                        ),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Card(
                onClick = onSystemClick,
                shape = cardShape,
                colors = CardDefaults.cardColors(containerColor = prismCardContainerColor()),
                border = prismCardBorder(),
                modifier = Modifier.weight(1f),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Memory,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.tertiary,
                    )
                    Text(
                        text = appearance.text.apply(
                            stringResource(R.string.aurora_ff_device_os_label),
                            TextScope.Subtitle,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = appearance.text.apply(telemetry.osName, TextScope.Value),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        Card(
            onClick = onStorageClick,
            shape = cardShape,
            colors = CardDefaults.cardColors(containerColor = prismCardContainerColor()),
            border = prismCardBorder(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Storage,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = appearance.text.apply(
                                stringResource(R.string.aurora_ff_device_storage_label),
                                TextScope.Title,
                            ),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = "${telemetry.usedPercent}%",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                    )
                }
                LinearProgressIndicator(
                    progress = { telemetry.usedRatio },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(pillCornerDp(appearance).dp)),
                )
                Text(
                    text = appearance.text.apply(
                        stringResource(
                            R.string.aurora_ff_device_storage_summary,
                            usedText,
                            totalText,
                            telemetry.usedPercent,
                        ),
                        TextScope.Value,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
