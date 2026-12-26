package com.evofactory.hal

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Border
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt

/**
 * A card of sensors and actions: a room's, those of one type that have no room, or a block of a
 * dashboard. [key] tells cards apart. [subtitles] head parts of the card, by the index in [ids]
 * of the part's first entity. [gauges] are the entities shown with a bar, and [graphs] the history
 * graphs among [ids].
 */
class SensorCard(
    val key: String,
    val title: String,
    val ids: List<String>,
    val subtitles: Map<Int, String> = emptyMap(),
    // A dashboard's entities shown as a gauge
    val gauges: Map<String, HaGauge> = emptyMap(),
    // A dashboard's history graphs, by their key in [ids] (see isGraphKey)
    val graphs: Map<String, HaGraph> = emptyMap(),
    val visibility: CardVisibility? = null,
) {
    /** A weather alone: shown as a weather card, with its forecast */
    val isWeather get() = ids.size == 1 && isHaWeather(ids.first()) && subtitles.isEmpty()
    val isMediaOnly = ids.isNotEmpty() && ids.all { isHaMediaPlayer(it) && it !in gauges && it !in graphs }

    fun entityRows(twoPerRow: Boolean, halfWidthItems: Set<Int>? = null): List<IntRange> =
        itemRows(ids.indices.toList(), twoPerRow, halfWidthItems).map { it.first()..it.last() }

    internal fun itemRows(positions: List<Int>, twoPerRow: Boolean, halfWidthItems: Set<Int>?): List<List<Int>> = buildList {
        var index = 0
        while (index < positions.size) {
            val first = positions[index++]
            val second = positions.getOrNull(index)
            val bothHalf = halfWidthItems?.let { first in it && second in it } ?: twoPerRow
            if (second != null && bothHalf && ((first + 1)..second).none(subtitles::containsKey) &&
                !isFullWidth(ids[first]) && !isFullWidth(ids[second])) {
                add(listOf(first, second))
                index++
            } else {
                add(listOf(first))
            }
        }
    }

    internal fun isFullWidth(id: String) = isHaWeather(id) || isMediaOnly || id in gauges || id in graphs
}

/**
 * Everything chosen as cards, grouped like Home Assistant's default dashboard: one per room, and
 * for what has no room, one per type (sensors, binary sensors, scenes…). Each weather is a card
 * of its own. Cards come in the order of their first entity in [ids], and entities in their order
 * there, so one list of ids holds both orders. Rooms are known once connected: until then, an
 * entity is under its type.
 */
fun sensorCards(
    ids: List<String>,
    entities: Map<String, HaEntity>,
    grouping: HaCardGrouping = HaCardGrouping.Area,
): List<SensorCard> {
    val anyRoom = grouping == HaCardGrouping.Area && ids.any { !isHaWeather(it) && entities[it]?.area != null }
    return ids
        .groupBy { id ->
            when {
                isHaWeather(id) -> "weather:$id"
                grouping == HaCardGrouping.None -> "entities"
                grouping == HaCardGrouping.Type -> "type:${haEntityType(id)}"
                else -> entities[id]?.area?.let { "room:$it" } ?: "type:${haEntityType(id)}"
            }
        }
        .map { (key, cardIds) ->
            val first = cardIds.first()
            val title = when {
                isHaWeather(first) -> entities[first]?.name ?: "Weather"
                key == "entities" -> "Entities"
                key.startsWith("room:") -> key.removePrefix("room:")
                else -> sensorTypeTitle(haEntityType(first), anyRoom)
            }
            SensorCard(key, title, cardIds)
        }
}

fun HaCardLayout.selectionCards(ids: List<String>, entities: Map<String, HaEntity>): List<SensorCard> {
    val cards = sensorCards(ids, entities, grouping)
    return if (alphabetical) cards.sortedBy { it.title.lowercase() } else cards
}

/** Title of the entities of a [domain] without a room: "Other …" when some have one */
fun sensorTypeTitle(domain: String, anyRoom: Boolean): String {
    val type = when (domain) {
        "sensor" -> "sensors"
        "binary_sensor" -> "binary sensors"
        "scene" -> "scenes"
        "script" -> "scripts"
        "button" -> "buttons"
        else -> domain.replace('_', ' ')
    }
    return if (anyRoom) "Other $type" else type.replaceFirstChar { it.uppercase() }
}

/** [ids] with the card [key] moved [by] cards (-1 up, 1 down) */
fun moveSensorCard(ids: List<String>, entities: Map<String, HaEntity>, key: String, by: Int, grouping: HaCardGrouping): List<String> {
    val cards = sensorCards(ids, entities, grouping).toMutableList()
    val from = cards.indexOfFirst { it.key == key }
    if (from < 0 || from + by !in cards.indices) return ids
    cards.add(from + by, cards.removeAt(from))
    return cards.flatMap { it.ids }
}

/** [ids] with [id] moved [by] places within its card, by swapping with its neighbour */
fun moveSensor(ids: List<String>, entities: Map<String, HaEntity>, id: String, by: Int, grouping: HaCardGrouping): List<String> {
    val group = sensorCards(ids, entities, grouping).firstOrNull { id in it.ids }?.ids
    val other = group?.getOrNull(group.indexOf(id) + by) ?: return ids
    // Swapped in place: the card's first sensor stays where it was, so the cards keep their order
    return ids.map {
        when (it) {
            id -> other
            other -> id
            else -> it
        }
    }
}

// The cards show this far into the margins above and below them, half of each, where they fade out
private val CardPeek = EdgePadding / 2

// The fade where cards are cut off: at the top only in the margin, so the cards show whole down to
// their usual edge; at the bottom the peek and as much again over the cards
private val CardFadeTop = CardPeek
private val CardFadeBottom = CardPeek * 2

/**
 * Where the cards show: [scroll]'s viewport, [height] pixels tall, with fades [fadeTop] and
 * [fadeBottom] at its edges, and [top] pixels above the first card
 */
private class CardWindow(val scroll: ScrollState, val height: Int, val fadeTop: Int, val fadeBottom: Int, val top: Int)

// The views' names sit this much higher than the tab's content: right under the top bar's tabs
private val ViewRowLift = EdgePadding

// Shorter than the top bar's tabs, so the two rows sit close
private val ViewRowHeight = 32.dp

// Narrower and the names get cut: about 3 columns on a TV
private const val DashboardColumns = 3

internal fun dashboardColumnWidth(availableWidth: Dp): Dp =
    ((availableWidth - PanelItemSpacing * (DashboardColumns - 1)) / DashboardColumns).coerceAtLeast(0.dp)

/**
 * The Assistant tab: everything chosen ([entityIds]: weather, sensors, scenes, scripts and buttons), in
 * [sensorCards], with the actions as buttons among the sensors. The cards are spread over as many
 * columns as fit, each going to the shortest column. The remote can land on the cards, to scroll
 * when they don't all fit; where they're cut off, they show a little into the margins, fading
 * out (see [CardPeek]). Up from the top ones goes to
 * [tabFocus]. The remote moves from card to card: OK on one with buttons goes in, to move between
 * them, and Back comes out. [onSetUp] opens the Home Assistant settings: to set it up, log in
 * again or choose sensors.
 *
 * With a [dashboard] chosen (its key), the cards are that dashboard's instead, as the connection
 * read it, with a row of its views above them if it has several. A dashboard Home Assistant
 * builds itself has nothing to read: the chosen entities show instead.
 *
 * With [sectionColumns], each card has a column of its own instead (see [SectionColumns]).
 */
