package com.evofactory.hal

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private const val DashboardMaxRows = 360
private const val DashboardMaxColumns = 24
private const val DashboardMaxScreenColumns = 6
internal const val DashboardScreenRows = 15

data class DashboardCard(
    val card: SensorCard,
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val twoPerRow: Boolean = false,
    val apps: List<String>? = null,
    val appsPerRow: Int = 4,
    val focusOnHome: Boolean = false,
    val halfWidthItems: Set<Int>? = null,
    // Entity positions for sensor cards, app IDs for the Apps card.
    val itemVisibility: Map<String, ItemVisibility> = emptyMap(),
    val rooms: List<DashboardRoom>? = null,
)

data class DashboardPage(
    val title: String,
    val columns: Int,
    val cards: List<DashboardCard>,
    val columnsPerScreen: Int? = null,
) {
    val visibleColumns get() = columnsPerScreen ?: minOf(columns, DashboardMaxScreenColumns)
}

data class DashboardLayout(
    val pages: List<DashboardPage>,
    val names: Map<String, String> = emptyMap(),
    val bottomRow: Boolean = false,
    val aliases: Map<String, String> = emptyMap(),
    val appsConfigured: Boolean = false,
) {
    val hasHomeFocus get() = pages.any { page -> page.cards.any { it.focusOnHome } }
    val entityIds get() = HaDashboard(
        pages.map { DashboardView(it.title, it.cards.map(DashboardCard::card)) }, names, emptyList(),
    ).entityIds.plus(pages.flatMap { page ->
        page.cards.flatMap { card -> card.itemVisibility.values.flatMap { it.rule.entityIds() } }
    }).distinct()

    fun toJson() = JSONObject()
        .put("bottomRow", bottomRow)
        .put("names", JSONObject(names))
        .put("aliases", JSONObject(aliases))
        .put("appsConfigured", appsConfigured)
        .put("pages", JSONArray(pages.map { page ->
            JSONObject().put("title", page.title).put("columns", page.columns)
                .put("columnsPerScreen", page.columnsPerScreen)
                .put("cards", JSONArray(page.cards.map { item ->
                    val card = item.card
                    JSONObject().put("id", card.key).put("title", card.title)
                        .put("x", item.x).put("y", item.y).put("w", item.width).put("h", item.height)
                        .put("apps", item.apps?.let { JSONArray(it) }).put("appsPerRow", item.appsPerRow)
                        .put("rooms", item.rooms?.let { rooms -> JSONArray(rooms.map { room ->
                            JSONObject().put("name", room.name).put("icon", room.icon).put("entities", JSONArray(room.entities))
                                .put("header", room.header.takeUnless { it == RoomHeaderSettings() }?.let { header ->
                                    JSONObject().put("mode", header.mode.value).put("entities", JSONArray(header.entities))
                                        .put("fields", JSONArray(header.fields.toList()))
                                })
                        }) })
                        .put("focusOnHome", item.focusOnHome).put("twoPerRow", item.twoPerRow).put("entities", JSONArray(card.ids))
                        .put("halfWidthItems", item.halfWidthItems?.let { JSONArray(it.toList()) })
                        .put("visibility", card.visibility?.toJson())
                        .put("itemVisibility", item.itemVisibility.takeIf { it.isNotEmpty() }?.let { rules ->
                            JSONObject(rules.mapValues { it.value.toJson() })
                        })
                        .put("subtitles", JSONObject(card.subtitles.mapKeys { it.key.toString() }))
                        .put("gauges", JSONObject(card.gauges.mapValues { (_, gauge) ->
                            JSONObject().put("min", gauge.min).put("max", gauge.max).put("needle", gauge.needle)
                                .put("levels", JSONArray(gauge.levels.map { level ->
                                    JSONObject().put("from", level.from).put("color", level.color.toArgb())
                                }))
                        }))
                        .put("graphs", JSONObject(card.graphs.mapValues { (_, graph) ->
                            JSONObject().put("hours", graph.hours).put("minY", graph.minY)
                                .put("maxY", graph.maxY).put("fitY", graph.fitY)
                                .put("entities", JSONArray(graph.entities.map { entity ->
                                    JSONObject().put("id", entity.id).put("name", entity.name)
                                        .put("color", entity.color?.toArgb())
                                }))
                        }))
                }))
        }))
}

data class DashboardLayouts(val assistant: DashboardLayout? = null, val home: DashboardLayout? = null) {
    fun surface(name: String): DashboardLayout? = when (name) {
        "home" -> home
        "assistant" -> assistant
        else -> throw IllegalArgumentException("Unknown surface")
    }

