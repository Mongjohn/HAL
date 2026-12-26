package com.evofactory.hal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt

/** Absolute rail position: center the selected square, then clamp to the real content edges. */
internal fun roomCenteredScroll(index: Int, count: Int, itemSize: Int, spacing: Int, viewportSize: Int, beforePadding: Int, afterPadding: Int): Int {
    if (count <= 0 || itemSize <= 0 || viewportSize <= 0) return 0
    val contentSize = beforePadding + afterPadding + count * itemSize + (count - 1) * spacing
    val center = beforePadding + index.coerceIn(0, count - 1) * (itemSize + spacing) + itemSize / 2f
    return (center - viewportSize / 2f).roundToInt().coerceIn(0, (contentSize - viewportSize).coerceAtLeast(0))
}

/** A clipped neighbor may fade, but never let that band overlap the focused square. */
internal fun roomEdgeShouldFade(clipped: Boolean, start: Int, end: Int, focusedStart: Int?, focusedEnd: Int?): Boolean =
    clipped && (focusedStart == null || focusedEnd == null || focusedEnd <= start || focusedStart >= end)

/** During motion the departing square can fade immediately; protect the destination instead. */
internal fun roomFadeFocusIndex(target: Int, actual: Int, scrolling: Boolean) = if (scrolling && target >= 0) target else actual

/** Focus is observable before any animation suspension; unattached targets get one placement pass. */
internal suspend fun roomFocusThenScroll(focus: () -> Boolean, place: suspend () -> Unit, animate: suspend () -> Unit) {
    if (focus()) animate() else { place(); focus() }
}

/** One viewport layer includes descendant Surface layers, including during placement animations. */
private fun Modifier.roomRailEdgeFade(rail: LazyListState, focused: () -> Int) = graphicsLayer {
    compositingStrategy = CompositingStrategy.Offscreen
}.drawWithCache {
    val edge = minOf(24.dp.roundToPx(), (size.width / 4).toInt())
    val left = Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), endX = edge.toFloat())
    val right = Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - edge, endX = size.width)
    onDrawWithContent {
        val info = rail.layoutInfo
        val active = info.visibleItemsInfo.firstOrNull { it.index == focused() }
        val activeStart = active?.offset
        val activeEnd = active?.let { it.offset + it.size }
        val fadeLeft = edge > 0 && roomEdgeShouldFade(
            rail.canScrollBackward,
            info.viewportStartOffset, info.viewportStartOffset + edge, activeStart, activeEnd)
        val fadeRight = edge > 0 && roomEdgeShouldFade(
            rail.canScrollForward,
            info.viewportEndOffset - edge, info.viewportEndOffset, activeStart, activeEnd)
        drawContent()
        if (fadeLeft) drawRect(left, size = Size(edge.toFloat(), size.height), blendMode = BlendMode.DstIn)
        if (fadeRight) drawRect(right, Offset(size.width - edge, 0f), Size(edge.toFloat(), size.height), blendMode = BlendMode.DstIn)
    }
}

/** Fixed dashboard pages replace nested scrolling; saved curation is never truncated. */
internal data class RoomDashboardSlot(val id: String, val hidden: Boolean)
internal fun roomCompositeEntityIds(room: DashboardRoom): Set<String> =
    if (room.header.mode == RoomHeaderMode.Composite) room.header.entities.filter {
        !it.startsWith("climate.") || room.header.fields.isNotEmpty()
    }.toSet() else emptySet()

internal fun roomDashboardPages(item: DashboardCard, room: DashboardRoom, entities: Map<String, HaEntity>): List<List<RoomDashboardSlot>> {
    val visible = roomVisibleIds(item, room, entities).toSet()
    val headerOnly = roomCompositeEntityIds(room)
    return room.entities.mapNotNull { id ->
        if (id in headerOnly) return@mapNotNull null
        val hidden = id !in visible
        if (hidden && item.itemVisibility[item.card.ids.indexOf(id).toString()]?.keepSpace != true) null
        else RoomDashboardSlot(id, hidden)
    }.chunked(4).ifEmpty { listOf(emptyList()) }
}

