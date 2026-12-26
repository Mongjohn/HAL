package com.evofactory.hal

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

class RoomsCardTest {
    @Test fun compositeSourcesReleaseTheirTilesAndReservedSlotsOnlyInTheirOwnRoom() {
        val saved = dashboardLayoutFromJson(layout())
        val card = saved.pages.first().cards.first()
        val room = card.rooms!!.first().copy(header = RoomHeaderSettings(RoomHeaderMode.Composite, listOf("sensor.air", "climate.living")))
        // sensor.air is rule-hidden with keepSpace=true: header-only sources reserve no tile.
        assertEquals(listOf("light.living"), roomDashboardPages(card, room, emptyMap()).flatten().map { it.id })
        val live = mapOf("binary_sensor.home" to HaEntity("binary_sensor.home", "on", JSONObject()))
        assertEquals(listOf("light.living"), roomDashboardPages(card, room, live).flatten().map { it.id })
        assertTrue(roomDashboardPages(card, card.rooms!![1], emptyMap()).flatten().any { it.id == "sensor.air" })
        assertEquals(3, roomDashboardPages(card, room.copy(header = room.header.copy(mode = RoomHeaderMode.Selected)), live).flatten().size)
        assertTrue(roomDashboardPages(card, room.copy(header = room.header.copy(fields = emptySet())), live).flatten().any { it.id == "climate.living" })
        val all = room.copy(header = RoomHeaderSettings(RoomHeaderMode.Composite, room.entities))
        assertEquals(listOf(emptyList<RoomDashboardSlot>()), roomDashboardPages(card, all, live))
    }

