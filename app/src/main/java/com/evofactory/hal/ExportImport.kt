package com.evofactory.hal

import org.json.JSONArray
import org.json.JSONObject

private const val FILE_FORMAT = "hal-settings"

/** A Home Assistant entity, with its name for showing in the list when importing */
internal data class NamedEntity(val id: String, val name: String)
internal data class UploadedArtworkFile(val id: String, val name: String)

/** What can be exported or imported. The login, if any, comes with its username. */
internal data class SettingsFile(
    val cameras: List<Camera> = emptyList(),
    val login: HaServer? = null,
    val username: String = "",
    val sensors: List<NamedEntity> = emptyList(),
    val actions: List<NamedEntity> = emptyList(),
    // The order of the sensors and actions together on the Assistant tab, and the actions also in
    // the top bar. Null in files from earlier versions: the sensors, then the actions, of which the
    // first ones were the top bar's.
    val order: List<String>? = null,
    val topBar: List<String>? = null,
    val frigate: FrigateServer? = null,
    // Older files stored app selection separately, before the Home Apps card.
    val appTiles: List<NamedEntity> = emptyList(),
    val dashboards: DashboardLayouts? = null,
    val options: Map<String, JSONObject> = emptyMap(),
    // Parsed files retain presence separately from empty/default values.
    val present: Set<String>? = null,
    val launcherConsent: Boolean = false,
    val uploadedArtwork: List<UploadedArtworkFile>? = null,
) {
    fun contains(section: String): Boolean = section in (present ?: buildSet {
        if (cameras.isNotEmpty()) add("cameras")
        if (login != null) add("homeAssistantLogin")
        if (sensors.isNotEmpty()) add("sensors")
        if (actions.isNotEmpty()) add("actions")
        if (order != null) add("order")
        if (topBar != null) add("topBar")
        if (frigate != null) add("frigate")
        if (appTiles.isNotEmpty()) add("appTiles")
        if (dashboards != null) add("dashboards")
        addAll(options.keys)
        if (uploadedArtwork != null) add("uploadedArtwork")
    })

    val hasEntitySelection get() = listOf("sensors", "actions", "order", "topBar").any(::contains)

    /** Keep the settings selected in the browser. */
    fun only(keys: Set<String>) = copy(
        cameras = cameras.filter { "camera:${it.id}" in keys },
        login = login?.takeIf { LOGIN_KEY in keys },
        sensors = sensors.filter { "sensor:${it.id}" in keys },
        actions = actions.filter { "action:${it.id}" in keys },
        order = order?.takeIf { keys.any { key -> key.startsWith("sensor:") || key.startsWith("action:") } }
            ?.filter { "sensor:$it" in keys || "action:$it" in keys },
        topBar = topBar?.takeIf { keys.any { key -> key.startsWith("action:") } }?.filter { "action:$it" in keys },
        frigate = frigate?.takeIf { FRIGATE_KEY in keys },
        dashboards = dashboards?.takeIf { DASHBOARDS_KEY in keys },
        appTiles = appTiles.takeIf { APP_TILES_KEY in keys }.orEmpty(),
        options = options.filterKeys { it in keys },
        uploadedArtwork = uploadedArtwork?.takeIf { "uploadedArtwork" in keys },
        present = buildSet {
            if (keys.any { it.startsWith("camera:") }) add("cameras")
            if (LOGIN_KEY in keys) add("homeAssistantLogin")
            if (keys.any { it.startsWith("sensor:") }) add("sensors")
            if (keys.any { it.startsWith("action:") }) add("actions")
            if (this@SettingsFile.contains("order") && keys.any { it.startsWith("sensor:") || it.startsWith("action:") }) add("order")
            if (this@SettingsFile.contains("topBar") && keys.any { it.startsWith("action:") }) add("topBar")
            if (FRIGATE_KEY in keys) add("frigate")
            if (DASHBOARDS_KEY in keys) add("dashboards")
            if (APP_TILES_KEY in keys) add("appTiles")
            addAll(options.keys.filter { it in keys })
            if ("uploadedArtwork" in keys) add("uploadedArtwork")
        },
    )

    fun toJson(): JSONObject = JSONObject()
        .put("format", FILE_FORMAT)
        .put("version", 1)
        .apply { if (contains("cameras")) put("cameras", JSONArray(camerasToJson(cameras))) }
        .apply {
            login?.let {
                put(
                    "homeAssistantLogin",
                    JSONObject().put("url", it.url).put("token", it.token).put("refreshToken", it.refreshToken).put("username", username),
                )
            }
        }
        .apply {
            if (contains("sensors")) put("sensors", entitiesToJson(sensors))
            if (contains("actions")) put("actions", entitiesToJson(actions))
        }
        .apply {
            dashboards?.let { put("dashboards", it.toJson()) }
            order?.let { put("order", JSONArray(it)) }
            topBar?.let { put("topBar", JSONArray(it)) }
            frigate?.let {
                put(
                    "frigate",
                    JSONObject().put("url", it.url).put("username", it.username).put("password", it.password).put("certPin", it.certPin),
                )
            }
        }
        .apply {
            if (contains("appTiles")) put("appTiles", entitiesToJson(appTiles))
            options.forEach { (key, value) -> put(key, value) }
            uploadedArtwork?.let { put("uploadedArtwork", JSONArray(it.map { image -> JSONObject().put("id", image.id).put("name", image.name) })) }
        }
}