internal data class RoomFocusNode(val key: String, val row: Int, val column: Int, val span: Int = 2)
internal enum class RoomDirection { Left, Right, Up, Down }
/** Directions use fixed tile positions. Action activation/state changes never request scrolling. */
internal fun roomFocusNeighbor(nodes: List<RoomFocusNode>, from: String, direction: RoomDirection): String? {
    val source = nodes.firstOrNull { it.key == from } ?: return null
    val candidates = nodes.filter { next -> next.key != from && when (direction) {
        RoomDirection.Left -> next.row == source.row && next.column + next.span <= source.column
        RoomDirection.Right -> next.row == source.row && next.column >= source.column + source.span
        RoomDirection.Up -> next.row < source.row
        RoomDirection.Down -> next.row > source.row
    } }
    return candidates.minWithOrNull(compareBy<RoomFocusNode>(
        { if (direction == RoomDirection.Up || direction == RoomDirection.Down) abs(it.row - source.row) else abs(it.column - source.column) },
        { abs((it.column * 2 + it.span) - (source.column * 2 + source.span)) },
    ))?.key
}

internal data class RoomHeaderReading(val current: String, val detail: String)
private fun roomNumber(value: Double): String = (round(value * 10) / 10).toString().removeSuffix(".0")
internal fun roomClimateHeader(entity: HaEntity?, fields: Set<String> = RoomHeaderFields): RoomHeaderReading {
    if (entity == null || entity.state in setOf("", "unknown", "unavailable")) return RoomHeaderReading(if ("current" in fields) "—" else "", "Unavailable")
    val attrs = entity.attributes
    val unit = entity.temperatureUnit ?: "°"
    fun temperature(key: String) = attrs.optDouble(key).takeIf(Double::isFinite)?.let { roomNumber(it) + unit }
    val current = if ("current" in fields) temperature("current_temperature") ?: "—" else ""
    val low = temperature("target_temp_low")
    val high = temperature("target_temp_high")
    val target = if ("target" !in fields) null else if (entity.state == "heat_cool" && low != null && high != null) "$low–$high" else temperature("temperature")
    val action = attrs.optString("hvac_action").takeIf { it.isNotBlank() && it !in setOf("unknown", "unavailable") && entity.state != "off" }
        ?: entity.state
    val humidity = attrs.optDouble("current_humidity").takeIf { "humidity" in fields && it.isFinite() && it in 0.0..100.0 }?.let { "${roomNumber(it)}% humidity" }
    return RoomHeaderReading(current, listOfNotNull(action.takeIf { "state" in fields }?.replace('_', ' ')?.replaceFirstChar(Char::uppercase),
        target?.let { "Target $it" }, humidity).joinToString(" · "))
}

internal fun roomHeaderEntityIds(item: DashboardCard, room: DashboardRoom, entities: Map<String, HaEntity>): List<String> {
    val visible = roomVisibleIds(item, room, entities).toSet()
    val candidates = when (room.header.mode) {
        RoomHeaderMode.None -> emptyList()
        RoomHeaderMode.Selected, RoomHeaderMode.Composite -> room.header.entities
        RoomHeaderMode.Auto -> room.entities.filter { it.startsWith("climate.") }
    }
    return candidates.filter { it in visible && (!it.startsWith("climate.") || room.header.fields.isNotEmpty()) }
}

internal fun roomEntityHeaderReading(id: String, entity: HaEntity?, fields: Set<String>): RoomHeaderReading =
    if (id.startsWith("climate.")) roomClimateHeader(entity, fields)
    else if (entity == null || entity.state in setOf("", "unknown", "unavailable")) RoomHeaderReading("—", "Unavailable")
    else RoomHeaderReading(entity.reading, "")

