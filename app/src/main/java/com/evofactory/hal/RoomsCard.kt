package com.evofactory.hal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.*

/** Explicit curation. Room membership never follows an HA area change behind the user's back. */
data class DashboardRoom(val name: String, val icon: String, val entities: List<String>, val header: RoomHeaderSettings = RoomHeaderSettings())
enum class RoomHeaderMode(val value: String) { Auto("auto"), None("none"), Selected("selected"), Composite("composite") }
internal val RoomHeaderFields = setOf("current", "target", "state", "humidity")
data class RoomHeaderSettings(val mode: RoomHeaderMode = RoomHeaderMode.Auto, val entities: List<String> = emptyList(), val fields: Set<String> = RoomHeaderFields)
internal fun isRoomHeaderEntity(id: String) = isRoomEntity(id) && !isHaAction(id)

internal val RoomIcons = setOf("sofa-outline", "bed-outline", "silverware-fork-knife", "desk",
    "shower", "door-open", "garage", "flower-outline", "home-outline")
private val RoomDomains = setOf("light", "lock", "sensor", "binary_sensor", "climate", "scene", "script", "button", "input_button")
private val RoomEntityPattern = Regex("[a-z_]+\\.[a-z0-9_]+")
internal fun isRoomEntity(id: String) = id.length in 3..255 && id.matches(RoomEntityPattern) && id.substringBefore('.') in RoomDomains

internal fun roomAccent(icon: String): Color = when (icon) {
    "sofa-outline", "door-open" -> Color(0xFFB4A17D)
    "bed-outline", "desk" -> Color(0xFF8F9EB9)
    "shower" -> Color(0xFF82AFB6)
    "flower-outline", "silverware-fork-knife" -> Color(0xFF8EA994)
    else -> Color(0xFF9CA6AC)
}

/** Same row-rule indices, subscription ownership and saved naming scope as an ordinary card. */
internal fun roomVisibleIds(item: DashboardCard, room: DashboardRoom, entities: Map<String, HaEntity>) =
    room.entities.filter { id -> item.itemVisibility[item.card.ids.indexOf(id).toString()]?.rule.isVisible(entities) }

internal fun roomClimateTarget(entity: HaEntity?, direction: Int): Double? {
    if (entity == null || entity.domain != "climate" || entity.state !in setOf("off", "heat", "cool", "auto", "dry", "fan_only") ||
        entity.attributes.optInt("supported_features") and 1 == 0 || direction !in listOf(-1, 1)) return null
    val attributes = entity.attributes
    val current = attributes.optDouble("temperature")
    val min = attributes.optDouble("min_temp")
    val max = attributes.optDouble("max_temp")
    val step = attributes.optDouble("target_temp_step", if (entity.temperatureUnit == "°F") 1.0 else 0.5)
    if (!current.isFinite() || !min.isFinite() || !max.isFinite() || max <= min || current !in min..max || !step.isFinite() || step <= 0) return null
    return (current + step * direction).coerceIn(min, max).takeIf { it != current }
}

@Composable
internal fun RoomsCard(
    item: DashboardCard, connection: HaConnection, names: Map<String, String>, target: FocusRequester,
    height: Dp, inPopup: Boolean, open: Boolean, onOpen: () -> Unit, onClose: (Boolean) -> Unit,
    onFocused: (Boolean) -> Unit, onPanelRemoteKey: (KeyEvent, () -> Unit) -> Boolean,
    up: FocusRequester?, left: FocusRequester?, right: FocusRequester?,
) {
    if (inPopup) {
        RoomsRail(item, connection, names, target, height, onFocused)
        return
    }
    val rooms = item.rooms.orEmpty()
    val compact = height < 64.dp
    val dormantTarget = remember { FocusRequester() }
    var restoreWhenClosed by remember { mutableStateOf(false) }
    LaunchedEffect(open) {
        if (!open && restoreWhenClosed) {
            restoreWhenClosed = false
            withFrameNanos { }
            runCatching { target.requestFocus() }
        }
    }
    fun close(restore: Boolean) { restoreWhenClosed = restore; onClose(restore) }
    Surface(onClick = onOpen, modifier = Modifier.fillMaxWidth().height(height).focusRequester(if (open) dormantTarget else target)
        .onFocusChanged { onFocused(it.hasFocus) }.focusProperties {
            up?.let { this.up = it }; left?.let { this.left = it }; right?.let { this.right = it }
        }, shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(14.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = LocalDashboardCardOpacity.current / 100f),
            focusedContainerColor = RaisedSurface.copy(alpha = LocalFocusedCardOpacity.current / 100f)),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(2.dp, cycleUiColor(DashboardFocusColor))))) {
        Row(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = if (compact) 2.dp else 16.dp).cycleUiColors(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            MdiIcon("floor-plan", size = if (compact) 18.dp else 38.dp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(item.card.title.ifBlank { "Rooms" }, fontSize = if (compact) 13.sp else 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!compact) Text("${rooms.size} rooms · Open room controls", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    if (open) {
        Dialog(onDismissRequest = { close(true) }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            BoxWithConstraints(Modifier.fillMaxSize().padding(24.dp).onPreviewKeyEvent { event ->
                if (event.key == Key.Back) {
                    if (event.type == KeyEventType.KeyUp) close(true)
                    true
                } else onPanelRemoteKey(event) { close(false) }
            }, contentAlignment = Alignment.Center) {
                CompositionLocalProvider(LocalDashboardCardOpacity provides LocalPopupCardOpacity.current,
                    LocalFocusedCardOpacity provides LocalPopupCardOpacity.current) {
                    RoomsRail(item, connection, names, target, maxHeight, onFocused)
                }
            }
        }
    }
}