private const val DASHBOARDS_KEY = "dashboards"
private const val LOGIN_KEY = "login"
private const val FRIGATE_KEY = "frigate"
private const val APP_TILES_KEY = "appTiles"

private fun entitiesToJson(entities: List<NamedEntity>) =
    JSONArray(entities.map { JSONObject().put("id", it.id).put("name", it.name) })

private fun entitiesFromJson(array: JSONArray?) = List(array?.length() ?: 0) { i ->
    array!!.getJSONObject(i).let { NamedEntity(it.getString("id"), it.optString("name", it.getString("id"))) }
}

/** Null if this isn't a settings file */
internal fun settingsFromJson(root: JSONObject): SettingsFile? = runCatching {
    if (root.optString("format") != FILE_FORMAT || root.optInt("version") != 1) return null
    val arrays = setOf("cameras", "sensors", "actions", "order", "topBar", "appTiles", "uploadedArtwork")
    require(arrays.all { !root.has(it) || root.optJSONArray(it) != null })
    require(listOf("homeAssistantLogin", "frigate").all { !root.has(it) || root.optJSONObject(it) != null })
    val dashboards = root.optJSONObject("dashboards")
    if (root.has("dashboards") && dashboards == null) return null
    if (dashboards != null && listOf("home", "assistant").any { dashboards.has(it) && dashboards.optJSONObject(it) == null }) {
        return null
    }
    val login = root.optJSONObject("homeAssistantLogin")
    val frigate = root.optJSONObject("frigate")
    SettingsFile(
        cameras = root.optJSONArray("cameras")?.let { camerasFromJson(it.toString()) }.orEmpty(),
        login = login?.let { HaServer(it.getString("url"), it.optString("token"), it.optString("refreshToken")) },
        username = login?.optString("username").orEmpty(),
        sensors = entitiesFromJson(root.optJSONArray("sensors")),
        actions = entitiesFromJson(root.optJSONArray("actions")),
        order = root.optJSONArray("order")?.let { array -> List(array.length()) { array.getString(it) } },
        topBar = root.optJSONArray("topBar")?.let { array -> List(array.length()) { array.getString(it) } },
        frigate = frigate?.let { FrigateServer(it.getString("url"), it.optString("username"), it.optString("password"), it.optString("certPin")) },
        dashboards = dashboards?.let { DashboardLayouts.fromJson(it) },
        appTiles = entitiesFromJson(root.optJSONArray("appTiles")),
        options = transferSections.mapNotNull { section ->
            if (!root.has(section.key)) null else section.key to validateTransferSection(section.key, root.getJSONObject(section.key))
        }.toMap(),
        present = root.keys().asSequence().toSet(),
        uploadedArtwork = root.optJSONArray("uploadedArtwork")?.let { images ->
            require(images.length() <= ARTWORK_LIMIT)
            List(images.length()) { index -> images.getJSONObject(index).let {
                val id = it.getString("id"); require(validUploadedArtworkId(id))
                UploadedArtworkFile(id, it.getString("name").also { name -> require(name.length in 1..160 && '\n' !in name && '\r' !in name) })
            } }.also { require(it.map { image -> image.id }.distinct().size == it.size) }
        },
    )
}.getOrNull()