    @Test fun compositeClimateShowsOnlySelectedValuesOnSeparateLines() {
        val climate = HaEntity("climate.room", "heat", JSONObject().put("current_temperature", 21.3).put("temperature", 22)
            .put("temperature_unit", "°C").put("current_humidity", 45).put("hvac_action", "heating"))
        assertEquals(RoomHeaderReading("21.3°C", "Heating\nTarget 22°C\n45% humidity"), roomCompositeHeaderReading(climate.id, climate, RoomHeaderFields))
        assertEquals(RoomHeaderReading("", "Target 22°C\n45% humidity"), roomCompositeHeaderReading(climate.id, climate, setOf("target", "humidity")))
        assertEquals(RoomHeaderReading("21.3°C", ""), roomCompositeHeaderReading(climate.id, climate, setOf("current")))
        assertEquals(RoomHeaderReading("", "Unavailable"), roomCompositeHeaderReading(climate.id, null, setOf("target")))
    }
    @Test fun roomFocusChangesBeforeAnimationAndMissingTargetsWaitOnlyForPlacement() = runBlocking {
        val animation = CompletableDeferred<Unit>()
        var focused = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            roomFocusThenScroll({ focused = true; true }, { fail("Attached room should not jump") }, { animation.await() })
        }
        assertTrue(focused)
        assertFalse(job.isCompleted)
        animation.complete(Unit); job.join()
        var placed = false
        var calls = 0
        roomFocusThenScroll({ calls++; placed }, { placed = true }, { fail("Unattached room should not animate before focus") })
        assertEquals(2, calls)
        assertTrue(placed)
    }

    @Test fun compositeHeaderWorksWithoutAnyClimateAndPreservesOrderedLiveSensorReadings() {
        val source = layout()
        val roomJson = source.getJSONArray("pages").getJSONObject(0).getJSONArray("cards").getJSONObject(0).getJSONArray("rooms").getJSONObject(0)
        roomJson.put("header", JSONObject("""{"mode":"composite","entities":["sensor.air","light.living"]}"""))
        val saved = dashboardLayoutFromJson(source)
        val card = saved.pages.first().cards.first()
        val room = card.rooms!!.first()
        val live = mapOf("binary_sensor.home" to HaEntity("binary_sensor.home", "on", JSONObject()),
            "sensor.air" to HaEntity("sensor.air", "420", JSONObject().put("unit_of_measurement", "ppm")))
        assertEquals(listOf("sensor.air", "light.living"), roomHeaderEntityIds(card, room, live))
        assertEquals("420 ppm", roomEntityHeaderReading("sensor.air", live["sensor.air"], room.header.fields).current)
        assertEquals(RoomHeaderReading("—", "Unavailable"), roomEntityHeaderReading("light.living", null, room.header.fields))
        assertEquals(room.header, dashboardLayoutFromJson(saved.toJson()).pages.first().cards.first().rooms!!.first().header)
        val transfer = normalizeCardTransfer(JSONObject().put("format", "hal-card").put("version", 1)
            .put("card", saved.toJson().getJSONArray("pages").getJSONObject(0).getJSONArray("cards").getJSONObject(0)))
        assertEquals("composite", transfer.getJSONObject("card").getJSONArray("rooms").getJSONObject(0).getJSONObject("header").getString("mode"))
        assertEquals(listOf("light.living"), roomHeaderEntityIds(card, room, emptyMap()))
    }
    @Test fun railFadeOnlySoftensClippedEdgesWithoutTouchingFocusedRooms() {
        assertFalse(roomEdgeShouldFade(false, 0, 24, null, null))
        assertTrue(roomEdgeShouldFade(true, 0, 24, null, null))
        assertTrue(roomEdgeShouldFade(true, 0, 24, 100, 400))
        assertFalse(roomEdgeShouldFade(true, 0, 24, -10, 300))
        assertFalse(roomEdgeShouldFade(true, 0, 24, 20, 320))
        assertTrue(roomEdgeShouldFade(true, 0, 24, 24, 324))
        assertTrue(roomEdgeShouldFade(true, 876, 900, 500, 800))
        assertFalse(roomEdgeShouldFade(true, 876, 900, 850, 950))
    }

    @Test fun roomRailCentersEvenFullyVisibleRoomsAndClampsAtBothEnds() {
        // With three-ish rooms visible, room 1 is already centered at the left edge.
        fun position(index: Int, viewport: Int = 940) = roomCenteredScroll(index, 10, 300, 16, viewport, 4, 4)
        assertEquals(0, position(0))
        assertEquals(0, position(1))
        assertEquals(316, position(2))
        assertEquals(948, position(4))
        assertEquals(2212, position(8))
        assertEquals(2212, position(9))
        for (index in 2..7) {
            val centerOnScreen = 4 + index * 316 + 150 - position(index)
            assertEquals(470, centerOnScreen)
        }
        assertEquals(1018, position(4, viewport = 800))
        assertEquals(952, roomCenteredScroll(4, 10, 300, 16, 940, 8, 12))
        assertEquals(0, roomCenteredScroll(0, 1, 300, 16, 940, 4, 4))
        assertEquals(0, roomCenteredScroll(1, 2, 300, 16, 940, 4, 4))
        assertEquals(0, roomCenteredScroll(0, 0, 300, 16, 940, 4, 4))
    }

    @Test fun dashboardPagesKeepSavedOrderAndReservedSlotsWithoutScrollingOrTruncation() {
        val ids = (1..12).map { "sensor.reading$it" }
        val room = DashboardRoom("Room", "home-outline", ids)
        val item = DashboardCard(SensorCard("rooms", "Rooms", ids), 0, 0, 1, 3, rooms = listOf(room))
        val pages = roomDashboardPages(item, room, emptyMap())
        assertEquals(3, pages.size)
        assertEquals(ids, pages.flatten().map { it.id })
        val rule = parseCardVisibility(JSONObject("""{"condition":"state","entity":"binary_sensor.home","state":["on"]}"""))
        val conditional = item.copy(itemVisibility = mapOf("0" to ItemVisibility(rule, true), "1" to ItemVisibility(rule, false)))
        val slots = roomDashboardPages(conditional, room, emptyMap()).flatten()
        assertEquals(ids.first(), slots.first().id)
        assertTrue(slots.first().hidden)
        assertFalse(slots.any { it.id == ids[1] })
        assertEquals(11, slots.size)
        assertEquals(12, roomDashboardPages(conditional, room, mapOf("binary_sensor.home" to HaEntity("binary_sensor.home", "on", JSONObject()))).flatten().size)
    }

    @Test fun dashboardFocusFollowsTilesAndOnlyHorizontalEdgesLeaveRoom() {
        val nodes = listOf(RoomFocusNode("header", -1, 0, 4), RoomFocusNode("light", 0, 0), RoomFocusNode("sensor", 0, 2),
            RoomFocusNode("climate", 2, 0), RoomFocusNode("lock", 2, 2), RoomFocusNode("minus", 3, 0, 1), RoomFocusNode("plus", 3, 1, 1),
            RoomFocusNode("previous-page", 4, 0), RoomFocusNode("next-page", 4, 2))
        assertEquals("sensor", roomFocusNeighbor(nodes, "light", RoomDirection.Right))
        assertEquals("light", roomFocusNeighbor(nodes, "sensor", RoomDirection.Left))
        assertEquals("climate", roomFocusNeighbor(nodes, "light", RoomDirection.Down))
        assertEquals("header", roomFocusNeighbor(nodes, "light", RoomDirection.Up))
        assertEquals("plus", roomFocusNeighbor(nodes, "minus", RoomDirection.Right))
        assertEquals("climate", roomFocusNeighbor(nodes, "plus", RoomDirection.Up))
        assertNull(roomFocusNeighbor(nodes, "sensor", RoomDirection.Right))
        assertNull(roomFocusNeighbor(nodes, "header", RoomDirection.Left))
        assertEquals("lock", roomFocusNeighbor(nodes.filterNot { it.key == "climate" }, "light", RoomDirection.Down))
    }

    @Test fun climateHeaderShowsCurrentTargetActionHumidityAndSafeMissingValues() {
        val entity = HaEntity("climate.room", "heat", JSONObject().put("current_temperature", 21.3).put("temperature", 22)
            .put("temperature_unit", "°C").put("current_humidity", 45).put("hvac_action", "heating"))
        assertEquals("21.3°C", roomClimateHeader(entity).current)
        assertEquals("Heating · Target 22°C · 45% humidity", roomClimateHeader(entity).detail)
        val unavailable = HaEntity(entity.id, "unavailable", entity.attributes)
        assertEquals(RoomHeaderReading("—", "Unavailable"), roomClimateHeader(unavailable))
        val range = HaEntity(entity.id, "heat_cool", JSONObject().put("target_temp_low", 19).put("target_temp_high", 23))
        assertEquals("Heat cool · Target 19°–23°", roomClimateHeader(range).detail)
        assertEquals("—", roomClimateHeader(range).current)
        assertEquals(RoomHeaderReading("—", "Unavailable"), roomClimateHeader(null))
        assertEquals(RoomHeaderReading("", "Target 22°C"), roomClimateHeader(entity, setOf("target")))
        assertEquals(RoomHeaderReading("21.3°C", "45% humidity"), roomClimateHeader(entity, setOf("current", "humidity")))
    }

    @Test fun headerSettingsRoundTripAndRespectHiddenReadings() {
        val source = layout()
        val roomJson = source.getJSONArray("pages").getJSONObject(0).getJSONArray("cards").getJSONObject(0).getJSONArray("rooms").getJSONObject(0)
        roomJson.put("header", JSONObject("""{"mode":"selected","entities":["sensor.air","climate.living"],"fields":["current","target"]}"""))
        val saved = dashboardLayoutFromJson(source)
        val card = saved.pages.first().cards.first()
        val room = card.rooms!!.first()
        assertEquals(room.header, dashboardLayoutFromJson(saved.toJson()).pages.first().cards.first().rooms!!.first().header)
        assertEquals(listOf("climate.living"), roomHeaderEntityIds(card, room, emptyMap()))
        val live = mapOf("binary_sensor.home" to HaEntity("binary_sensor.home", "on", JSONObject()))
        assertEquals(listOf("sensor.air", "climate.living"), roomHeaderEntityIds(card, room, live))
        assertTrue(roomHeaderEntityIds(card, room.copy(header = RoomHeaderSettings(RoomHeaderMode.None)), live).isEmpty())
        assertEquals(listOf("climate.living"), roomHeaderEntityIds(card, room.copy(header = RoomHeaderSettings()), live))
        val defaults = dashboardLayoutFromJson(layout()).toJson().getJSONArray("pages").getJSONObject(0).getJSONArray("cards").getJSONObject(0).getJSONArray("rooms")
        assertFalse(defaults.getJSONObject(0).has("header"))
        val envelope = normalizeCardTransfer(JSONObject().put("format", "hal-card").put("version", 1)
            .put("card", saved.toJson().getJSONArray("pages").getJSONObject(0).getJSONArray("cards").getJSONObject(0)))
        assertEquals("selected", envelope.getJSONObject("card").getJSONArray("rooms").getJSONObject(0).getJSONObject("header").getString("mode"))
        for (invalid in listOf("""{"mode":"bad"}""", """{"fields":["bad"]}""", """{"fields":["current","current"]}""",
            """{"entities":["sensor.absent"]}""", """{"entities":["scene.evening"]}""", """{"entities":["sensor.air","sensor.air"]}""")) {
            roomJson.put("header", JSONObject(invalid))
            assertThrows(IllegalArgumentException::class.java) { dashboardLayoutFromJson(source) }
        }
    }

    @Test fun fadeProtectsDestinationDuringMotionAndActualRoomWhenSettled() {
        assertEquals(2, roomFadeFocusIndex(2, 1, true))
        assertEquals(1, roomFadeFocusIndex(2, 1, false))
        assertEquals(1, roomFadeFocusIndex(-1, 1, true))
        // Departing source crosses the edge during motion; destination stays clear in the middle.
        assertTrue(roomEdgeShouldFade(true, 0, 24, 310, 610))
        assertFalse(roomEdgeShouldFade(true, 0, 24, -120, 180))
    }

    private fun layout() = JSONObject("""{"pages":[{"title":"Home","columns":3,"cards":[{
      "id":"rooms","title":"Our home","x":0,"y":0,"w":2,"h":3,
      "entities":["light.living","sensor.air","climate.living","lock.front","scene.evening"],
      "rooms":[{"name":"Séjour æøå","icon":"sofa-outline","entities":["light.living","sensor.air","climate.living"]},
               {"name":"Entry","icon":"door-open","entities":["lock.front","scene.evening","sensor.air"]}],
      "itemVisibility":{"1":{"keepSpace":true,"rule":{"condition":"state","entity":"binary_sensor.home","state":["on"]}}}
    }]}],"names":{"sensor.air":"Air quality","binary_sensor.home":"At home"}}""")

    @Test fun curatedRoomsRoundTripWithSharedNamesRulesAndTransfer() {
        val saved = dashboardLayoutFromJson(layout())
        val roundtrip = dashboardLayoutFromJson(saved.toJson())
        assertEquals(saved.pages.first().cards.first().rooms, roundtrip.pages.first().cards.first().rooms)
        assertEquals("Séjour æøå", roundtrip.pages.first().cards.first().rooms!!.first().name)
        assertTrue("binary_sensor.home" in roundtrip.entityIds)
        val transfer = normalizeCardTransfer(JSONObject().put("format", "hal-card").put("version", 1)
            .put("card", saved.toJson().getJSONArray("pages").getJSONObject(0).getJSONArray("cards").getJSONObject(0))
            .put("names", saved.toJson().getJSONObject("names")))
        assertEquals(2, transfer.getJSONObject("card").getJSONArray("rooms").length())
        assertEquals("Air quality", transfer.getJSONObject("names").getString("sensor.air"))
    }

    @Test fun oldCardsRemainOrdinaryAndMalformedOrOversizedRoomsAreRejected() {
        val ordinary = layout()
        ordinary.getJSONArray("pages").getJSONObject(0).getJSONArray("cards").getJSONObject(0).remove("rooms")
        assertNull(dashboardLayoutFromJson(ordinary).pages.first().cards.first().rooms)
        for (invalid in listOf("icon", "domain", "membership", "apps", "roomLimit", "entityLimit")) {
            val source = layout()
            val card = source.getJSONArray("pages").getJSONObject(0).getJSONArray("cards").getJSONObject(0)
            val rooms = card.getJSONArray("rooms")
            when (invalid) {
                "icon" -> rooms.getJSONObject(0).put("icon", "arbitrary-icon")
                "domain" -> rooms.getJSONObject(0).getJSONArray("entities").put(0, "camera.living")
                "membership" -> card.getJSONArray("entities").put("sensor.extra")
                "apps" -> card.put("apps", org.json.JSONArray())
                "roomLimit" -> repeat(24) { rooms.put(rooms.getJSONObject(0)) }
                "entityLimit" -> repeat(13) { rooms.getJSONObject(0).getJSONArray("entities").put("sensor.value$it") }
            }
            assertThrows(invalid, IllegalArgumentException::class.java) { dashboardLayoutFromJson(source) }
        }
    }

    @Test fun roomRulesRespondToLiveChangesIncludingRuleOnlyEntities() {
        val item = dashboardLayoutFromJson(layout()).pages.first().cards.first()
        val room = item.rooms!!.first()
        val live = mutableMapOf<String, HaEntity>()
        assertFalse("sensor.air" in roomVisibleIds(item, room, live))
        live["binary_sensor.home"] = HaEntity("binary_sensor.home", "on", JSONObject())
        assertTrue("sensor.air" in roomVisibleIds(item, room, live))
        live["binary_sensor.home"] = HaEntity("binary_sensor.home", "off", JSONObject())
        assertFalse("sensor.air" in roomVisibleIds(item, room, live))
    }

    @Test fun climateTargetsRespectCapabilitiesStepsBoundsAndUnavailableStates() {
        fun climate(state: String = "heat", features: Int = 1, step: Double = 0.5) = HaEntity("climate.room", state,
            JSONObject().put("supported_features", features).put("temperature", 21.0).put("min_temp", 18.0)
                .put("max_temp", 21.5).put("target_temp_step", step))
        assertEquals(21.5, roomClimateTarget(climate(), 1)!!, 0.0)
        assertEquals(20.5, roomClimateTarget(climate(), -1)!!, 0.0)
        assertEquals(21.5, roomClimateTarget(climate(step = 4.0), 1)!!, 0.0)
        for (state in listOf("unknown", "unavailable", "heat_cool", "", "unsupported")) assertNull(roomClimateTarget(climate(state), 1))
        assertNull(roomClimateTarget(climate().also { it.attributes.put("temperature", 21.5) }, 1))
        assertNull(roomClimateTarget(climate().also { it.attributes.put("temperature", 90.0) }, 1))
        assertNull(roomClimateTarget(climate(features = 0), 1))
        assertNull(roomClimateTarget(climate(step = -1.0), 1))
        assertNull(roomClimateTarget(HaEntity("climate.room", "heat", JSONObject().put("supported_features", 1)), 1))
        assertNull(roomClimateTarget(null, 1))
    }
}