    /** Apply and restore share normalization and the unique Home-focus constraint. */
    fun withSurface(name: String, layout: DashboardLayout): DashboardLayouts = when (name) {
        "home" -> copy(home = layout.copy(bottomRow = false, appsConfigured = true),
            assistant = assistant?.let { if (layout.hasHomeFocus) it.withoutHomeFocus() else it })
        "assistant" -> copy(assistant = layout,
            home = home?.let { if (layout.hasHomeFocus) it.withoutHomeFocus() else it })
        else -> throw IllegalArgumentException("Unknown surface")
    }

    fun visibleHomeFocusSurface(entities: Map<String, HaEntity>): String? =
        listOf("assistant", "home").firstOrNull { name ->
            surface(name)?.pages.orEmpty().any { page ->
                page.cards.any { it.focusOnHome && it.card.visibility.isVisible(entities) }
            }
        }

    init {
        require(assistant?.pages.orEmpty().none { page -> page.cards.any { it.apps != null } })
        require(home?.pages.orEmpty().sumOf { page -> page.cards.count { it.apps != null } } <= 1)
        require(listOfNotNull(assistant, home).sumOf { layout ->
            layout.pages.sumOf { page -> page.cards.count { it.focusOnHome } }
        } <= 1)
    }
    fun toJson() = JSONObject().put("version", 1)
        .put("assistant", assistant?.toJson()).put("home", home?.toJson())

    companion object {
        fun fromJson(json: JSONObject): DashboardLayouts {
            require(json.getInt("version") == 1)
            return DashboardLayouts(
                json.optJSONObject("assistant")?.let(::dashboardLayoutFromJson),
                json.optJSONObject("home")?.let(::dashboardLayoutFromJson),
            )
        }
    }
}

private fun JSONObject.entries() = keys().asSequence().toList()
private fun JSONObject.text(key: String, max: Int = 160) = getString(key).also { require(it.length <= max) }
private fun JSONObject.number(key: String, range: IntRange): Int {
    val value = get(key) as? Number ?: throw IllegalArgumentException(key)
    return value.toInt().also { require(it in range && value.toDouble() == it.toDouble()) }
}
private fun <T> JSONArray.items(max: Int, read: JSONArray.(Int) -> T): List<T> {
    require(length() <= max)
    return List(length()) { read(it) }
}