@OptIn(ExperimentalFoundationApi::class) // LocalBringIntoViewSpec
@Composable
fun HaAssistantTab(
    connection: HaConnection,
    homeAssistantSet: Boolean,
    entityIds: List<String>,
    dashboard: String?,
    tabFocus: FocusRequester,
    onSetUp: () -> Unit,
    layout: HaCardLayout = HaCardLayout(),
    modifier: Modifier = Modifier,
    // Each card (a dashboard's section, or a room) in a column of its own, scrolling sideways
    sectionColumns: Boolean = false,
    // Nothing below the tab: the cards go to the screen's edge, cut by it rather than fading out
    toScreenEdge: Boolean = false,
    // From the sides to the cards: the screen's margin on the tab, none in the Home tab's panel
    inset: Dp = EdgePadding,
    fixedColumnWidth: Dp? = null,
    // Before the columns, scrolling with them, e.g. the Home tab's camera (with [sectionColumns])
    leading: LeadingItem? = null,
    // Selects the cards, as a group: up from the tiles on the Home tab
    columnsFocus: FocusRequester? = null,
    customLayout: DashboardLayout? = null,
    homeFocusRequest: Int = 0,
    onHomeFocusHandled: (Int) -> Unit = {},
    onHomeFocusUnavailable: () -> Unit = {},
    renderApps: (@Composable (DashboardCard, FocusRequester, FocusRequester, Dp, (FocusDirection) -> FocusRequester) -> Unit)? = null,
    onPanelRemoteKey: (KeyEvent, () -> Unit) -> Boolean = { _, _ -> false },
    onScreensaverViewChanged: (Int) -> Unit = {},
) {
    val board = connection.dashboard(dashboard)
    val missing = connection.dashboardMissing(dashboard)
    val reading = dashboard != null && board == null && !missing
    val prompt = when {
        !homeAssistantSet && renderApps == null -> null to "Set up Home Assistant"
        connection.status == HaStatus.TokenRejected && renderApps == null -> "Home Assistant rejected the login" to "Log in again"
        customLayout == null && board == null && !reading && entityIds.isEmpty() ->
            (if (missing) "This dashboard is built by Home Assistant itself, with nothing to read" else null) to "Edit dashboard in browser"
        else -> null
    }
    if (prompt != null || reading) {
        LaunchedEffect(homeFocusRequest) {
            if (homeFocusRequest != 0) {
                onHomeFocusHandled(homeFocusRequest)
                onHomeFocusUnavailable()
            }
        }
    }
    if (prompt != null) {
        SettingsPrompt(prompt.first, prompt.second, onSetUp, modifier.cycleUiColors())
        return
    }
    if (reading) {
        Text(
            haStatusMessage(connection) ?: "Reading the dashboard…",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = modifier.padding(horizontal = inset).cycleUiColors(),
        )
        return
    }
    val entities = connection.entities
    val calm = LocalLauncherTheme.current == LauncherTheme.Calm
    var calmOpen by remember(customLayout, board) { mutableStateOf<String?>(null) }
    var roomsOpen by remember(customLayout, board) { mutableStateOf<String?>(null) }
    var entered by remember { mutableStateOf<String?>(null) }
    var viewIndex by remember(board, customLayout) { mutableIntStateOf(0) }
    val selectionAreas = if (customLayout == null && board == null) entityIds.map { entities[it]?.area } else emptyList()
    val targets = remember(customLayout, board, entityIds, layout, selectionAreas) {
        val keys = customLayout?.pages?.flatMap { page -> page.cards.map { it.card.key } }
            ?: board?.views.orEmpty().flatMap { view -> view.cards.map { it.key } }
        (keys + layout.selectionCards(entityIds, entities).map { it.key }).distinct().associateWith { FocusRequester() }
    }
    val calmRailTargets = remember(targets) { targets.keys.associateWith { FocusRequester() } }
    val homeAppsTarget = remember { FocusRequester() }
    val homeAppsFocus = remember { object { var requested = false } }
    LaunchedEffect(homeFocusRequest, customLayout) {
        if (homeFocusRequest == 0) return@LaunchedEffect
        val index = customLayout?.pages?.indexOfFirst { page -> page.cards.any { it.focusOnHome } } ?: -1
        val target = customLayout?.pages?.getOrNull(index)?.cards?.firstOrNull { it.focusOnHome }
        val focused = if (target != null) {
            viewIndex = index
            if (calm) {
                entered = null
                calmOpen = target.card.key.takeIf { target.apps == null && !target.card.isMediaOnly }
            } else if (target.rooms != null && target.card.visibility.isVisible(connection.entities)) {
                roomsOpen = target.card.key
            }
            withFrameNanos { }
            withFrameNanos { }
            if (target.card.visibility.isVisible(connection.entities)) {
                homeAppsFocus.requested = target.apps != null
                try {
                    val requester = if (homeAppsFocus.requested) homeAppsTarget else targets[target.card.key]
                    runCatching { requester?.requestFocus() == true }.getOrDefault(false)
                } finally {
                    homeAppsFocus.requested = false
                }
            } else false
        } else false
        onHomeFocusHandled(homeFocusRequest)
        if (!focused) onHomeFocusUnavailable()
    }
    // With something before the columns (the Home tab's camera), every view's cards follow each
    // other, without the views' names above them
    val views = remember(customLayout?.pages, board?.views, leading != null) {
        (customLayout?.pages?.map { DashboardView(it.title, it.cards.map(DashboardCard::card)) } ?: board?.views.orEmpty()).let { all ->
            if (leading != null && all.size > 1) listOf(DashboardView(all.first().title, all.flatMap { it.cards })) else all
        }
    }
    val viewTabs = remember(views.size) { List(views.size) { FocusRequester() } }
    val page = customLayout?.pages?.getOrNull(viewIndex)
    val pageCards = remember(page, views, viewIndex) {
        page?.cards?.map(DashboardCard::card) ?: views.getOrNull(viewIndex)?.cards.orEmpty()
    }
    val cards = if (board != null || customLayout != null) {
        pageCards.filter { it.visibility.isVisible(entities) }
    } else layout.selectionCards(entityIds, entities)
    val visibleKeys = cards.map { it.key }.toSet()
    val visibleItems = page?.cards.orEmpty().filter { it.card.key in visibleKeys }
    val cardOptions = remember(page) { page?.cards.orEmpty().associateBy { it.card.key } }
    val hiddenItems = cards.associate { card ->
        card.key to cardOptions[card.key]?.itemVisibility.orEmpty().mapNotNull { (key, setting) ->
            key.toIntOrNull()?.takeUnless { setting.rule.isVisible(entities) }?.let { it to setting.keepSpace }
        }.toMap()
    }
    val rowsByCard = cards.associate { card ->
        val options = cardOptions[card.key]
        val hidden = hiddenItems.getValue(card.key)
        val slots = card.ids.indices.filter { hidden[it] != false }
        card.key to card.itemRows(slots, options?.twoPerRow ?: layout.twoPerRow, options?.halfWidthItems)
    }
    val aliases = customLayout?.aliases.orEmpty()
    val templateNames = customLayout?.names ?: board?.names.orEmpty()
    val names = remember(templateNames, aliases) { if (aliases.isEmpty()) templateNames else templateNames + aliases }
    SideEffect { onScreensaverViewChanged(viewIndex) }
    // Up from the top cards: to the views, if there are several, else to the tab
    val cardsUp = viewTabs.getOrNull(viewIndex)?.takeIf { views.size > 1 } ?: tabFocus
    // Roughly in rows of sensors: a weather takes about 5, with its next hours, and a heading 1
    val heights = cards.map { card ->
        if (card.isWeather) 5 else rowsByCard.getValue(card.key).size + 1 + card.subtitles.size + card.gauges.size + 4 * card.ids.count(::isHaWeather) +
            card.graphs.values.sumOf { 2 + it.entities.size } + if (card.isMediaOnly) 3 * card.ids.size else 0
    }
    val scroll = rememberScrollState()
    val sideways = rememberScrollState()
    LaunchedEffect(viewIndex) {
        scroll.scrollTo(0)
        sideways.scrollTo(0)
    }
    // The card whose buttons the remote moves between, after OK on it; Back leaves it
    var focusedCard by remember(customLayout, board, viewIndex) { mutableStateOf<String?>(null) }
    val latestVisibleKeys by rememberUpdatedState(visibleKeys)
    fun cardFocusChanged(key: String, hasFocus: Boolean) {
        if (hasFocus) focusedCard = key
        else if (focusedCard == key && key in latestVisibleKeys) focusedCard = null
    }
    LaunchedEffect(visibleKeys) {
        if (entered !in visibleKeys) entered = null
        if (calmOpen !in visibleKeys) calmOpen = null
        if (roomsOpen !in visibleKeys) roomsOpen = null
        val lost = focusedCard?.takeUnless { it in visibleKeys } ?: return@LaunchedEffect
        focusedCard = null
        val oldItem = cardOptions[lost]
        val nearest = if (oldItem != null) {
            visibleItems.minByOrNull { kotlin.math.abs(it.x - oldItem.x) + kotlin.math.abs(it.y - oldItem.y) }?.card?.key
        } else cards.firstOrNull()?.key
        withFrameNanos { }
        val recovery = if (calm && cardOptions[nearest]?.apps == null && cards.firstOrNull { it.key == nearest }?.isMediaOnly != true) calmRailTargets else targets
        if (focusedCard == null && runCatching { recovery[nearest]?.requestFocus() }.getOrNull() != true) {
            runCatching { cardsUp.requestFocus() }
        }
    }
    val message = haStatusMessage(connection)
        ?: "This dashboard is built by Home Assistant itself: your selection shows instead".takeIf { missing }
        ?: "Nothing on this dashboard can be shown here".takeIf { board != null && views.isEmpty() }
    val density = LocalDensity.current
    Column(
        modifier = modifier
            // Down from the top bar lands on the views, which are to one side, rather than on a card
            .focusProperties {
                onEnter = {
                    if (views.size > 1 && requestedFocusDirection == FocusDirection.Down) {
                        viewTabs.getOrNull(viewIndex)?.requestFocus()
                    } else if (calm && requestedFocusDirection == FocusDirection.Down) {
                        val player = calmPlayerSlots(cards, cardOptions, entities).firstOrNull { !it.hidden }
                        val first = cards.firstOrNull { it.key == player?.cardKey }
                            ?: cards.firstOrNull { !it.isMediaOnly && cardOptions[it.key]?.apps == null }
                        first?.let { (if (it.isMediaOnly) targets else calmRailTargets)[it.key]?.requestFocus() }
                    }
                }
            }
            .focusGroup(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (views.size > 1) {
            Row(
                Modifier
                    // Just under the top bar's tabs, rather than the whole margin below
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        val lift = ViewRowLift.roundToPx()
                        layout(placeable.width, placeable.height - lift) { placeable.place(0, -lift) }
                    }
                    .padding(start = inset, end = inset, bottom = 4.dp)
                    .cycleUiColors()
                    .height(ViewRowHeight),
            ) {
                views.forEachIndexed { index, view ->
                    TabButton(
                        view.title,
                        selected = index == viewIndex,
                        onSelect = { viewIndex = index },
                        secondary = true,
                        modifier = Modifier.focusRequester(viewTabs[index]).focusProperties { up = tabFocus },
                    )
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // Into the margin below, unless over the status line or at the screen's edge already
            val peekBelow = if (message == null && !toScreenEdge) CardPeek else 0.dp
            val bottom = CardsBottom(
                peek = peekBelow,
                // Below the last card once scrolled to the end
                end = if (toScreenEdge) EdgePadding else peekBelow,
                fade = !toScreenEdge,
                // Kept clear below a selected card: the fade, or a margin from the screen's edge
                clearance = if (toScreenEdge) EdgePadding else CardFadeBottom,
            )
            val window = with(density) {
                CardWindow(scroll, constraints.maxHeight + (CardPeek + peekBelow).roundToPx(), CardFadeTop.roundToPx(), bottom.clearance.roundToPx(), CardPeek.roundToPx())
            }
            val width = maxWidth - inset * 2
            val columnWidth = (fixedColumnWidth ?: dashboardColumnWidth(width)).coerceAtMost(width.coerceAtLeast(0.dp))
            val columnCount = if (fixedColumnWidth == null) DashboardColumns else
                (1..DashboardColumns).count { columnWidth * it + PanelItemSpacing * (it - 1) <= width }.coerceAtLeast(1)
            // Each card to the shortest column so far, the leftmost if equal
            val columns = List(columnCount) { mutableListOf<Int>() }
            val columnHeights = IntArray(columnCount)
            heights.forEachIndexed { index, height ->
                val column = columnHeights.indices.minBy { columnHeights[it] }
                columns[column] += index
                columnHeights[column] += height
            }
            // One card, selected as a whole, with its buttons once gone into
            @Composable
            fun Card(
                card: SensorCard,
                up: FocusRequester?,
                window: CardWindow?,
                minHeight: Dp? = null,
                maxHeight: Dp? = null,
                left: FocusRequester? = null,
                right: FocusRequester? = null,
            ) {
                val rooms = cardOptions[card.key]?.rooms
                if (rooms != null) {
                    RoomsCard(cardOptions.getValue(card.key), connection, names, targets.getValue(card.key),
                        (if (LocalInCardPopup.current) maxHeight else minHeight) ?: 100.dp, LocalInCardPopup.current, roomsOpen == card.key,
                        onOpen = { roomsOpen = card.key },
                        onClose = { _ ->
                            roomsOpen = null
                        }, onFocused = { cardFocusChanged(card.key, it) },
                        onPanelRemoteKey = onPanelRemoteKey, up = up, left = left, right = right)
                    return
                }
                // Selection's weather cards have the weather's name as title, which its reading says already
                val weather = card.ids.firstOrNull()?.takeIf { card.isWeather && board == null && customLayout == null }
                val savedRows = rowsByCard.getValue(card.key)
                val inPopup = LocalInCardPopup.current
                val popupColumns = LocalPopupCardColumns.current
                val rows = if (inPopup) card.popupRows(savedRows.flatten(), popupColumns) else savedRows
                val halfWidthItems = if (inPopup) {
                    if (popupColumns == 2) rows.flatten().toSet() else emptySet()
                } else cardOptions[card.key]?.halfWidthItems.orEmpty()
                val hidden = hiddenItems.getValue(card.key)
                val buttonRows = rows.flatMapIndexed { row, positions ->
                    positions.filter { it !in hidden && card.hasControl(card.ids[it]) }.map { it to row }
                }.toMap()
                AssistantCard(
                    target = targets[card.key],
                    onCardFocusChanged = { cardFocusChanged(card.key, it) },
                    up = up,
                    left = left,
                    right = right,
                    window = window,
                    buttonRows = buttonRows,
                    entered = entered == card.key,
                    onEnter = { entered = card.key },
                    onLeave = { entered = null },
                    minHeight = minHeight,
                    maxHeight = maxHeight,
                    mediaOnly = card.isMediaOnly,
                ) { raised, cardFocused, firstButton, onButtonFocused ->
                    if (weather != null) {
                        WeatherReading(entities[weather], connection.hourly[weather], connection.daily[weather])
                    } else {
                        CardContent(card, rows, hidden.keys, buttonRows.keys.firstOrNull(), connection, names, aliases,
                            entered == card.key, raised, firstButton, onButtonFocused,
                            halfWidthItems,
                            compactMedia = maxHeight != null && maxHeight / rows.size.coerceAtLeast(1) < 120.dp,
                            mediaMinHeight = minHeight ?: 0.dp,
                            cardFocused = cardFocused)
                    }
                }
            }
            if (calm) {
                CalmDashboard(
                    connection = connection,
                    cards = cards,
                    options = cardOptions,
                    entities = entities,
                    names = names,
                    up = cardsUp,
                    targets = targets,
                    railTargets = calmRailTargets,
                    homeAppsTarget = homeAppsTarget,
                    openCard = calmOpen,
                    onOpen = { calmOpen = it; entered = it },
                    onFocused = ::cardFocusChanged,
                    onPanelRemoteKey = onPanelRemoteKey,
                    renderApps = renderApps,
                    renderCard = { card, height ->
                        LaunchedEffect(card.key) {
                            withFrameNanos { }
                            if (entered != card.key) targets[card.key]?.requestFocus()
                        }
                        Card(card, null, null, minHeight = minOf(160.dp, height), maxHeight = height)
                    },
                )
                return@BoxWithConstraints
            }
            if (page != null) {
                val gap = minOf(PanelItemSpacing, width.coerceAtLeast(0.dp) / (page.visibleColumns * 2))
                val cell = ((width - gap * (page.visibleColumns - 1)) / page.visibleColumns).coerceAtLeast(0.dp)
                val wide = page.columns > page.visibleColumns
                val gridWidth = (cell + gap) * page.columns - gap
                val topMargin = minOf(CardPeek, maxHeight / 4)
                val bottomMargin = minOf(EdgePadding, maxHeight / 4)
                val usableHeight = (maxHeight - topMargin - bottomMargin).coerceAtLeast(0.dp)
                val rowGap = minOf(4.dp, usableHeight / (DashboardScreenRows * 2))
                val step = (usableHeight + rowGap) / DashboardScreenRows
                val rows = visibleItems.maxOfOrNull { it.y + it.height } ?: 0
                CompositionLocalProvider(LocalBringIntoViewSpec provides MinimalScroll) {
                    Box(Modifier.fillMaxSize()
                        .then(if (wide) Modifier.horizontalScroll(sideways) else Modifier)
                        .verticalScroll(scroll).padding(
                        start = inset, end = inset, top = topMargin, bottom = bottomMargin,
                    )) {
                        Box(Modifier.width(gridWidth).height((step * rows - rowGap).coerceAtLeast(0.dp))) {
                            visibleItems.sortedWith(compareBy(DashboardCard::y, DashboardCard::x)).forEach { item ->
                                key(item.card.key) {
                                    val height = step * item.height.coerceAtMost(DashboardScreenRows) - rowGap
                                    Box(
                                        Modifier.offset((cell + gap) * item.x, step * item.y)
                                            .width((cell + gap) * item.width - gap),
                                    ) {
                                        if (item.apps != null && renderApps != null) {
                                            val target = targets.getValue(item.card.key)
                                            Box(Modifier.onFocusChanged { cardFocusChanged(item.card.key, it.hasFocus) }
                                                .focusProperties {
                                                    onEnter = {
                                                        if (!homeAppsFocus.requested) target.requestFocus()
                                                    }
                                                }.focusGroup()) {
                                                renderApps(item, target, homeAppsTarget, height) { direction ->
                                                    neighboringCard(item, visibleItems, direction)?.let { targets[it.card.key] }
                                                        ?: if (direction == FocusDirection.Up) cardsUp else FocusRequester.Cancel
                                                }
                                            }
                                        } else {
                                            fun beside(direction: FocusDirection): FocusRequester? =
                                                if (wide) neighboringCard(item, visibleItems, direction)?.let { targets[it.card.key] }
                                                else null
                                            Card(
                                                item.card, cardsUp.takeIf { item.y == 0 }, null, height, height,
                                                left = beside(FocusDirection.Left), right = beside(FocusDirection.Right),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                return@BoxWithConstraints
            }
            if (sectionColumns) {
                SectionColumns(cards, viewIndex, bottom, inset, cardsUp, leading, columnsFocus, columnWidth) { card, up, columnWindow, minHeight, maxHeight ->
                    Card(card, up, columnWindow, minHeight, maxHeight)
                }
                return@BoxWithConstraints
            }
            // Scrolls only as much as a selected card needs, in whole pixels: TVs otherwise keep it at
            // a fixed height on screen, which moved everything by a pixel back and forth with
            // each update of a card (Kitchen TV, 2026-11-04)
            // Room on the sides for a card gone into, which is a little larger, when there's no inset
            val sideRoom = if (inset > 0.dp) 0.dp else PanelItemSpacing / 2
            CompositionLocalProvider(LocalBringIntoViewSpec provides MinimalScroll) {
                Row(
                    modifier = Modifier
                        .extendVertically(CardPeek, peekBelow)
                        .extendHorizontally(sideRoom)
                        .fillMaxSize()
                        .fadingEdges(scroll, bottom = bottom.fade)
                        .verticalScroll(scroll)
                        // Where the cards start and end once scrolled to either end: the usual margins
                        .padding(start = inset + sideRoom, end = inset + sideRoom, top = CardPeek, bottom = bottom.end),
                    horizontalArrangement = Arrangement.spacedBy(PanelItemSpacing),
                ) {
                    columns.forEach { indices ->
                        Column(Modifier.width(columnWidth), verticalArrangement = Arrangement.spacedBy(PanelItemSpacing)) {
                            indices.forEachIndexed { position, index ->
                                val card = cards[index]
                                key(card.key) { Card(card, if (position == 0) cardsUp else null, window) }
                            }
                        }
                    }
                }
            }
        }
        message?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = inset).cycleUiColors(),
            )
        }
    }
}

/**
 * The cards one per column, as many columns as there are cards, scrolling sideways: as many as
 * fit show whole (three on the tab). The last column ends at the [inset] once scrolled to the end.
 * Each column scrolls up and down on its own. [card]
 * draws a card, given where up goes from it and its column's window.
 */
@OptIn(ExperimentalFoundationApi::class) // LocalBringIntoViewSpec
@Composable
private fun BoxWithConstraintsScope.SectionColumns(
    cards: List<SensorCard>,
    viewIndex: Int,
    bottom: CardsBottom,
    inset: Dp,
    up: FocusRequester,
    leading: LeadingItem?,
    columnsFocus: FocusRequester?,
    columnWidth: Dp,
    card: @Composable (SensorCard, FocusRequester?, CardWindow?, Dp?, Dp?) -> Unit,
) {
    val density = LocalDensity.current
    val viewHeight = constraints.maxHeight
    val gap = PanelItemSpacing
    // What comes before the columns, with its gap
    val lead = leading?.let { it.width + gap } ?: 0.dp
    val shown = if (leading == null) DashboardColumns else 1
    // What shows of each neighbour once scrolled: what's left, shared between the two edges
    val sidePeek = ((maxWidth - columnWidth * shown - gap * (shown + 1)) / 2).coerceAtLeast(0.dp)
    val sideways = rememberScrollState()
    // The column on the left of those shown whole, and the one selected
    var first by remember(viewIndex) { mutableIntStateOf(0) }
    var selected by remember(viewIndex) { mutableStateOf<String?>(null) }
    val selectedIndex = selected?.let { selectedKey ->
        if (selectedKey.isEmpty()) -1 else cards.indexOfFirst { it.key == selectedKey }.takeIf { it >= 0 }
    }
    LaunchedEffect(viewIndex) { sideways.scrollTo(0) }
    LaunchedEffect(selectedIndex, cards.size) {
        val index = selectedIndex ?: return@LaunchedEffect
        if (leading != null) {
            // Only as far as the column and a twentieth of each neighbour need; back to the start
            // beside what comes first
            val target = with(density) {
                if (index <= 0) {
                    0
                } else {
                    val peek = CardSidePadding
                    val left = inset + lead + (columnWidth + gap) * index
                    val right = left + columnWidth
                    val end = right + if (index < cards.size - 1) gap + peek else inset
                    sideways.value.coerceIn((end - maxWidth).roundToPx(), (left - gap - peek).roundToPx())
                }
            }
            sideways.animateScrollTo(target.coerceIn(0, sideways.maxValue))
            return@LaunchedEffect
        }
        first = when {
            index < first -> index
            index > first + shown - 1 -> index - (shown - 1)
            else -> first
        }
        // Column [first] starts after a little of the one before and a gap; the first one at the inset
        val target = with(density) {
            if (first == 0) 0 else (inset + (columnWidth + gap) * first - gap - sidePeek).roundToPx()
        }
        sideways.animateScrollTo(target.coerceIn(0, sideways.maxValue))
    }
    // Sideways, only [selected] scrolls; up and down, each column keeps its selected card in view
    // Room on each side of a column for its card gone into, which is a little larger: half the
    // gap, and as much at the ends when there's no inset
    val sideRoom = gap / 2
    val endRoom = if (inset > 0.dp) 0.dp else sideRoom
    CompositionLocalProvider(LocalBringIntoViewSpec provides NoScroll) {
        Row(
            modifier = Modifier
                .extendHorizontally(endRoom)
                .fillMaxSize()
                .horizontalScroll(sideways)
                .padding(horizontal = inset + endRoom),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            if (leading != null) {
                Box(Modifier.width(leading.width).onFocusChanged { if (it.hasFocus) selected = "" }) { leading.content() }
            }
            // The columns, as a group the remote can be sent to
            Row(
                modifier = Modifier.then(if (columnsFocus != null) Modifier.focusRequester(columnsFocus) else Modifier).focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
            cards.forEach { item ->
                // Beside the camera: as tall as it, what doesn't fit scrolling inside the card
                if (leading != null) {
                    key(item.key) {
                        Box(
                            Modifier
                                .width(columnWidth)
                                .extendHorizontally(sideRoom)
                                .padding(horizontal = sideRoom)
                                .onFocusChanged { if (it.hasFocus) selected = item.key },
                        ) {
                            card(item, up, null, leading.height, leading.height)
                        }
                    }
                    return@forEach
                }
                key(item.key) {
                    val scroll = rememberScrollState()
                    val window = with(density) {
                        CardWindow(scroll, viewHeight + (CardPeek + bottom.peek).roundToPx(), CardFadeTop.roundToPx(), bottom.clearance.roundToPx(), CardPeek.roundToPx())
                    }
                    // At least the column's whole height, down to where the cards end once scrolled
                    val fullHeight = with(density) { viewHeight.toDp() } + bottom.peek - bottom.end
                    CompositionLocalProvider(LocalBringIntoViewSpec provides MinimalScroll) {
                        Column(
                            Modifier
                                .width(columnWidth)
                                .extendHorizontally(sideRoom)
                                .extendVertically(CardPeek, bottom.peek)
                                .fillMaxHeight()
                                .onFocusChanged { if (it.hasFocus) selected = item.key }
                                .fadingEdges(scroll, bottom = bottom.fade)
                                .verticalScroll(scroll)
                                .padding(start = sideRoom, end = sideRoom, top = CardPeek, bottom = bottom.end),
                        ) {
                            card(item, up, window, fullHeight, null)
                        }
                    }
                }
            }
            }
        }
    }
}

/**
 * What comes before the columns and scrolls with them, e.g. the Home tab's camera, [width] wide
 * and [height] high: the cards next to it are no higher
 */
class LeadingItem(val width: Dp, val height: Dp, val content: @Composable () -> Unit)

// The share of the next column showing at first

// Between a card's edge and what's inside it
private val CardSidePadding = 16.dp

/** Never scrolls to bring something into view: for a scroll that's moved by hand */
@OptIn(ExperimentalFoundationApi::class)
internal val NoScroll = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = 0f
}

/**
 * Scrolls a selected card into view only when it isn't, and only as far as needed, in whole pixels
 * (Android's own behaviour on phones)
 */
@OptIn(ExperimentalFoundationApi::class)
private val MinimalScroll = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val end = offset + size
        val distance = when {
            // In view already, or larger than the view and filling it
            offset >= 0 && end <= containerSize -> 0f
            offset < 0 && end > containerSize -> 0f
            abs(offset) < abs(end - containerSize) -> offset
            else -> end - containerSize
        }
        return round(distance)
    }
}

/** Measured [by] wider on each side than given, over what's next to it, without moving what's around */
private fun Modifier.extendHorizontally(by: Dp) = layout { measurable, constraints ->
    val extra = by.roundToPx()
    val placeable = measurable.measure(
        constraints.copy(minWidth = constraints.minWidth + 2 * extra, maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth + 2 * extra else constraints.maxWidth),
    )
    layout(placeable.width - 2 * extra, placeable.height) { placeable.place(-extra, 0) }
}

/** Measured [top] and [bottom] taller than given, over what's above and below it, without moving what's around */
private fun Modifier.extendVertically(top: Dp, bottom: Dp) = layout { measurable, constraints ->
    val above = top.roundToPx()
    val extra = above + bottom.roundToPx()
    val placeable = measurable.measure(constraints.copy(minHeight = constraints.minHeight + extra, maxHeight = constraints.maxHeight + extra))
    layout(placeable.width, constraints.maxHeight) { placeable.place(0, -above) }
}

/**
 * How the cards end at the bottom: how far they show into the margin below ([peek]), the space
 * under the last one once scrolled to the end, whether they [fade] out, and the room kept clear
 * below a selected card
 */
private class CardsBottom(val peek: Dp, val end: Dp, val fade: Boolean, val clearance: Dp)

/** Fades out at the top, and at the [bottom] if asked, where [scroll] has more: to transparent, so what's behind shows */
private fun Modifier.fadingEdges(scroll: ScrollState, bottom: Boolean = true) = this
    .graphicsLayer {
        val fading = scroll.value > 0 || bottom && scroll.canScrollForward
        compositingStrategy = if (fading) CompositingStrategy.Offscreen else CompositingStrategy.Auto
    }
    .drawWithCache {
        val topFade = minOf(CardFadeTop.toPx(), size.height)
        val bottomFade = minOf(CardFadeBottom.toPx(), size.height)
        val topMask = Brush.verticalGradient(listOf(Color.Transparent, Color.Black), endY = topFade)
        val bottomMask = Brush.verticalGradient(
            listOf(Color.Black, Color.Transparent), startY = size.height - bottomFade, endY = size.height,
        )
        onDrawWithContent {
            drawContent()
            if (topFade > 0 && scroll.value > 0) {
                drawRect(topMask, size = Size(size.width, topFade), blendMode = BlendMode.DstIn)
            }
            if (bottomFade > 0 && bottom && scroll.canScrollForward) {
                drawRect(bottomMask, Offset(0f, size.height - bottomFade), Size(size.width, bottomFade), blendMode = BlendMode.DstIn)
            }
        }
    }

/**
 * For a card taller than the screen, which the remote would otherwise leave before its end is
 * seen: up and down scroll through it, half a screen at a time, before going to the next card,
 * until it's clear of the [window]'s fades. The card's column must be at the top of the cards.
 * Not while [active] is false, e.g. inside the card, where the buttons scroll into view.
 */
@Composable
private fun Modifier.scrollsThrough(window: CardWindow, active: Boolean): Modifier {
    val scope = rememberCoroutineScope()
    var top by remember { mutableIntStateOf(0) }
    var bottom by remember { mutableIntStateOf(0) }
    val scroll = window.scroll
    return this
        .onPlaced {
            top = window.top + it.positionInParent().y.roundToInt()
            bottom = top + it.size.height
        }
        .onPreviewKeyEvent { event ->
            // Hidden that way, or under the fade; no further than it can scroll
            val step = when (event.key) {
                Key.DirectionDown -> minOf(bottom - (scroll.value + window.height - window.fadeBottom), window.height / 2, scroll.maxValue - scroll.value)
                Key.DirectionUp -> -minOf(scroll.value + window.fadeTop - top, window.height / 2, scroll.value)
                else -> 0
            }
            // Nothing hidden that way: the remote moves on
            if (step == 0 || !active || (event.key == Key.DirectionDown) != (step > 0)) return@onPreviewKeyEvent false
            if (event.type == KeyEventType.KeyDown) scope.launch { scroll.animateScrollBy(step.toFloat()) }
            true
        }
}

/**
 * A card on the Assistant tab, which the remote selects as a whole, outlined; [up] is where up
 * goes from it. If [buttonRows] lists any controls, OK [onEnter]s it: it's then raised and a little larger, the
 * remote moves between its buttons, from the first one, and Back [onLeave]s it, back on the card.
 * An arrow past its edge (from the first or last button, or sideways) leaves it for the next card
 * that way. [content] gets whether the card is raised, its first button, and what to
 * call when a button is selected, with its index. A card taller than the screen scrolls through,
 * see [scrollsThrough]. With a [maxHeight] instead of a [window], the card is no taller, and what
 * doesn't fit scrolls inside it, fading out at its edges (see [scrollsInside]). It's at least
 * [minHeight] high, e.g. to fill a column.
 */
@OptIn(ExperimentalFoundationApi::class) // BringIntoViewRequester, LocalBringIntoViewSpec
@Composable
private fun AssistantCard(
    up: FocusRequester?,
    window: CardWindow?,
    buttonRows: Map<Int, Int>,
    entered: Boolean,
    onEnter: () -> Unit,
    onLeave: () -> Unit,
    minHeight: Dp? = null,
    maxHeight: Dp? = null,
    target: FocusRequester? = null,
    onCardFocusChanged: (Boolean) -> Unit = {},
    mediaOnly: Boolean = false,
    left: FocusRequester? = null,
    right: FocusRequester? = null,
    content: @Composable (raised: Boolean, cardFocused: Boolean, firstButton: FocusRequester, onButtonFocused: (Int) -> Unit) -> Unit,
) {
    val card = target ?: remember { FocusRequester() }
    val firstButton = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    var focused by remember { mutableStateOf(false) }
    var focusedButton by remember { mutableIntStateOf(-1) }
    // Selected, it comes into view clear of the fades
    val bringer = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    var size by remember { mutableStateOf(IntSize.Zero) }
    val scale by animateFloatAsState(if (entered) EnteredCardScale else 1f, label = "card scale")
    // Once the buttons can take the selection, or the card again
    var moveFocus by remember { mutableStateOf(entered) }
    LaunchedEffect(entered, moveFocus, buttonRows.keys) {
        val lostButton = entered && focusedButton >= 0 && focusedButton !in buttonRows
        if (!moveFocus && !lostButton) return@LaunchedEffect
        if (entered && buttonRows.isEmpty()) {
            onLeave()
            moveFocus = true
            return@LaunchedEffect
        }
        withFrameNanos { }
        runCatching { (if (entered) firstButton else card).requestFocus() }
        moveFocus = false
    }
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(if (LocalLauncherTheme.current == LauncherTheme.Calm) 18.dp else 12.dp)
    val inner = rememberScrollState()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { size = it }
            .bringIntoViewRequester(bringer)
            .then(if (window != null) Modifier.scrollsThrough(window, active = !entered) else Modifier.scrollsInside(inner, active = !entered))
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .onFocusChanged { onCardFocusChanged(it.hasFocus) }
            .focusGroup()
            .onPreviewKeyEvent { event ->
                val release = event.type == KeyEventType.KeyUp
                val direction = ArrowDirections[event.key]
                when {
                    // Past the edge: on to the next card that way, if there's one
                    entered && direction != null -> {
                        val row = buttonRows[focusedButton]
                        val buttons = buttonRows.keys.toList()
                        val index = buttons.indexOf(focusedButton)
                        val edge = when (event.key) {
                            Key.DirectionUp -> row == buttonRows.values.firstOrNull()
                            Key.DirectionDown -> row == buttonRows.values.lastOrNull()
                            Key.DirectionLeft -> buttons.getOrNull(index - 1)?.let(buttonRows::get) != row
                            Key.DirectionRight -> buttons.getOrNull(index + 1)?.let(buttonRows::get) != row
                            else -> true
                        }
                        if (!edge) return@onPreviewKeyEvent false
                        if (!release) {
                            val next = when (direction) {
                                FocusDirection.Up -> up
                                FocusDirection.Left -> left
                                FocusDirection.Right -> right
                                else -> null
                            }
                            val moved = next?.let { runCatching { it.requestFocus() }.getOrDefault(false) }
                                ?: focusManager.moveFocus(direction)
                            if (moved) onLeave()
                        }
                        true
                    }
                    !entered && focused && buttonRows.isNotEmpty() && event.key in OkKeys -> {
                        if (release) {
                            onEnter()
                            moveFocus = true
                        }
                        true
                    }
                    entered && event.key == Key.Back -> {
                        if (release) {
                            onLeave()
                            moveFocus = true
                        }
                        true
                    }
                    else -> false
                }
            }
            .focusRequester(card)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused && window != null) {
                    val rect = Rect(0f, -window.fadeTop.toFloat(), size.width.toFloat(), size.height + window.fadeBottom.toFloat())
                    scope.launch { bringer.bringIntoView(rect) }
                }
            }
            .focusProperties {
                if (up != null) this.up = up
                if (left != null) this.left = left
                if (right != null) this.right = right
                // Inside, only the buttons take the selection
                canFocus = !entered
            }
            .focusable()
            // Selected: a bright outline; gone into: a dim one, while its button is lit
            .then(
                when {
                    mediaOnly -> Modifier
                    focused -> Modifier.border(BorderStroke(2.dp, cycleUiColor(DashboardFocusColor)), shape)
                    entered -> Modifier.border(1.dp, cycleUiColor(DashboardPanelOutline), shape)
                    else -> Modifier
                },
            )
            .heightIn(min = minHeight ?: Dp.Unspecified, max = maxHeight ?: Dp.Unspecified)
            .then(if (mediaOnly) Modifier else Modifier
                .dashboardCard(if (entered) RaisedSurface else colors.surfaceVariant, shape, cyclePaints = true, focused = focused || entered)
                .padding(horizontal = CardSidePadding, vertical = if (maxHeight != null) 0.dp else 12.dp)),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (maxHeight == null) {
            content(entered, focused, firstButton) { focusedButton = it }
        } else {
            // Scrolls inside the card, fading out at its edges; its buttons come into view as they're selected
            CompositionLocalProvider(LocalBringIntoViewSpec provides MinimalScroll) {
                Column(
                    Modifier.fadingEdges(inner).verticalScroll(inner).padding(vertical = if (mediaOnly) 0.dp else 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    content(entered, focused, firstButton) { focusedButton = it }
                }
            }
        }
    }
}

/**
 * For a card whose content scrolls inside it ([scroll]): up and down scroll through what's hidden
 * that way, half the card at a time, before going to the next card. Not while [active] is false,
 * e.g. inside the card, where the buttons scroll into view.
 */
@Composable
private fun Modifier.scrollsInside(scroll: ScrollState, active: Boolean): Modifier {
    val scope = rememberCoroutineScope()
    return onPreviewKeyEvent { event ->
        val half = scroll.viewportSize / 2
        val step = when (event.key) {
            Key.DirectionDown -> minOf(scroll.maxValue - scroll.value, half)
            Key.DirectionUp -> -minOf(scroll.value, half)
            else -> 0
        }
        if (step == 0 || !active) return@onPreviewKeyEvent false
        if (event.type == KeyEventType.KeyDown) scope.launch { scroll.animateScrollBy(step.toFloat()) }
        true
    }
}

private val OkKeys = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

private val ArrowDirections = mapOf(
    Key.DirectionUp to FocusDirection.Up,
    Key.DirectionDown to FocusDirection.Down,
    Key.DirectionLeft to FocusDirection.Left,
    Key.DirectionRight to FocusDirection.Right,
)

// The card gone into: a little larger, within the gap between columns
private const val EnteredCardScale = 1.03f

/**
 * A room's or a type's card, or a dashboard's block: its title, then its sensors, with its actions
 * as buttons among them, a step lighter on a [raised] card, which is lighter itself. A dashboard's
 * block can have headings within it, and weathers, shown with their forecast.
 */
@Composable
private fun CardContent(
    card: SensorCard,
    rows: List<List<Int>>,
    hidden: Set<Int>,
    firstControl: Int?,
    connection: HaConnection,
    // The names a dashboard's cards give entities, in place of their own
    names: Map<String, String>,
    aliases: Map<String, String>,
    entered: Boolean,
    raised: Boolean,
    firstButton: FocusRequester,
    onButtonFocused: (Int) -> Unit,
    halfWidthItems: Set<Int> = emptySet(),
    compactMedia: Boolean = false,
    mediaMinHeight: Dp = 0.dp,
    cardFocused: Boolean = false,
) {
    val alignMixedReadings = !card.isMediaOnly && card.ids.any(::isHaMediaPlayer)
    @Composable
    fun Entity(position: Int, headings: List<String> = emptyList(), footer: List<String> = emptyList()) {
        val id = card.ids[position]
        card.graphs[id]?.let { graph ->
            HistoryGraph(connection, graph, names, aliases)
            return
        }
        if (isHaWeather(id)) {
            WeatherReading(connection.entities[id], connection.hourly[id], connection.daily[id])
            return
        }
        if (!card.hasControl(id)) {
            val gauge = card.gauges[id]
            if (gauge != null) {
                GaugeReading(id, connection.entities[id], names[id], gauge)
            } else {
                Box(Modifier.padding(horizontal = if (alignMixedReadings) ControlRowInset else 0.dp)) {
                    SensorReading(id, connection.entities[id], names[id])
                }
            }
            return
        }
        val modifier = Modifier
            .then(if (position == firstControl) Modifier.focusRequester(firstButton) else Modifier)
            .onFocusChanged { if (it.isFocused) onButtonFocused(position) }
            // Only once gone into the card
            .focusProperties { canFocus = entered && position !in hidden }
        if (isHaStatefulControl(id)) {
            StatefulControlRow(connection, id, names[id], modifier, card.isMediaOnly, compactMedia, cardFocused && !entered, headings, footer)
        } else if (isHaSelect(id)) {
            SelectRow(connection, id, names[id], modifier)
        } else {
            ActionButton(connection, id, name = names[id], raised = raised, modifier = modifier)
        }
    }
    @Composable
    fun Slot(position: Int, headings: List<String> = emptyList(), footer: List<String> = emptyList()) {
        key(position) {
            if (position in hidden) {
                // Measure the same content to reserve its space without placing it.
                Box(Modifier.layout { measurable, constraints ->
                    val item = measurable.measure(constraints)
                    layout(item.width, item.height) {}
                }) { Entity(position) }
            } else {
                val id = card.ids[position]
                val light = id.startsWith("light.") && id !in card.gauges && id !in card.graphs
                if (card.isMediaOnly) Entity(position, headings, footer)
                else Box(if (light) Modifier else Modifier.cycleUiColors()) { Entity(position, headings, footer) }
            }
        }
    }
    if (card.isMediaOnly) {
        val positions = rows.flatten()
        val visible = positions.filterNot { it in hidden }
        val lastVisible = visible.lastOrNull()
        if (visible.isEmpty()) {
            if (card.title.isNotBlank()) CardHeading(card.title, Modifier.cycleUiColors())
            card.subtitles.toSortedMap().values.forEach { CardHeading(it, Modifier.cycleUiColors()) }
        }
        MediaPanelColumn(Modifier.fillMaxWidth().heightIn(min = mediaMinHeight)) {
            var previousVisible = -1
            positions.forEach { position ->
                val headings = if (position in hidden) emptyList() else buildList {
                    if (previousVisible < 0 && card.title.isNotBlank()) add(card.title)
                    for (index in previousVisible + 1..position) card.subtitles[index]?.let(::add)
                    previousVisible = position
                }
                val footer = if (position == lastVisible) {
                    (position + 1..card.ids.size).mapNotNull(card.subtitles::get)
                } else emptyList()
                Box(Modifier.fillMaxWidth(), propagateMinConstraints = true) {
                    Slot(position, headings, footer)
                }
            }
        }
        return
    }
    if (card.title.isNotEmpty()) CardHeading(card.title, Modifier.cycleUiColors())
    var nextHeading = 0
    for (row in rows) {
        val first = row.first()
        for (index in nextHeading..first) {
            card.subtitles[index]?.let { CardHeading(it, Modifier.padding(top = 8.dp).cycleUiColors()) }
        }
        nextHeading = row.last() + 1
        if (row.size == 1 && first in halfWidthItems && !card.isFullWidth(card.ids[first])) {
            Box(Modifier.fillMaxWidth(0.5f)) { Slot(first) }
        } else {
            HaEntityRow(row.indices) { Slot(row[it]) }
        }
    }
    for (index in nextHeading until card.ids.size) {
        card.subtitles[index]?.let { CardHeading(it, Modifier.padding(top = 8.dp).cycleUiColors()) }
    }
    card.subtitles[card.ids.size]?.let { CardHeading(it, Modifier.cycleUiColors()) }
}

@Composable
private fun MediaPanelColumn(modifier: Modifier, content: @Composable () -> Unit) {
    Layout(content = content, modifier = modifier) { panels, constraints ->
        val gap = 6.dp.roundToPx()
        val totalGap = gap * (panels.size - 1).coerceAtLeast(0)
        val naturalHeights = panels.map { it.minIntrinsicHeight(constraints.maxWidth) }
        val minimumHeights = mediaPanelMinimumHeights(naturalHeights, constraints.minHeight, gap)
        val measured = panels.mapIndexed { index, panel ->
            val height = minimumHeights[index].coerceAtMost(constraints.maxHeight)
            panel.measure(constraints.copy(minHeight = height, maxHeight = height))
        }
        val height = (measured.sumOf { it.height } + totalGap).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(constraints.maxWidth, height) {
            var top = 0
            measured.forEach { panel ->
                panel.placeRelative(0, top)
                top += panel.height + gap
            }
        }
    }
}

/** Stretch the visible group to its grid slot while leaving oversized content scrollable. */
internal fun mediaPanelMinimumHeights(naturalHeights: List<Int>, gridHeight: Int, gap: Int): List<Int> {
    val count = naturalHeights.size
    val totalGap = gap * (count - 1).coerceAtLeast(0)
    val spare = (gridHeight - naturalHeights.sum() - totalGap).coerceAtLeast(0)
    return naturalHeights.mapIndexed { index, height ->
        height + spare / count + if (index < spare % count) 1 else 0
    }
}

@Composable
internal fun HaEntityRow(positions: IntRange, content: @Composable (Int) -> Unit) {
    if (positions.first == positions.last) {
        content(positions.first)
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
            for (position in positions) {
                Box(Modifier.weight(1f)) { content(position) }
            }
        }
    }
}

/** A card's title, or the title of a part of it */
@Composable
private fun CardHeading(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(bottom = 2.dp),
    )
}

