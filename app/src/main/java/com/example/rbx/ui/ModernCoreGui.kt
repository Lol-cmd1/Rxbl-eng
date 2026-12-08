package com.example.rbx.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.rbx.engine.EngineController
import com.example.rbx.engine.EngineHudState
import com.example.rbx.engine.GraphicsQuality
import com.example.rbx.engine.ToolSlotUi
import com.example.rbx.model.AvatarRigType
import com.example.ui.theme.CoralDanger
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.ElectricCobalt
import com.example.ui.theme.EmeraldPlay
import com.example.ui.theme.StudioBorder
import com.example.ui.theme.StudioSurface

@Composable
fun RobloxTiltMenuIcon(tint: Color = Color.White) {
    // Iconic tilted hollow square Roblox-style menu badge
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(22.dp)
    ) {
        Box(
            modifier = Modifier
                .size(16.dp)
                .rotate(-14f)
                .border(2.5.dp, tint, RoundedCornerShape(3.dp))
        ) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .align(Alignment.Center)
                    .background(tint, RoundedCornerShape(1.dp))
            )
        }
    }
}

@Composable
fun ModernChatWindow(
    hudState: EngineHudState,
    onSendMessage: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    var draft by remember { mutableStateOf("") }

    Surface(
        color = Color(0xCC111622),
        shape = RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, StudioBorder),
        modifier = modifier
            .widthIn(max = 310.dp)
            .fillMaxWidth(0.76f)
            .height(220.dp)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.ChatBubbleOutline, contentDescription = null, tint = CyanAccent, modifier = Modifier.size(15.dp))
                    Text("Experience Chat", style = MaterialTheme.typography.labelLarge, color = Color.White)
                }
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close chat",
                    tint = Color(0xFF94A3B8),
                    modifier = Modifier
                        .size(20.dp)
                        .clickable { onClose() }
                )
            }
            HorizontalDivider(color = StudioBorder.copy(alpha = 0.6f))

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                items(hudState.chatMessages, key = { it.id }) { msg ->
                    Row {
                        if (msg.isSystem) {
                            Text(
                                text = "[System] ${msg.text}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = CyanAccent
                            )
                        } else {
                            Text(
                                text = "${msg.sender}: ",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold,
                                color = EmeraldPlay
                            )
                            Text(
                                text = msg.text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color.White
                            )
                        }
                    }
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xAA0A0E17))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    placeholder = { Text("Chat or /respawn...", style = MaterialTheme.typography.labelMedium) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color.Transparent,
                        unfocusedBorderColor = Color.Transparent
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_input")
                )
                IconButton(
                    onClick = {
                        if (draft.isNotBlank()) {
                            onSendMessage(draft)
                            draft = ""
                        }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("chat_send_button")
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send chat", tint = ElectricCobalt)
                }
            }
        }
    }
}

@Composable
fun ModernLeaderboardPanel(
    hudState: EngineHudState,
    modifier: Modifier = Modifier
) {
    Surface(
        color = Color(0xCC111622),
        shape = RoundedCornerShape(16.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, StudioBorder),
        modifier = modifier.widthIn(min = 190.dp, max = 270.dp)
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(Icons.Default.Group, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                Text("Leaderboard", style = MaterialTheme.typography.labelLarge, color = Color.White)
            }
            HorizontalDivider(color = StudioBorder.copy(alpha = 0.6f))
            for (player in hudState.leaderboardPlayers) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(ElectricCobalt.copy(alpha = 0.3f))
                        ) {
                            Icon(Icons.Default.Person, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                        }
                        Text(
                            text = player.displayName,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (player.stats.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            player.stats.entries.take(3).forEach { (k, v) ->
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(k, style = MaterialTheme.typography.labelSmall, color = Color(0xFF94A3B8))
                                    Text(v, style = MaterialTheme.typography.labelMedium, color = EmeraldPlay)
                                }
                            }
                        }
                    } else {
                        Text("Online", style = MaterialTheme.typography.labelSmall, color = EmeraldPlay)
                    }
                }
            }
        }
    }
}