internal fun dashboardLayoutFromJson(json: JSONObject): DashboardLayout {
    val pages = json.getJSONArray("pages").items(64) { index ->
        val page = getJSONObject(index)
        val columns = page.number("columns", 1..DashboardMaxColumns)
        val columnsPerScreen = if (page.isNull("columnsPerScreen")) null else
            page.number("columnsPerScreen", 1..minOf(columns, DashboardMaxScreenColumns))
        val cards = page.getJSONArray("cards").items(150) { cardIndex ->
            val item = getJSONObject(cardIndex)
            val x = item.number("x", 0 until columns)
            val y = item.number("y", 0 until DashboardMaxRows)
            val width = item.number("w", 1..(columns - x))
            val height = item.number("h", 1..minOf(30, DashboardMaxRows - y))
            val ids = item.getJSONArray("entities").items(250) { getString(it).also { id -> require(id.length in 1..255) } }
            val subtitles = item.optJSONObject("subtitles") ?: JSONObject()
            val gauges = item.optJSONObject("gauges") ?: JSONObject()
            val graphs = item.optJSONObject("graphs") ?: JSONObject()
            val apps = item.optJSONArray("apps")?.items(250) { textId(it) }?.distinct()
            val rooms = if (item.isNull("rooms")) null else item.getJSONArray("rooms").items(24) {
                val room = getJSONObject(it)
                val roomIds = room.getJSONArray("entities").items(12) { textId(it).also { id -> require(isRoomEntity(id)) } }
                    .also { require(it.distinct().size == it.size) }
                val header = if (room.isNull("header")) RoomHeaderSettings() else {
                    val settings = room.getJSONObject("header")
                    val mode = RoomHeaderMode.entries.firstOrNull { it.value == settings.optString("mode", "auto") }
                        ?: throw IllegalArgumentException("Unknown room header mode")
                    val selected = if (settings.isNull("entities")) emptyList() else settings.getJSONArray("entities").items(4) {
                        textId(it).also { id -> require(id in roomIds && isRoomHeaderEntity(id)) }
                    }.also { require(it.distinct().size == it.size) }
                    val fields = if (settings.isNull("fields")) RoomHeaderFields else settings.getJSONArray("fields").items(4) {
                        getString(it).also { field -> require(field in RoomHeaderFields) }
                    }.also { require(it.distinct().size == it.size) }.toSet()
                    RoomHeaderSettings(mode, selected, fields)
                }
                DashboardRoom(room.text("name").trim().also { require(it.isNotBlank()) },
                    room.text("icon").also { require(it in RoomIcons) }, roomIds, header)
            }
            if (rooms != null) {
                require(apps == null && gauges.length() == 0 && graphs.length() == 0 && subtitles.length() == 0)
                require(ids == rooms.flatMap { it.entities }.distinct()) { "Rooms entities do not match card contents" }
            }
            val visibility = item.optJSONObject("itemVisibility") ?: JSONObject()
            val itemKeys = apps ?: ids.indices.map(Int::toString)
            DashboardCard(
                SensorCard(
                    item.text("id", 255).also { require(it.isNotBlank()) }, item.optString("title").trim().also { require(it.length <= 160) }, ids,
                    subtitles.entries().mapNotNull { key ->
                        val index = key.toIntOrNull()?.takeIf { it in 0..ids.size } ?: return@mapNotNull null
                        subtitles.text(key).trim().takeIf { it.isNotEmpty() }?.let { index to it }
                    }.toMap(),
                    ids.filter(gauges::has).associateWith { id ->
                        val gauge = gauges.getJSONObject(id)
                        val min = gauge.getDouble("min")
                        val max = gauge.getDouble("max")
                        require(min.isFinite() && max.isFinite() && max > min)
                        HaGauge(min, max, gauge.optBoolean("needle"), gauge.getJSONArray("levels").items(100) {
                            getJSONObject(it).let { level -> GaugeLevel(level.getDouble("from"), Color(level.getInt("color"))) }
                        })
                    },
                    ids.filter(::isGraphKey).associateWith { id ->
                        val graph = graphs.getJSONObject(id)
                        HaGraph(graph.getJSONArray("entities").items(50) {
                            getJSONObject(it).let { entity ->
                                GraphEntity(entity.text("id", 255), entity.optString("name").ifEmpty { null },
                                    if (entity.has("color")) Color(entity.getInt("color")) else null)
                            }
                        }, graph.getDouble("hours").also { require(it in 0.01..8760.0) },
                            graph.optDouble("minY").takeIf(Double::isFinite),
                            graph.optDouble("maxY").takeIf(Double::isFinite), graph.optBoolean("fitY"))
                    },
                    item.takeUnless { it.isNull("visibility") }?.getJSONObject("visibility")?.let { parseCardVisibility(it) },
                ), x, y, width, height.coerceAtMost(DashboardScreenRows), item.optBoolean("twoPerRow"),
                apps = apps,
                rooms = rooms,
                appsPerRow = if (item.has("appsPerRow")) item.number("appsPerRow", 1..8) else 4,
                focusOnHome = item.optBoolean("focusOnHome"),
                halfWidthItems = item.optJSONArray("halfWidthItems")?.items(250) {
                    getInt(it).also { index -> require(index in ids.indices) }
                }?.toSet(),
                itemVisibility = itemKeys.filter(visibility::has).associateWith { key ->
                    val setting = visibility.getJSONObject(key)
                    ItemVisibility(parseCardVisibility(setting.getJSONObject("rule")), setting.optBoolean("keepSpace"))
                },
            )
        }
        require(cards.map { it.card.key }.distinct().size == cards.size)
        val occupied = mutableSetOf<Int>()
        for (card in cards) for (y in card.y until card.y + card.height) for (x in card.x until card.x + card.width) {
            require(occupied.add(y * columns + x)) { "Cards overlap" }
        }
        DashboardPage(page.text("title"), columns, cards, columnsPerScreen)
    }
    require(pages.isNotEmpty())
    require(pages.flatMap { it.cards }.let { cards -> cards.map { it.card.key }.distinct().size == cards.size })
    fun readNames(key: String): Map<String, String> {
        val names = json.optJSONObject(key) ?: return emptyMap()
        require(names.length() <= 10000)
        return names.entries().associateWith { names.text(it, 255) }
    }
    return DashboardLayout(pages, readNames("names"), json.optBoolean("bottomRow"), readNames("aliases"), json.optBoolean("appsConfigured"))
}