/** Entities that accept OK when displayed as readings or actions in a card. */
private fun SensorCard.hasControl(id: String) =
    isMediaOnly || (!isFullWidth(id) && (isHaAction(id) || isHaStatefulControl(id) || isHaSelect(id)))

@Composable
internal fun StatefulControlRow(
    connection: HaConnection,
    id: String,
    name: String?,
    modifier: Modifier,
    showMedia: Boolean,
    compactMedia: Boolean,
    groupFocused: Boolean,
    headings: List<String>,
    footer: List<String>,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val ready = connection.session != null
    val light = id.startsWith("light.")
    var rowFocused by remember { mutableStateOf(false) }
    val focusBorder = if (showMedia || light) Border(BorderStroke(2.dp, cycleUiColor(DashboardFocusColor))) else DashboardFocusBorder
    val border = when {
        groupFocused && showMedia -> focusBorder
        showMedia -> Border(BorderStroke(1.dp, cycleUiColor(DashboardPanelOutline)))
        else -> Border.None
    }
    val container = if (showMedia) cycleUiColor(darkenCycleSurface(colors.surfaceVariant))
        .copy(alpha = (if (groupFocused || rowFocused) LocalFocusedCardOpacity.current else LocalDashboardCardOpacity.current) / 100f)
        else Color.Transparent
    val secondary = if (showMedia) cycleUiColor(colors.onSurfaceVariant) else colors.onSurfaceVariant
    val focusedBackground = if (showMedia) cycleUiColor(darkenCycleSurface(HigherSurface)).copy(alpha = LocalFocusedCardOpacity.current / 100f)
        else if (light) cycleUiColor(HigherSurface) else HigherSurface
    val focusedText = if (showMedia) cycleUiColor(colors.onSurface) else colors.onSurface
    Surface(
        onClick = { connection.control(id, scope, context) },
        modifier = modifier.fillMaxWidth().onFocusChanged { rowFocused = it.hasFocus },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(if (showMedia) 12.dp else 8.dp)),
        border = ClickableSurfaceDefaults.border(border = border, focusedBorder = focusBorder),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = container,
            contentColor = if (ready || showMedia && LocalUiColorCycle.current != null) secondary else secondary.copy(alpha = 0.5f),
            focusedContainerColor = focusedBackground,
            focusedContentColor = focusedText,
        ),
    ) {
        Box(
            Modifier.padding(horizontal = ControlRowInset, vertical = MediaPanelVerticalPadding),
            contentAlignment = Alignment.CenterStart,
        ) {
            val entity = connection.entities[id]
            if (showMedia) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    headings.forEach { CardHeading(it, color = secondary) }
                    MediaPlayerReading(id, entity, name, connection.session, compactMedia, Modifier.weight(1f))
                    footer.forEach { CardHeading(it, color = secondary) }
                }
            } else {
                SensorReading(id, entity, name, textColor = LocalContentColor.current)
            }
        }
    }
}

