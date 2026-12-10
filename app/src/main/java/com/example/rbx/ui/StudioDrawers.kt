package com.example.rbx.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.rbx.engine.ConsoleEntry
import com.example.rbx.engine.EngineController
import com.example.rbx.engine.EngineHudState
import com.example.rbx.model.BrickColors
import com.example.rbx.model.Color3
import com.example.rbx.model.RbxInstance
import com.example.rbx.model.RbxMaterial
import com.example.rbx.model.Vec3
import com.example.ui.theme.AmberWarn
import com.example.ui.theme.CoralDanger
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.ElectricCobalt
import com.example.ui.theme.EmeraldPlay
import com.example.ui.theme.StudioBorder
import com.example.ui.theme.StudioSurface
import com.example.ui.theme.StudioSurfaceElevated

@Composable
fun ExplorerPropertiesDrawer(
    controller: EngineController,
    hudState: EngineHudState,
    onClose: () -> Unit
) {
    val expanded = remember {
        mutableStateMapOf(
            controller.place.workspace.id to true,
            controller.place.lightingInstance.id to false
        )
    }

    val flatTree = remember(hudState.inspectorVersion, expanded.toMap()) {
        val list = mutableListOf<Pair<RbxInstance, Int>>()
        fun walk(inst: RbxInstance, depth: Int) {
            list.add(inst to depth)
            if (expanded[inst.id] == true) {
                for (c in inst.children) walk(c, depth + 1)
            }
        }
        walk(controller.place.workspace, 0)
        walk(controller.place.lightingInstance, 0)
        list
    }

    Surface(
        color = StudioSurface.copy(alpha = 0.96f),
        shape = RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, StudioBorder),
        modifier = Modifier
            .width(340.dp)
            .fillMaxHeight()
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxHeight()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                Text("Explorer & Properties", style = MaterialTheme.typography.titleLarge)
                IconButton(
                    onClick = onClose,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("close_explorer_button")
                ) {
                    Icon(Icons.Default.Close, contentDescription = "Close Explorer")
                }
            }
            HorizontalDivider(color = StudioBorder)

            // Upper half: Hierarchy Explorer
            LazyColumn(
                modifier = Modifier
                    .weight(0.48f)
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
            ) {
                items(flatTree, key = { it.first.id }) { (inst, depth) ->
                    val isSelected = hudState.selectedInstance?.id == inst.id
                    val hasChildren = inst.children.isNotEmpty()
                    val isExp = expanded[inst.id] == true
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(if (isSelected) ElectricCobalt.copy(alpha = 0.24f) else Color.Transparent)
                            .clickable { controller.selectInstance(inst) }
                            .padding(start = (10 + depth * 14).dp, end = 10.dp, top = 6.dp, bottom = 6.dp)
                    ) {
                        if (hasChildren) {
                            Icon(
                                imageVector = if (isExp) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                                contentDescription = "Toggle expand",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .size(22.dp)
                                    .clickable { expanded[inst.id] = !isExp }
                            )
                        } else {
                            Spacer(Modifier.width(22.dp))
                        }
                        Spacer(Modifier.width(4.dp))
                        Icon(
                            imageVector = when {
                                inst.className == "Workspace" -> Icons.Default.Public
                                inst.className == "Lighting" -> Icons.Default.Lightbulb
                                inst.className in setOf("Script", "LocalScript", "ModuleScript") -> Icons.Default.Code
                                inst.isBasePart -> Icons.Default.ViewInAr
                                else -> Icons.Default.Folder
                            },
                            contentDescription = null,
                            tint = when {
                                inst.isBasePart -> Color(inst.color.toIntArgb())
                                inst.className in setOf("Script", "LocalScript") -> EmeraldPlay
                                else -> CyanAccent
                            },
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = inst.name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = inst.className,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            HorizontalDivider(color = StudioBorder)

            // Lower half: Live Property Inspector
            val sel = hudState.selectedInstance
            Column(
                modifier = Modifier
                    .weight(0.52f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (sel == null) {
                    Text(
                        text = "Tap any 3D part in the viewport or select an item above to inspect & edit its properties live.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(sel.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(sel.className, style = MaterialTheme.typography.labelSmall, color = CyanAccent)
                        }
                        if (sel.isBasePart) {
                            OutlinedButton(
                                onClick = { controller.focusFreeCamOn(sel) },
                                modifier = Modifier.height(38.dp)
                            ) {
                                Icon(Icons.Default.CenterFocusStrong, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Focus", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    if (sel.isBasePart) {
                        val pos = sel.cframe.position
                        Text(
                            text = "Position: (${String.format("%.1f", pos.x)}, ${String.format("%.1f", pos.y)}, ${String.format("%.1f", pos.z)})",
                            style = MaterialTheme.typography.labelMedium
                        )
                        Text(
                            text = "Size: (${String.format("%.1f", sel.size.x)}, ${String.format("%.1f", sel.size.y)}, ${String.format("%.1f", sel.size.z)}) • ${sel.shape.name}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        // Quick Nudge Y / X controls
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            NudgeButton("Y +1") { controller.updatePartProperty(sel, posDelta = Vec3(0f, 1f, 0f)) }
                            NudgeButton("Y -1") { controller.updatePartProperty(sel, posDelta = Vec3(0f, -1f, 0f)) }
                            NudgeButton("X +1") { controller.updatePartProperty(sel, posDelta = Vec3(1f, 0f, 0f)) }
                            NudgeButton("Z +1") { controller.updatePartProperty(sel, posDelta = Vec3(0f, 0f, 1f)) }
                        }

                        // Color swatches
                        Text("BrickColor Swatches", style = MaterialTheme.typography.labelMedium)
                        val swatches = listOf(21, 23, 24, 37, 106, 1004, 1013, 1020, 1, 26)
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            for (bcId in swatches) {
                                val c = BrickColors.colorFromId(bcId)
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(CircleShape)
                                        .background(Color(c.toIntArgb()))
                                        .border(1.dp, Color.White.copy(alpha = 0.45f), CircleShape)
                                        .clickable { controller.updatePartProperty(sel, color = c) }
                                )
                            }
                        }

                        // Material chips
                        Text("Material: ${sel.material.name}", style = MaterialTheme.typography.labelMedium)
                        val mats = listOf(
                            RbxMaterial.Plastic, RbxMaterial.SmoothPlastic, RbxMaterial.Neon,
                            RbxMaterial.Glass, RbxMaterial.ForceField, RbxMaterial.Metal,
                            RbxMaterial.WoodPlanks, RbxMaterial.Brick, RbxMaterial.Water
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.horizontalScroll(rememberScrollState())
                        ) {
                            for (m in mats) {
                                FilterChip(
                                    selected = sel.material == m,
                                    onClick = { controller.updatePartProperty(sel, material = m) },
                                    label = { Text(m.name, style = MaterialTheme.typography.labelSmall) }
                                )
                            }
                        }

                        // Transparency slider
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Transparency", style = MaterialTheme.typography.labelMedium)
                            Text(String.format("%.2f", sel.transparency), style = MaterialTheme.typography.labelSmall)
                        }
                        Slider(
                            value = sel.transparency,
                            onValueChange = { v -> controller.updatePartProperty(sel, transparency = v) },
                            valueRange = 0f..0.95f
                        )

                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Anchored", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = sel.anchored,
                                onCheckedChange = { v -> controller.updatePartProperty(sel, anchored = v) }
                            )
                        }
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("CanCollide", style = MaterialTheme.typography.bodyMedium)
                            Switch(
                                checked = sel.canCollide,
                                onCheckedChange = { v -> controller.updatePartProperty(sel, canCollide = v) }
                            )
                        }
                    } else if (sel.className in setOf("Script", "LocalScript", "ModuleScript")) {
                        Text("Luau Script Source", style = MaterialTheme.typography.labelMedium, color = EmeraldPlay)
                        Surface(
                            color = Color(0xFF0A0D13),
                            shape = MaterialTheme.shapes.small,
                            border = androidx.compose.foundation.BorderStroke(1.dp, StudioBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = sel.scriptSource.ifBlank { "-- Empty script" },
                                style = MaterialTheme.typography.labelSmall,
                                color = Color(0xFFD6E6FF),
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    } else {
                        Text(
                            text = "Children: ${sel.children.size} | Properties: ${sel.propertiesOrNull?.size ?: 0}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NudgeButton(label: String, onClick: () -> Unit) {
    Surface(
        color = StudioSurfaceElevated,
        shape = RoundedCornerShape(8.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, StudioBorder),
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
fun DeveloperConsoleDrawer(
    hudState: EngineHudState,
    onClear: () -> Unit,
    onClose: () -> Unit,
    onRetryAssets: (() -> Unit)? = null
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val t = hudState.telemetry
    val assets = hudState.assetMissSummary
    val missingApis = hudState.unimplementedApis

    Surface(
        color = StudioSurface.copy(alpha = 0.96f),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, StudioBorder),
        modifier = Modifier
            .fillMaxWidth()
            .height(310.dp)
            .navigationBarsPadding()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp)
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Developer Console", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "${t.fps} FPS • ${t.drawCalls} Draws • ${t.visibleParts}/${t.partCount} Parts",
                        style = MaterialTheme.typography.labelSmall,
                        color = CyanAccent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row {
                    IconButton(onClick = onClear, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = "Clear console")
                    }
                    IconButton(onClick = onClose, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Close console")
                    }
                }
            }

            // Phase timing + Hitch strip (Phase 0.4)
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 2.dp)
            ) {
                val frameColor = if (t.frameMs > 33.3f) CoralDanger else Color(0xFF94A3B8)
                Text(
                    text = String.format(
                        "Frame %.1fms (Phys %.1f • Luau %.1f • Audio %.1f • Snap %.1f • GL %.1f)",
                        t.frameMs, t.physicsMs, t.luauMs, t.audioMs, t.snapshotMs, t.glMs
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = frameColor
                )
                val hitchText = if (t.hitchCount > 0) {
                    String.format("Hitches: %d (last %.1fms)", t.hitchCount, t.lastHitchMs)
                } else {
                    "Hitches: 0"
                }
                Text(
                    text = hitchText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (t.hitchCount > 0) AmberWarn else EmeraldPlay
                )
                if (hudState.simExceptionCount > 0) {
                    Text(
                        text = "• ${hudState.simExceptionCount} sim err",
                        style = MaterialTheme.typography.labelSmall,
                        color = CoralDanger
                    )
                }
            }

            // Diagnostic view selector tabs
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp, vertical = 4.dp)
            ) {
                FilterChip(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    label = { Text("Logs (${hudState.consoleLogs.size})", style = MaterialTheme.typography.labelSmall) }
                )
                FilterChip(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    label = { Text("Missing APIs (${missingApis.size})", style = MaterialTheme.typography.labelSmall) }
                )
                val assetLabel = if (assets.requested > 0) {
                    "Assets (${assets.succeeded}/${assets.requested})"
                } else {
                    "Assets"
                }
                FilterChip(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    label = { Text(assetLabel, style = MaterialTheme.typography.labelSmall) }
                )
            }

            HorizontalDivider(color = StudioBorder)

            when (selectedTab) {
                0 -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        items(hudState.consoleLogs, key = { it.id }) { entry ->
                            val col = when (entry.level) {
                                ConsoleEntry.Level.INFO -> Color(0xFFE2E8F0)
                                ConsoleEntry.Level.WARN -> AmberWarn
                                ConsoleEntry.Level.ERROR -> CoralDanger
                            }
                            Text(
                                text = "[${entry.source}] ${entry.message}",
                                style = MaterialTheme.typography.labelSmall,
                                color = col
                            )
                        }
                    }
                }
                1 -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (missingApis.isEmpty()) {
                            item {
                                Text(
                                    text = "No unimplemented Luau API calls recorded yet.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = EmeraldPlay
                                )
                            }
                        } else {
                            items(missingApis, key = { it.apiKey }) { stat ->
                                val site = if (stat.sampleLine > 0) {
                                    "${stat.sampleScript}:${stat.sampleLine}"
                                } else {
                                    stat.sampleScript
                                }
                                Text(
                                    text = "${stat.count}x  ${stat.apiKey}" + if (site.isNotBlank()) "  ($site)" else "",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AmberWarn
                                )
                            }
                        }
                    }
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        item {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = assets.formatSummaryLine(),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (assets.failed > 0) AmberWarn else EmeraldPlay,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                if (assets.failed > 0 && onRetryAssets != null) {
                                    OutlinedButton(
                                        onClick = onRetryAssets,
                                        modifier = Modifier
                                            .height(32.dp)
                                            .testTag("retry_assets_button")
                                    ) {
                                        Text("Retry", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                        items(assets.byReason.entries.sortedByDescending { it.value }.toList(), key = { it.key }) { (reason, count) ->
                            Text(
                                text = "  $count  $reason",
                                style = MaterialTheme.typography.labelSmall,
                                color = CoralDanger
                            )
                        }
                        if (assets.sampleFailures.isNotEmpty()) {
                            item {
                                Text(
                                    text = "Sample misses: ${assets.sampleFailures.joinToString(", ")}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFCBD5E1)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun EnvironmentSettingsPopover(
    controller: EngineController,
    hudState: EngineHudState,
    onClose: () -> Unit
) {
    Surface(
        color = StudioSurface.copy(alpha = 0.96f),
        shape = MaterialTheme.shapes.large,
        border = androidx.compose.foundation.BorderStroke(1.dp, StudioBorder),
        modifier = Modifier
            .width(310.dp)
            .padding(top = 60.dp, end = 14.dp)
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Lighting & Engine", style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = onClose, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.Default.Close, contentDescription = "Close")
                }
            }

            Column {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("ClockTime", style = MaterialTheme.typography.bodyMedium)
                    val hr = hudState.clockTime.toInt()
                    val min = ((hudState.clockTime - hr) * 60f).toInt()
                    Text(String.format("%02d:%02d", hr, min), style = MaterialTheme.typography.labelMedium, color = CyanAccent)
                }
                Slider(
                    value = hudState.clockTime,
                    onValueChange = { controller.setClockTime(it) },
                    valueRange = 0f..24f
                )
            }

            Column {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("FOV", style = MaterialTheme.typography.bodyMedium)
                    Text("${hudState.fovDeg.toInt()}°", style = MaterialTheme.typography.labelMedium, color = CyanAccent)
                }
                Slider(
                    value = hudState.fovDeg,
                    onValueChange = { controller.setFov(it) },
                    valueRange = 50f..100f
                )
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Sun Shadows", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = hudState.shadowsEnabled, onCheckedChange = { controller.setShadowsEnabled(it) })
            }

            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Surface Studs", style = MaterialTheme.typography.bodyMedium)
                Switch(checked = hudState.studsEnabled, onCheckedChange = { controller.setStudsEnabled(it) })
            }

            Button(
                onClick = { controller.toggleScriptsPaused() },
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (hudState.scriptsPaused) EmeraldPlay else ElectricCobalt
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
            ) {
                Text(
                    text = if (hudState.scriptsPaused) "Resume Luau Scripts" else "Pause Luau Scripts",
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}