/** Browser selection metadata deliberately excludes passwords, tokens and camera URLs. */
internal fun settingsChoices(file: SettingsFile): JSONArray {
    fun item(key: String, title: String, sensitive: Boolean = false) =
        JSONObject().put("key", key).put("title", title).put("sensitive", sensitive)
    val groups = listOf(
        "Cameras" to file.cameras.map { item("camera:${it.id}", it.name, true) },
        "Home Assistant login" to listOfNotNull(file.login?.let { item(LOGIN_KEY, "Home Assistant login", true) }),
        "HAL dashboards" to listOfNotNull(file.dashboards?.takeIf { it.home != null || it.assistant != null }?.let { item(DASHBOARDS_KEY, "Dashboard layouts") }),
        "Home Assistant sensors" to file.sensors.map { item("sensor:${it.id}", it.name) },
        "Home Assistant actions" to file.actions.map { item("action:${it.id}", it.name) },
        "Frigate login" to listOfNotNull(file.frigate?.let { item(FRIGATE_KEY, "Frigate login", true) }),
        "App tiles" to listOfNotNull(file.appTiles.takeIf { it.isNotEmpty() }?.let { item(APP_TILES_KEY, "App selection and order") }),
        "Uploaded files" to listOfNotNull(file.uploadedArtwork?.takeIf { it.isNotEmpty() }?.let {
            item("uploadedArtwork", "Uploaded slideshow images (${it.size})").put("optional", true)
                .put("note", "optional HAL archive; images merge with existing uploads")
        }),
        "HAL settings" to transferSections.filter { it.key in file.options }.map { section ->
            item(section.key, section.title, section.sensitive).apply {
                if (section.key == "backgroundVideos") put("note", "saved video URLs may contain private access tokens")
                if (section.key == "launcher") put("note", "can change Home-button behavior; Android permissions stay on this TV")
            }
        },
    )
    return JSONArray(groups.filter { it.second.isNotEmpty() }.map { (title, items) ->
        JSONObject().put("title", title).put("items", JSONArray(items))
    })
}

internal fun SettingsFile.importedHaChoice(current: List<String>, topBar: List<String>): Pair<List<String>, List<String>>? {
    if (!hasEntitySelection) return null
    val fileActions = actions.map { it.id }
    val merged = (current + (order ?: (sensors.map { it.id } + fileActions))).distinct()
    val mergedTop = (topBar + (this.topBar ?: fileActions.take(MAX_HA_ACTIONS))).distinct().filter(::isHaAction).take(MAX_HA_ACTIONS)
    return (merged to mergedTop).takeUnless { merged == current && mergedTop == topBar }
}

internal fun SettingsFile.importedHomeLayout(current: DashboardLayout): DashboardLayout? {
    val incoming = dashboards?.let { value -> when {
        value.assistant == null -> value.home
        value.home == null -> value.assistant.copy(appsConfigured = false)
        else -> value.retireAssistant(value.home).home
    } }
    return incoming ?: appTiles.takeIf { it.isNotEmpty() }?.let { current.replaceApps(it.map { app -> app.id }.distinct()) }
}

internal fun selectedSettings(file: SettingsFile, keys: JSONArray): SettingsFile {
    val choices = settingsChoices(file)
    val allowed = (0 until choices.length()).flatMap { index ->
        val items = choices.getJSONObject(index).getJSONArray("items")
        (0 until items.length()).map { items.getJSONObject(it).getString("key") }
    }.toSet()
    require(keys.length() in 1..allowed.size) { "Choose at least one setting." }
    val selected = (0 until keys.length()).map { keys.getString(it) }.toSet()
    require(selected.all { it in allowed }) { "The settings selection changed. Reload it and try again." }
    return file.only(selected)
}
