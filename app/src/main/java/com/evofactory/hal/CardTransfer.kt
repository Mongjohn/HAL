package com.evofactory.hal

import org.json.JSONArray
import org.json.JSONObject

/** A portable card, validated with the same codec as Apply; never writes preferences. */
internal fun normalizeCardTransfer(json: JSONObject): JSONObject {
    require(json.optString("format") == "hal-card" && (json.opt("version") as? Number)?.toDouble() == 1.0) {
        "Paste a version 1 HAL card copied from Card settings."
    }
    val card = json.getJSONObject("card")
    require((card.get("h") as? Number)?.toDouble()?.let { it in 1.0..15.0 && it % 1 == 0.0 } == true) {
        "Card height must be between 1 and 15 rows."
    }
    val layout = dashboardLayoutFromJson(JSONObject()
        .put("pages", JSONArray().put(JSONObject().put("title", "Card transfer").put("columns", 24)
            .put("cards", JSONArray().put(card))))
        .put("names", json.optJSONObject("names") ?: JSONObject())
        .put("aliases", json.optJSONObject("aliases") ?: JSONObject()))
    val ids = layout.entityIds.toSet()
    val normalized = layout.copy(names = layout.names.filterKeys { it in ids }, aliases = layout.aliases.filterKeys { it in ids }).toJson()
    return JSONObject().put("format", "hal-card").put("version", 1)
        .put("card", normalized.getJSONArray("pages").getJSONObject(0).getJSONArray("cards").getJSONObject(0))
        .put("names", normalized.getJSONObject("names")).put("aliases", normalized.getJSONObject("aliases"))
}
