package com.evofactory.hal

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CardTransferTest {
    private fun transfer() = JSONObject("""{
      "format":"hal-card","version":1,
      "card":{"id":"original","title":"Entré æøå", "x":2,"y":3,"w":2,"h":4,
        "entities":["light.entry","graph:history","sensor.humidity"], "focusOnHome":true,
        "subtitles":{"0":"Étage", "3":"Fin"}, "halfWidthItems":[0],
        "gauges":{"sensor.humidity":{"min":0,"max":100,"needle":true,"levels":[{"from":60,"color":-65536}]}},
        "graphs":{"graph:history":{"entities":[{"id":"sensor.temp","name":"Température"}],"hours":24,"fitY":true}},
        "visibility":{"condition":"state","entity":"switch.enabled","state":["on"]},
        "itemVisibility":{"0":{"keepSpace":true,"rule":{"condition":"state","entity":"binary_sensor.door","state":["off"]}}}},
      "names":{"light.entry":"Entry", "sensor.temp":"Temperature", "switch.enabled":"Enabled", "sensor.unrelated":"Private"},
      "aliases":{"light.entry":"Entrélys", "sensor.unrelated":"Unrelated override"},
      "password":"must not travel"
    }""")

    @Test fun transferRetainsCardSettingsAndOnlyReferencedNamesWithoutCredentials() {
        val result = normalizeCardTransfer(transfer())
        val card = result.getJSONObject("card")
        assertEquals("Entré æøå", card.getString("title"))
        assertEquals(2, card.getInt("w"))
        assertTrue(card.getBoolean("focusOnHome"))
        assertEquals("Étage", card.getJSONObject("subtitles").getString("0"))
        assertEquals(0, card.getJSONArray("halfWidthItems").getInt(0))
        assertTrue(card.getJSONObject("gauges").getJSONObject("sensor.humidity").getBoolean("needle"))
        assertTrue(card.getJSONObject("itemVisibility").getJSONObject("0").getBoolean("keepSpace"))
        assertEquals("sensor.temp", card.getJSONObject("graphs").getJSONObject("graph:history")
            .getJSONArray("entities").getJSONObject(0).getString("id"))
        assertEquals("Entrélys", result.getJSONObject("aliases").getString("light.entry"))
        assertTrue(result.getJSONObject("names").has("switch.enabled"))
        assertFalse(result.getJSONObject("names").has("sensor.unrelated"))
        assertFalse(result.getJSONObject("aliases").has("sensor.unrelated"))
        assertFalse(result.has("password"))
        assertEquals(result.toString(), normalizeCardTransfer(result).toString())
    }

    @Test fun importedComparisonEntityNamesTravelWithTheRule() {
        val source = transfer()
        source.getJSONObject("card").put("visibility", JSONObject("""{"condition":"state","entity":"sensor.a","state":["sensor.b"],"homeAssistantComparison":true}"""))
        source.getJSONObject("names").put("sensor.b", "Comparison")
        val result = normalizeCardTransfer(source)
        assertTrue(result.getJSONObject("card").getJSONObject("visibility").getBoolean("homeAssistantComparison"))
        assertEquals("Comparison", result.getJSONObject("names").getString("sensor.b"))
    }

    @Test fun appsTransferPreservesOrderRulesAndColumns() {
        val source = transfer()
        val card = source.getJSONObject("card")
        card.put("entities", JSONArray()).put("apps", JSONArray(listOf("dock:all_apps", "com.netflix.ninja"))).put("appsPerRow", 3)
        card.remove("halfWidthItems")
        card.put("itemVisibility", JSONObject("""{"com.netflix.ninja":{"keepSpace":true,"rule":{"condition":"state","entity":"switch.enabled","state":["on"]}}}"""))
        val result = normalizeCardTransfer(source).getJSONObject("card")
        assertEquals("dock:all_apps", result.getJSONArray("apps").getString(0))
        assertEquals(3, result.getInt("appsPerRow"))
        assertTrue(result.getJSONObject("itemVisibility").has("com.netflix.ninja"))
    }

    @Test fun invalidVersionsGeometryAndUnsupportedRulesAreRejected() {
        for (version in listOf(2, 1.5, "1")) {
            assertThrows(IllegalArgumentException::class.java) { normalizeCardTransfer(transfer().put("version", version)) }
        }
        for ((field, value) in listOf("h" to 16, "w" to 25, "x" to -1, "h" to 1.5)) {
            val source = transfer().also { it.getJSONObject("card").put(field, value) }
            assertThrows(IllegalArgumentException::class.java) { normalizeCardTransfer(source) }
        }
        val unsupported = transfer().also { it.getJSONObject("card").put("visibility", JSONObject().put("condition", "template")) }
        assertThrows(IllegalArgumentException::class.java) { normalizeCardTransfer(unsupported) }
    }
}