@Composable
fun ModernEscapeMenuOverlay(
    controller: EngineController,
    hudState: EngineHudState,
    onResume: () -> Unit,
    onLeave: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Settings, 1 = People, 2 = Controls

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xD9070A11))
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(16.dp)
            .testTag("escape_menu_overlay")
    ) {
        Surface(
            color = StudioSurface,
            shape = RoundedCornerShape(24.dp),
            border = androidx.compose.foundation.BorderStroke(1.dp, StudioBorder),
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.padding(20.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        RobloxTiltMenuIcon(tint = ElectricCobalt)
                        Column {
                            Text(hudState.placeTitle, style = MaterialTheme.typography.titleLarge, color = Color.White)
                            Text(
                                "${hudState.placeFormat} • ${hudState.telemetry.partCount} parts • ${hudState.telemetry.fps} FPS",
                                style = MaterialTheme.typography.labelSmall,
                                color = CyanAccent
                            )
                        }
                    }
                    IconButton(onClick = onResume, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Resume", tint = Color.White)
                    }
                }

                // Tab Bar
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        leadingIcon = { Icon(Icons.Default.Settings, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text("Settings") }
                    )
                    FilterChip(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        leadingIcon = { Icon(Icons.Default.Group, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text("People") }
                    )
                    FilterChip(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        leadingIcon = { Icon(Icons.Default.Menu, contentDescription = null, modifier = Modifier.size(16.dp)) },
                        label = { Text("Help") }
                    )
                }

                HorizontalDivider(color = StudioBorder)

                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    when (selectedTab) {
                        0 -> {
                            Text("Graphics Quality", style = MaterialTheme.typography.titleMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GraphicsQuality.entries.forEach { q ->
                                    FilterChip(
                                        selected = hudState.graphicsQuality == q,
                                        onClick = { controller.setGraphicsQuality(q) },
                                        label = { Text(q.label) }
                                    )
                                }
                            }

                            Text("Avatar Rig Type", style = MaterialTheme.typography.titleMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                AvatarRigType.entries.forEach { rig ->
                                    FilterChip(
                                        selected = hudState.rigType == rig,
                                        onClick = { controller.setRigType(rig) },
                                        label = { Text(rig.label) },
                                        modifier = Modifier.testTag("rig_chip_${rig.label.lowercase()}")
                                    )
                                }
                            }

                            Column {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Master Volume", style = MaterialTheme.typography.bodyMedium)
                                    Text("${(hudState.masterVolume * 100).toInt()}%", style = MaterialTheme.typography.labelMedium, color = CyanAccent)
                                }
                                Slider(
                                    value = hudState.masterVolume,
                                    onValueChange = { controller.setMasterVolume(it) },
                                    valueRange = 0f..1f,
                                    modifier = Modifier.testTag("master_volume_slider")
                                )
                            }

                            Column {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Time of Day (ClockTime)", style = MaterialTheme.typography.bodyMedium)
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
                                    Text("Field of View", style = MaterialTheme.typography.bodyMedium)
                                    Text("${hudState.fovDeg.toInt()}°", style = MaterialTheme.typography.labelMedium, color = CyanAccent)
                                }
                                Slider(
                                    value = hudState.fovDeg,
                                    onValueChange = { controller.setFov(it) },
                                    valueRange = 50f..100f
                                )
                            }

                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("Shift-Lock Switch", style = MaterialTheme.typography.bodyMedium)
                                Switch(checked = hudState.shiftLock, onCheckedChange = { controller.toggleShiftLock() })
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("Real-Time Sun Shadows", style = MaterialTheme.typography.bodyMedium)
                                Switch(checked = hudState.shadowsEnabled, onCheckedChange = { controller.setShadowsEnabled(it) })
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("Classic Plastic Studs", style = MaterialTheme.typography.bodyMedium)
                                Switch(checked = hudState.studsEnabled, onCheckedChange = { controller.setStudsEnabled(it) })
                            }
                        }
                        1 -> {
                            hudState.leaderboardPlayers.forEach { player ->
                                Surface(
                                    color = Color(0xFF1A2232),
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.padding(12.dp)
                                    ) {
                                        Text("${player.displayName} (@${player.name})", style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            if (player.stats.isEmpty()) "Active" else player.stats.entries.joinToString(" • ") { "${it.key}: ${it.value}" },
                                            style = MaterialTheme.typography.labelMedium,
                                            color = EmeraldPlay
                                        )
                                    }
                                }
                            }
                        }
                        else -> {
                            Text("Controls & Commands", style = MaterialTheme.typography.titleMedium)
                            Text("• Left thumbstick: Move character (or fly in Studio Free-Cam)", style = MaterialTheme.typography.bodyMedium)
                            Text("• Right drag & pinch: Orbit camera and zoom into First-Person", style = MaterialTheme.typography.bodyMedium)
                            Text("• Tap 3D parts: Highlight and edit properties when Explorer is open", style = MaterialTheme.typography.bodyMedium)
                            Text("• Chat commands: /respawn, /freecam, /time 18, /clear", style = MaterialTheme.typography.bodyMedium, color = CyanAccent)
                        }
                    }
                }

                // Bottom Action Row (Leave / Reset Character / Resume)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        onClick = onLeave,
                        border = androidx.compose.foundation.BorderStroke(1.dp, CoralDanger.copy(alpha = 0.7f)),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("escape_leave_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ExitToApp, contentDescription = null, tint = CoralDanger, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Leave", color = CoralDanger)
                    }

                    OutlinedButton(
                        onClick = {
                            controller.respawnAvatar()
                            onResume()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("escape_reset_button")
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Reset")
                    }

                    Button(
                        onClick = onResume,
                        colors = ButtonDefaults.buttonColors(containerColor = EmeraldPlay, contentColor = Color(0xFF042216)),
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp)
                            .testTag("escape_resume_button")
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Resume")
                    }
                }
            }
        }
    }
}

@Composable
fun ModernBackpackHotbar(
    tools: List<ToolSlotUi>,
    onSlotClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (tools.isEmpty()) return
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
    ) {
        tools.take(9).forEachIndexed { index, tool ->
            Surface(
                color = if (tool.isEquipped) Color(0xE61E293B) else Color(0xCC111622),
                shape = RoundedCornerShape(12.dp),
                border = androidx.compose.foundation.BorderStroke(
                    width = if (tool.isEquipped) 2.dp else 1.dp,
                    color = if (tool.isEquipped) Color.White else StudioBorder
                ),
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { onSlotClick(tool.id) }
                    .testTag("backpack_slot_${index + 1}")
            ) {
                Box(modifier = Modifier.fillMaxSize().padding(4.dp)) {
                    Text(
                        text = "${index + 1}",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (tool.isEquipped) CyanAccent else Color(0xFF94A3B8),
                        modifier = Modifier.align(Alignment.TopStart)
                    )
                    Icon(
                        imageVector = Icons.Default.Build,
                        contentDescription = tool.name,
                        tint = if (tool.isEquipped) Color.White else Color(0xFFCBD5E1),
                        modifier = Modifier
                            .size(18.dp)
                            .align(Alignment.Center)
                            .padding(bottom = 2.dp)
                    )
                    Text(
                        text = tool.name,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.BottomCenter)
                    )
                }
            }
        }
    }
}