/** Give each selected climate detail its own line inside a composite's compact reading. */
internal fun roomCompositeHeaderReading(id: String, entity: HaEntity?, fields: Set<String>): RoomHeaderReading =
    roomEntityHeaderReading(id, entity, fields).let { reading ->
        if (id.startsWith("climate.")) reading.copy(detail = reading.detail.replace(" · ", "\n")) else reading
    }

private fun roomHasTargetControls(entity: HaEntity?) = entity != null && entity.attributes.optInt("supported_features") and 1 != 0 &&
    entity.temperature?.isFinite() == true && entity.state != "heat_cool"

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun RoomsRail(item: DashboardCard, connection: HaConnection, names: Map<String, String>, target: FocusRequester, height: Dp, onFocused: (Boolean) -> Unit) {
    val rooms = item.rooms.orEmpty()
    val colors = MaterialTheme.colorScheme
    val rail = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val spacing = with(density) { 16.dp.roundToPx() }
    val navigation = remember { object { var job: Job? = null } }
    val headers = remember(item.card.key, rooms.size) { List(maxOf(1, rooms.size)) { FocusRequester() } }
    var focusedRoom by remember { mutableIntStateOf(-1) }
    var actualFocusedRoom by remember { mutableIntStateOf(-1) }
    fun centerRoom(index: Int, focusHeader: Boolean) {
        if (index !in rooms.indices) return
        if (focusHeader && focusedRoom == index && navigation.job?.isActive == true) return
        focusedRoom = index
        navigation.job?.cancel()
        navigation.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val bounds = rail.layoutInfo
            val size = bounds.visibleItemsInfo.firstOrNull()?.size ?: return@launch
            val position = roomCenteredScroll(index, rooms.size, size, spacing, bounds.viewportSize.width,
                bounds.beforeContentPadding, bounds.afterContentPadding)
            val step = size + spacing
            roomFocusThenScroll(focus = { !focusHeader || runCatching { headers[index].requestFocus() }.getOrDefault(false) }, place = {
                // Only an unattached destination needs a placement pass; never wait for animation.
                rail.scrollToItem(position / step, position % step)
                withFrameNanos { }
            }, animate = {
                val current = rail.firstVisibleItemIndex * step + rail.firstVisibleItemScrollOffset
                rail.animateScrollBy((position - current).toFloat(), tween(180))
            })
        }
    }
    LaunchedEffect(item.card.key) {
        withFrameNanos { }
        runCatching { headers.first().requestFocus() }
    }
    Column(Modifier.fillMaxWidth().height(height)
        .padding(horizontal = 4.dp, vertical = 8.dp).focusRequester(target).onFocusChanged { onFocused(it.hasFocus) }.focusGroup(),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MdiIcon("floor-plan", size = 24.dp, color = colors.onSurfaceVariant)
            Text(item.card.title.ifBlank { "Rooms" }, fontSize = 21.sp, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (rooms.isEmpty()) {
            Surface(onClick = {}, modifier = Modifier.focusRequester(headers.first()), scale = ClickableSurfaceDefaults.scale(focusedScale = 1f)) {
                Text("Add rooms and choose their entities in the web editor.", Modifier.padding(20.dp), color = colors.onSurface)
            }
        } else BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val side = minOf(maxHeight - 8.dp, maxWidth - 8.dp, 380.dp).coerceAtLeast(1.dp)
            // Share the dashboard's existing suppression of automatic child-focus scrolling.
            CompositionLocalProvider(LocalBringIntoViewSpec provides NoScroll) {
                LazyRow(state = rail, modifier = Modifier.fillMaxWidth().height(side + 8.dp).align(Alignment.Center).roomRailEdgeFade(rail) {
                    roomFadeFocusIndex(focusedRoom, actualFocusedRoom, rail.isScrollInProgress)
                }, contentPadding = PaddingValues(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    itemsIndexed(rooms, key = { index, _ -> index }) { index, room ->
                        RoomDashboard(item, room, connection, names, side, headers[index],
                            onMoveRoom = { direction -> centerRoom(index + direction, focusHeader = true) },
                            onRoomFocused = {
                                actualFocusedRoom = index
                                if (focusedRoom != index) {
                                    centerRoom(index, focusHeader = false)
                                }
                            })
                    }
                }
            }
        }
    }
}