/**
 * A select or input select: a sensor row with its option, and a mark that it opens a menu. OK
 * opens the menu of its options, on the current one, and the one chosen is set; greyed out until
 * connected.
 */
@Composable
private fun SelectRow(connection: HaConnection, id: String, name: String?, modifier: Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val entity = connection.entities[id]
    val options = entity?.attributes?.optJSONArray("options")?.let { list -> (0 until list.length()).map { list.optString(it) } }.orEmpty()
    val ready = connection.session != null
    var menuOpen by remember { mutableStateOf(false) }
    // Back on the row once the menu closes
    val row = remember { FocusRequester() }
    var refocus by remember { mutableStateOf(false) }
    LaunchedEffect(refocus) {
        if (!refocus) return@LaunchedEffect
        withFrameNanos { }
        runCatching { row.requestFocus() }
        refocus = false
    }
    Surface(
        onClick = { if (options.isNotEmpty()) menuOpen = true },
        modifier = modifier.focusRequester(row).fillMaxWidth(),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        border = ClickableSurfaceDefaults.border(focusedBorder = DashboardFocusBorder),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = if (ready) colors.onSurfaceVariant else colors.onSurfaceVariant.copy(alpha = 0.5f),
            focusedContainerColor = HigherSurface,
            focusedContentColor = colors.onSurface,
        ),
    ) {
        Row(
            modifier = Modifier.padding(start = ControlRowInset, end = ControlRowInset - 4.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val cue = haStateCue(id.substringBefore('.'), entity?.deviceClass, entity?.state)
            MdiIcon(cue?.icon ?: entity?.icon ?: "format-list-bulleted", color = LocalContentColor.current, fallback = "format-list-bulleted")
            Text(
                name ?: entity?.name ?: id,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (cue?.iconOnly != true) {
                Text(
                    entity?.reading ?: "—",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.End,
                    modifier = Modifier.weight(1f),
                )
            }
            MdiIcon("mdi:menu-down", color = LocalContentColor.current)
        }
        if (menuOpen) {
            ContextMenu(
                title = name ?: entity?.name ?: id,
                actions = options.map { option ->
                    MenuAction(if (option == entity?.state) "✓  $option" else option) {
                        connection.select(id, option, scope, context)
                    }
                },
                onDismiss = {
                    menuOpen = false
                    refocus = true
                },
                placement = MenuPlacement.Below,
                initialIndex = options.indexOf(entity?.state).coerceAtLeast(0),
            )
        }
    }
}

private val ControlRowInset = 8.dp

/**
 * A small switch: filled in [color] with a [knob] on the right when [on], an outline with the knob
 * on the left when off. The knob is the row's background, so it stands out on the fill: light on a
 * selected row, whose text is dark.
 */
@Composable
internal fun SwitchMark(on: Boolean, color: Color, activeColor: Color = SwitchOn, activeKnob: Color = SwitchKnob) {
    Box(
        modifier = Modifier
            .size(width = 36.dp, height = 20.dp)
            .then(if (on) Modifier.background(activeColor, CircleShape) else Modifier.border(2.dp, color.copy(alpha = 0.6f), CircleShape))
            .padding(3.dp),
        contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .size(14.dp)
                .background(if (on) activeKnob else color.copy(alpha = 0.6f), CircleShape),
        )
    }
}

/** A scene, script or button, as a button the width of its card; greyed out until connected, and while one runs */
@Composable
internal fun ActionButton(connection: HaConnection, id: String, name: String?, raised: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val entity = connection.entities[id]
    val domainIcon = defaultHaIcon(id.substringBefore('.'), null, "")
    val ready = connection.session != null && connection.runningAction == null
    val running = connection.runningAction == id
    Surface(
        onClick = { connection.runAction(id, scope, context) },
        modifier = modifier.fillMaxWidth().semantics { if (running) stateDescription = "Running" },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        border = ClickableSurfaceDefaults.border(focusedBorder = DashboardFocusBorder),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (raised) HigherSurface else RaisedSurface,
            contentColor = if (ready) colors.onSurface else colors.onSurface.copy(alpha = 0.5f),
            focusedContainerColor = HigherSurface,
            focusedContentColor = colors.onSurface,
        ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = ControlRowInset, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val icon = if (running) "progress-clock" else entity?.icon ?: domainIcon
            MdiIcon(icon, fallback = domainIcon, color = LocalContentColor.current)
            Text(
                name ?: entity?.name ?: id,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