internal fun seedDashboardLayout(
    board: HaDashboard?,
    selection: List<SensorCard>,
    columns: Int,
    twoPerRow: Boolean,
    bottomRow: Boolean = false,
): DashboardLayout {
    val views = board?.views?.ifEmpty { null } ?: listOf(DashboardView("Overview", selection))
    val pages = views.flatMap { view ->
        val groups = view.cards.chunked(minOf(150, (DashboardMaxRows / DashboardScreenRows) * columns))
        groups.ifEmpty { listOf(emptyList()) }.mapIndexed { index, cards ->
            val nextRow = IntArray(columns)
            val title = if (index == 0) view.title.take(160) else view.title.take(150) + " (" + (index + 1) + ")"
            DashboardPage(title, columns, cards.map { card ->
                val x = nextRow.indices.minBy { nextRow[it] }
                val y = nextRow[x]
                val mediaRows = if (card.isMediaOnly) card.ids.size * 3 else 0
                val height = (1 + card.entityRows(twoPerRow).size + card.subtitles.size +
                    card.graphs.size * 3 + card.ids.count(::isHaWeather) * 4 +
                    mediaRows).coerceIn(2, DashboardScreenRows)
                nextRow[x] += height
                DashboardCard(
                    SensorCard(UUID.randomUUID().toString(), card.title.take(160), card.ids, card.subtitles, card.gauges, card.graphs, card.visibility),
                    x, y, 1, height, twoPerRow,
                )
            })
        }
    }
    return DashboardLayout(pages, board?.names.orEmpty(), bottomRow)
}

private fun JSONArray.textId(index: Int) = getString(index).also { require(it.length in 1..255) }

internal fun DashboardLayout.withoutHomeFocus() = copy(pages = pages.map { page ->
    page.copy(cards = page.cards.map { if (it.focusOnHome) it.copy(focusOnHome = false) else it })
})

/** Fold a retired Assistant surface into Home without moving existing Home cards. */
internal fun DashboardLayouts.retireAssistant(baseHome: DashboardLayout): DashboardLayouts {
    val old = assistant ?: return copy(home = baseHome)
    require(baseHome.pages.size + old.pages.size <= 64) { "Combined dashboard layouts can have at most 64 Home views." }
    val names = old.names + baseHome.names
    val aliases = old.aliases + baseHome.aliases
    require(names.size <= 10000 && aliases.size <= 10000) { "Combined dashboard names exceed the supported limit." }
    val keys = baseHome.pages.flatMap { it.cards }.map { it.card.key }.toMutableSet()
    val pages = old.pages.map { page ->
        page.copy(title = "Imported · ${page.title}".take(160), cards = page.cards.map { item ->
            val card = item.card
            var key = card.key
            var suffix = 0
            while (!keys.add(key)) key = "assistant-${suffix++}-${card.key.take(230)}"
            item.copy(card = if (key == card.key) card else SensorCard(key, card.title, card.ids, card.subtitles,
                card.gauges, card.graphs, card.visibility), focusOnHome = item.focusOnHome && !baseHome.hasHomeFocus)
        })
    }
    return DashboardLayouts(home = baseHome.copy(pages = baseHome.pages + pages,
        names = names, aliases = aliases))
}

internal fun DashboardLayout.migrateAppsCard(appKeys: List<String>): DashboardLayout =
    if (appsConfigured) this else withAppsCard(appKeys)

internal fun DashboardLayout.replaceApps(appKeys: List<String>): DashboardLayout = withAppsCard(appKeys).let { layout ->
    val apps = appKeys.take(250)
    layout.copy(pages = layout.pages.map { page ->
        page.copy(cards = page.cards.map { card ->
            if (card.apps == null) card else card.copy(apps = apps, itemVisibility = card.itemVisibility.filterKeys { it in apps })
        })
    })
}

private fun DashboardLayout.withAppsCard(appKeys: List<String>): DashboardLayout {
    if (pages.any { page -> page.cards.any { it.apps != null } }) return copy(appsConfigured = true)
    val first = pages.first()
    val height = 4
    val card = DashboardCard(SensorCard(UUID.randomUUID().toString(), "Apps", emptyList()),
        0, 0, first.visibleColumns, height, apps = appKeys.take(250))
    val shifted = first.cards.map { it.copy(y = it.y + height) }
    return copy(appsConfigured = true, pages = if (shifted.size < 150 && shifted.all { it.y + it.height <= DashboardMaxRows }) {
        listOf(first.copy(cards = listOf(card) + shifted)) + pages.drop(1)
    } else {
        val available = pages.indexOfFirst { page ->
            page.cards.size < 150 && (page.cards.maxOfOrNull { it.y + it.height } ?: 0) + height <= DashboardMaxRows
        }
        when {
            available >= 0 -> pages.mapIndexed { index, page ->
                if (index != available) page else page.copy(cards = page.cards + card.copy(
                    width = page.visibleColumns, y = page.cards.maxOfOrNull { it.y + it.height } ?: 0,
                ))
            }
            pages.size < 64 -> listOf(first.copy(title = "Apps", cards = listOf(card))) + pages
            else -> pages
        }
    })
}