@Composable
private fun RoomDashboard(item: DashboardCard, room: DashboardRoom, connection: HaConnection, names: Map<String, String>, side: Dp,
    header: FocusRequester, onMoveRoom: (Int) -> Unit, onRoomFocused: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val accent = roomAccent(room.icon)
    val pages = roomDashboardPages(item, room, connection.entities)
    var pageIndex by remember { mutableIntStateOf(0) }
    val page = pageIndex.coerceIn(pages.indices)
    val slots = pages[page]
    val headerIds = roomHeaderEntityIds(item, room, connection.entities)
    val composite = room.header.mode == RoomHeaderMode.Composite
    var selectedHeader by remember { mutableStateOf<String?>(null) }
    val headerId = selectedHeader?.takeIf { it in headerIds } ?: headerIds.firstOrNull()
    val headerReading = headerId?.let { roomEntityHeaderReading(it, connection.entities[it], room.header.fields) }
    val headerName = headerId?.let { names[it] ?: connection.entities[it]?.name ?: it }
    val nodes = buildList {
        add(RoomFocusNode("header", -1, 0, 4))
        slots.forEachIndexed { index, slot -> if (!slot.hidden) {
            val row = index / 2 * 2
            val column = index % 2 * 2
            add(RoomFocusNode(slot.id, row, column))
            if (roomHasTargetControls(connection.entities[slot.id]) && slot.id.startsWith("climate.")) {
                add(RoomFocusNode(slot.id + ":minus", row + 1, column, 1))
                add(RoomFocusNode(slot.id + ":plus", row + 1, column + 1, 1))
            }
        } }
        if (pages.size > 1) { add(RoomFocusNode("previous-page", 4, 0)); add(RoomFocusNode("next-page", 4, 2)) }
    }
    val requests = remember(nodes.map { it.key }, header) { nodes.associate { it.key to if (it.key == "header") header else FocusRequester() } }
    var focusedKey by remember { mutableStateOf("header") }
    LaunchedEffect(nodes.map { it.key }) {
        if (focusedKey !in requests) { focusedKey = "header"; runCatching { header.requestFocus() } }
    }
    fun focusModifier(key: String) = Modifier.focusRequester(requests.getValue(key)).onFocusChanged {
        if (it.hasFocus) { focusedKey = key; if (key in headerIds) selectedHeader = key }
    }
    val brush = remember(accent) { Brush.linearGradient(listOf(accent.copy(alpha = 0.14f), Color.Transparent)) }
    Column(Modifier.size(side).background(colors.surfaceVariant.copy(alpha = LocalPopupCardOpacity.current / 100f), RoundedCornerShape(20.dp))
        .background(brush, RoundedCornerShape(20.dp)).border(1.dp, accent.copy(alpha = 0.25f), RoundedCornerShape(20.dp))
        .onFocusChanged { if (it.hasFocus) onRoomFocused() }.focusGroup().onPreviewKeyEvent { event ->
            val direction = when (event.key) {
                Key.DirectionLeft -> RoomDirection.Left; Key.DirectionRight -> RoomDirection.Right
                Key.DirectionUp -> RoomDirection.Up; Key.DirectionDown -> RoomDirection.Down; else -> null
            }
            if (direction == null) false else {
                if (event.type == KeyEventType.KeyDown) {
                    val next = roomFocusNeighbor(nodes, focusedKey, direction)
                    if (next != null) requests[next]?.requestFocus()
                    else if (direction == RoomDirection.Left || direction == RoomDirection.Right) onMoveRoom(if (direction == RoomDirection.Left) -1 else 1)
                }
                true
            }
        }.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        RoomTileSurface(focusModifier("header"), onClick = {
            if (!composite && headerIds.size > 1) selectedHeader = headerIds[(headerIds.indexOf(headerId) + 1) % headerIds.size]
            else nodes.firstOrNull { it.row >= 0 && it.row < 4 }?.let { requests[it.key]?.requestFocus() }
        }, fill = Color.Transparent, accent = accent) {
            Row(Modifier.fillMaxWidth().padding(4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(42.dp).background(accent.copy(alpha = 0.13f), RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
                    MdiIcon(room.icon, size = 29.dp, color = accent)
                }
                Text(room.name, modifier = Modifier.weight(1f), fontSize = 18.sp, color = colors.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val lightSummary = if (room.header.mode == RoomHeaderMode.Auto && headerReading == null) roomLightSummary(item, room, connection.entities) else null
                if (headerReading != null || lightSummary != null) {
                    Column(Modifier.widthIn(max = side * 0.46f)
                        .background(accent.copy(alpha = 0.09f), RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        if (composite && headerIds.isNotEmpty()) {
                            Column(Modifier.width(side * 0.42f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                headerIds.chunked(2).forEach { pair ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        pair.forEach { id ->
                                            val value = roomCompositeHeaderReading(id, connection.entities[id], room.header.fields)
                                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                Text(names[id] ?: connection.entities[id]?.name ?: id, fontSize = 9.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                if (value.current.isNotBlank()) Text(value.current, fontSize = 14.sp, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                if (value.detail.isNotBlank()) Text(value.detail, fontSize = 9.sp, color = colors.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis)
                                            }
                                        }
                                        if (pair.size == 1 && headerIds.size > 1) Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        } else if (headerReading != null) {
                            if (headerIds.size > 1 || headerName != room.name) {
                                Text(headerName.orEmpty() +
                                    if (headerIds.size > 1) " · ${headerIds.indexOf(headerId) + 1}/${headerIds.size}" else "",
                                    fontSize = 9.sp, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (headerReading.current.isNotBlank()) Text(headerReading.current, fontSize = 21.sp, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (headerReading.detail.isNotBlank()) Text(headerReading.detail, fontSize = 10.sp, color = colors.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                                MdiIcon("lightbulb-outline", size = 14.dp, color = accent)
                                Text(lightSummary.orEmpty(), fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val tileHeight = minOf(84.dp, ((maxHeight - 8.dp) / 2).coerceAtLeast(0.dp))
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (row in 0..1) Row(Modifier.height(tileHeight).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (column in 0..1) Box(Modifier.weight(1f).fillMaxHeight()) {
                        val slot = slots.getOrNull(row * 2 + column)
                        if (slot != null && !slot.hidden) RoomDashboardEntity(connection, slot.id, names[slot.id], accent,
                            focusModifier(slot.id), if (slot.id + ":minus" in requests) focusModifier(slot.id + ":minus") else null,
                            if (slot.id + ":plus" in requests) focusModifier(slot.id + ":plus") else null)
                    }
                }
            }
        }
        if (pages.size > 1) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            RoomPageButton("chevron-left", "Previous room page", focusModifier("previous-page"), page > 0) { pageIndex = (page - 1).coerceAtLeast(0) }
            Text("${page + 1} / ${pages.size}", modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                fontSize = 11.sp, color = colors.onSurfaceVariant)
            RoomPageButton("chevron-right", "Next room page", focusModifier("next-page"), page < pages.lastIndex) { pageIndex = (page + 1).coerceAtMost(pages.lastIndex) }
        }
    }
}

private fun roomLightSummary(item: DashboardCard, room: DashboardRoom, entities: Map<String, HaEntity>): String? {
    val lights = roomVisibleIds(item, room, entities).filter { it.startsWith("light.") }
    val on = lights.count { entities[it]?.state == "on" }
    return if (lights.isEmpty()) null else if (on > 0) "$on ${if (on == 1) "light" else "lights"} on"
        else if (lights.all { entities[it]?.state == "off" }) "Lights off" else "Lights unavailable"
}

@Composable
private fun RoomTileSurface(modifier: Modifier, onClick: () -> Unit, fill: Color, accent: Color, content: @Composable BoxScope.() -> Unit) {
    Surface(onClick = onClick, modifier = modifier, shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        border = ClickableSurfaceDefaults.border(border = Border(BorderStroke(1.dp, accent.copy(alpha = 0.10f))),
            focusedBorder = Border(BorderStroke(2.dp, cycleUiColor(DashboardFocusColor)))),
        colors = ClickableSurfaceDefaults.colors(containerColor = fill, focusedContainerColor = RaisedSurface,
            contentColor = MaterialTheme.colorScheme.onSurface, focusedContentColor = MaterialTheme.colorScheme.onSurface), content = content)
}

@Composable
private fun RoomDashboardEntity(connection: HaConnection, id: String, name: String?, accent: Color, modifier: Modifier, minus: Modifier?, plus: Modifier?) {
    val entity = connection.entities[id]
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val action = isHaAction(id)
    val service = haPrimaryService(id, entity?.state, entity?.attributes?.optInt("supported_features") ?: 0)
    val ready = connection.session != null && if (action) connection.runningAction == null else service != null
    val cue = haStateCue(id.substringBefore('.'), entity?.deviceClass, entity?.state)
    val iconColor = if (id.startsWith("light.") && entity?.state == "on") reportedLightColor(entity) ?: HaStateTone.Active.color(colors.onSurfaceVariant)
        else cue?.tone?.color(colors.onSurfaceVariant) ?: accent
    val reading = if (action) if (id.startsWith("button.") || id.startsWith("input_button.")) "Press" else "Run"
        else entity?.reading ?: "Unavailable"
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        RoomTileSurface(modifier.fillMaxWidth().weight(1f), onClick = {
            if (ready) { if (action) connection.runAction(id, scope, context) else connection.control(id, scope, context) }
        }, fill = iconColor.copy(alpha = 0.08f), accent = iconColor) {
            Row(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = if (minus != null) 4.dp else 9.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                MdiIcon(cue?.icon ?: entity?.icon ?: defaultHaIcon(id.substringBefore('.'), null, ""), size = 25.dp, color = iconColor)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(reading, fontSize = if (id.startsWith("sensor.")) 19.sp else 13.sp, color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(name ?: entity?.name ?: id, fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = if (minus != null) 1 else 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (minus != null && plus != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for ((direction, buttonModifier) in listOf(-1 to minus, 1 to plus)) {
                val supported = connection.session != null && roomClimateTarget(entity, direction) != null
                RoomTileSurface(buttonModifier.weight(1f).height(24.dp).semantics {
                    contentDescription = "${if (direction < 0) "Lower" else "Raise"} target temperature: ${name ?: entity?.name ?: id}${if (supported) "" else " (unavailable)"}"
                }, onClick = { if (supported) connection.adjustRoomTemperature(id, direction, scope, context) },
                    fill = accent.copy(alpha = 0.08f), accent = accent) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(if (direction < 0) "−" else "+", fontSize = 17.sp, color = colors.onSurface.copy(alpha = if (supported) 1f else 0.4f))
                    }
                }
            }
        }
    }
}

@Composable
private fun RoomPageButton(icon: String, label: String, modifier: Modifier, enabled: Boolean, click: () -> Unit) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    RoomTileSurface(modifier.width(44.dp).height(24.dp).semantics { contentDescription = label },
        onClick = { if (enabled) click() }, fill = color.copy(alpha = 0.06f), accent = color) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { MdiIcon(icon, size = 19.dp, color = color.copy(alpha = if (enabled) 1f else 0.35f)) }
    }
}
