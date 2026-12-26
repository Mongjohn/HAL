package com.evofactory.hal

import org.json.JSONArray
import org.json.JSONObject

internal data class TransferSection(val key: String, val title: String, val sensitive: Boolean = false)
internal val transferSections = listOf(
    TransferSection("backgroundVideos", "Background videos, playlists and playback", true),
    TransferSection("appearance", "Appearance and card opacity"), TransferSection("weather", "Weather forecasts"),
    TransferSection("artwork", "Artwork slideshow and sources"), TransferSection("cameraOptions", "Camera display and screensaver"),
    TransferSection("apps", "App visibility and ordering"), TransferSection("launcher", "Launcher and remote"),
    TransferSection("maintenance", "Maintenance and diagnostics"), TransferSection("entityDisplay", "Home Assistant display preferences"),
    TransferSection("dashboardOptions", "Selected Home view for global media"), TransferSection("network", "Network tools"),
)
private val videoTransferKeys = setOf("videos", "playlists", "shuffle", "switchSeconds", "dashboardDim", "screensaverDim")
private val appearanceVideoKeys = mapOf("focusedOpacity" to "focusedCardOpacity", "unfocusedOpacity" to "unfocusedCardOpacity",
    "popupOpacity" to "popupCardOpacity", "popupColumns" to "popupCardColumns")

private fun JSONObject.project(keys: Set<String>) = JSONObject().also { out -> keys.filter(::has).forEach { out.put(it, get(it)) } }
private fun JSONObject.overlay(other: JSONObject) = apply { other.keys().forEach { put(it, other.get(it)) } }
private fun JSONObject.strings(key: String, limit: Int = 250, length: Int = 4096): List<String> {
    val values = getJSONArray(key); require(values.length() <= limit) { "Too many $key entries." }
    return List(values.length()) { index ->
        requireNotNull(values.opt(index) as? String).also { require(it.length <= length && '\n' !in it && '\r' !in it) }
    }.also { require(it.distinct().size == it.size) { "Duplicate $key entries." } }
}
private fun JSONObject.boolean(key: String) = requireNotNull(opt(key) as? Boolean) { "Invalid $key value." }
private fun JSONObject.transferInteger(key: String, range: IntRange): Int {
    val value = (opt(key) as? Number)?.toDouble()
    require(value != null && value.isFinite() && value % 1 == 0.0 && value >= range.first && value <= range.last) { "Invalid $key value." }
    return value.toInt()
}
private fun JSONObject.text(key: String, limit: Int = 160) = requireNotNull(opt(key) as? String).also {
    require(it.length <= limit && '\n' !in it && '\r' !in it) { "Invalid $key value." }
}

/** Whitelisted patches: absence means preserve, including fields omitted within a section. */
internal fun validateTransferSection(key: String, source: JSONObject): JSONObject {
    val booleans = when (key) {
        "appearance" -> setOf("cycleColors"); "artwork" -> setOf("enabled", "useLocal")
        "cameraOptions" -> setOf("showHome", "gridLive", "minimizeStreams", "showProgress")
        "apps" -> setOf("showAllAppsTile"); "launcher" -> setOf("catchHomeKey", "reopenAfterHome")
        "maintenance" -> setOf("showMemory"); "entityDisplay" -> setOf("bottomRow", "sectionColumns", "homeColumns")
        else -> emptySet()
    }
    val integers = when (key) {
        "appearance" -> mapOf("baseOpacity" to 0..100, "focusedOpacity" to 0..100, "unfocusedOpacity" to 0..100,
            "popupOpacity" to 0..100, "popupColumns" to 1..2)
        "cameraOptions" -> mapOf("seconds" to 1..86400); "maintenance" -> mapOf("logHours" to LOG_HOURS_MIN..LOG_HOURS_MAX)
        "dashboardOptions" -> mapOf("screensaverHomeView" to 0..999); else -> emptyMap()
    }
    val arrays = when (key) { "artwork" -> setOf("services"); "cameraOptions" -> setOf("hidden")
        "apps" -> setOf("order", "hidden", "hiddenWatchNext"); else -> emptySet() }
    val texts = when (key) { "appearance" -> setOf("theme", "collapse"); "weather" -> setOf("dashboard", "screensaver", "card")
        "artwork" -> setOf("region"); "cameraOptions" -> setOf("selected"); "network" -> setOf("pingHost")
        "entityDisplay" -> setOf("dashboard", "homeDashboard"); else -> emptySet() }
    require(transferSections.any { it.key == key }) { "Unknown transfer section." }
    if (key == "backgroundVideos") {
        val patch = source.project(videoTransferKeys)
        if (patch.has("playlists") && !patch.has("videos")) {
            videoPlaylistsFromJson(patch.getJSONArray("playlists"))
            videoBackgroundSettingsFromJson(VideoBackgroundSettings().toJson().overlay(patch.project(videoTransferKeys - "playlists")))
        } else videoBackgroundSettingsFromJson(VideoBackgroundSettings().toJson().overlay(patch))
        return patch
    }
    val nested = if (key == "entityDisplay") setOf("layout", "homeLayout") else emptySet()
    val result = source.project(booleans + integers.keys + arrays + texts + nested)
    booleans.filter(result::has).forEach { result.boolean(it) }
    integers.filterKeys(result::has).forEach { (name, range) ->
        if (!(key == "appearance" && name.endsWith("Opacity") && result.isNull(name))) result.transferInteger(name, range)
    }
    arrays.filter(result::has).forEach { result.strings(it) }
    texts.filter(result::has).forEach { name ->
        if (!(key == "entityDisplay" && result.isNull(name))) result.text(name, if (key == "network") 4096 else 160)
    }
    if (result.has("theme")) require(LauncherTheme.entries.any { it.name == result.getString("theme") })
    if (result.has("collapse")) require(AppsCardCollapse.entries.any { it.name == result.getString("collapse") })
    if (key == "weather") result.keys().forEach { name -> require(ForecastDisplay.entries.any { it.value == result.getString(name) }) }
    if (key == "artwork") {
        if (result.has("region")) require(result.getString("region").isBlank() || artworkRegion(result.getString("region")) != null)
        if (result.has("services")) require(result.strings("services").all { name -> streamingServices.any { it.name == name } })
    }
    if (key == "cameraOptions" && result.has("seconds")) require(result.getInt("seconds") in SCREENSAVER_SECONDS)
    nested.filter(result::has).forEach { name ->
        val layout = result.getJSONObject(name)
        layout.keys().forEach { field -> require(field in setOf("grouping", "alphabetical", "twoPerRow")) }
        if (layout.has("grouping")) require(HaCardGrouping.entries.any { it.name == layout.text("grouping") })
        listOf("alphabetical", "twoPerRow").filter(layout::has).forEach { layout.boolean(it) }
    }
    return result
}

internal fun settingsOptionsForExport(prefs: LauncherPrefs): Map<String, JSONObject> {
    val video = prefs.videoBackgrounds; val artwork = prefs.artworkSettings; val display = prefs.haDisplay
    fun layout(value: HaCardLayout) = JSONObject().put("grouping", value.grouping.name)
        .put("alphabetical", value.alphabetical).put("twoPerRow", value.twoPerRow)
    return linkedMapOf(
        "backgroundVideos" to video.toJson().project(videoTransferKeys),
        "appearance" to JSONObject().put("theme", prefs.appearanceTheme.name).put("collapse", prefs.appsCardCollapse.name)
            .put("baseOpacity", prefs.dashboardCardOpacity ?: JSONObject.NULL).put("cycleColors", prefs.cycleUiColors).also { out ->
                val json = video.toJson(); appearanceVideoKeys.forEach { (name, field) -> out.put(name, json.get(field)) }
            },
        "weather" to JSONObject().put("dashboard", video.dashboardForecast.value).put("screensaver", video.screensaverForecast.value).put("card", video.cardForecast.value),
        "artwork" to JSONObject().put("enabled", artwork.enabled).put("useLocal", artwork.useLocal).put("region", artwork.region).put("services", JSONArray(artwork.services.toList())),
        "cameraOptions" to JSONObject().put("selected", prefs.selectedCamera).put("hidden", JSONArray(prefs.screensaverHiddenCameras))
            .put("showHome", prefs.showHomeCamera).put("gridLive", prefs.cameraGridLive).put("minimizeStreams", prefs.minimizeVideoStreams)
            .put("seconds", prefs.screensaverSeconds).put("showProgress", prefs.screensaverShowProgress),
        "apps" to JSONObject().put("order", JSONArray(prefs.order)).put("hidden", JSONArray(prefs.hidden))
            .put("showAllAppsTile", prefs.showAllAppsTile).put("hiddenWatchNext", JSONArray(prefs.hiddenWatchNext)),
        "launcher" to JSONObject().put("catchHomeKey", prefs.catchHomeKey).put("reopenAfterHome", prefs.reopenAfterHome),
        "maintenance" to JSONObject().put("logHours", prefs.logHoursKept).put("showMemory", prefs.showFreeMemory),
        "entityDisplay" to JSONObject().put("dashboard", display.dashboard ?: JSONObject.NULL).put("homeDashboard", display.homeDashboard ?: JSONObject.NULL)
            .put("bottomRow", display.bottomRow).put("sectionColumns", display.sectionColumns).put("homeColumns", display.homeColumns)
            .put("layout", layout(display.layout)).put("homeLayout", layout(display.homeLayout)),
        "dashboardOptions" to JSONObject().put("screensaverHomeView", prefs.screensaverHomeView),
        "network" to JSONObject().put("pingHost", prefs.pingHost),
    )
}

/** Validate against destination state before any import write, then persist only supplied settings. */
internal fun settingsOptionsImportPlan(prefs: LauncherPrefs, file: SettingsFile, cameras: List<Camera>, cameraIds: Map<String, String>): Map<String, Any?> {
    val source = file.options.mapValues { (key, value) -> validateTransferSection(key, value) }
    val values = linkedMapOf<String, Any?>()
    val currentVideo = prefs.videoBackgrounds; val video = currentVideo.toJson()
    source["backgroundVideos"]?.let(video::overlay)
    source["appearance"]?.let { appearance ->
        mapOf("theme" to "appearance_theme", "collapse" to "apps_card_collapse", "baseOpacity" to "dashboard_card_opacity", "cycleColors" to "cycle_ui_colors")
            .forEach { (field, pref) -> if (appearance.has(field)) values[pref] = appearance.get(field).takeUnless { it == JSONObject.NULL } }
        appearanceVideoKeys.forEach { (field, target) -> if (appearance.has(field)) video.put(target, appearance.get(field)) }
    }
    source["weather"]?.let { weather -> weather.keys().forEach { video.put(it + "Forecast", weather.get(it)) } }
    val nextVideo = videoBackgroundSettingsFromJson(video)
    if (nextVideo != currentVideo) {
        require(currentVideo.revision < Long.MAX_VALUE) { "Video settings revision limit reached." }
        values["video_backgrounds"] = nextVideo.copy(revision = currentVideo.revision + 1).toJson().toString()
    }
    source["artwork"]?.let { artwork ->
        val old = prefs.artworkSettings
        val region = if (artwork.has("region")) artworkRegion(artwork.getString("region")).orEmpty() else old.region
        val services = if (artwork.has("services")) artwork.strings("services").toSet() else old.services
        val local = if (artwork.has("useLocal")) artwork.getBoolean("useLocal") else old.useLocal
        require(region.isBlank() && (services.isEmpty() || local) || artworkRegion(region) != null) { "Invalid artwork country." }
        mapOf("enabled" to "media_artwork", "useLocal" to "local_artwork").forEach { (field, pref) -> if (artwork.has(field)) values[pref] = artwork.getBoolean(field) }
        if (artwork.has("region")) values["artwork_region"] = region
        if (artwork.has("services")) values["artwork_services"] = services
    }
    source["cameraOptions"]?.let { options ->
        val known = cameras.map { it.id }.toSet()
        fun mapped(id: String) = cameraIds[id] ?: id.takeIf { it in known }
        if (options.has("selected")) {
            val id = options.getString("selected")
            if (id.isEmpty()) values["camera_selected"] = "" else mapped(id)?.let { values["camera_selected"] = it }
        }
        if (options.has("hidden")) values["screensaver_hidden_cameras"] = options.strings("hidden").mapNotNull(::mapped).distinct().joinToString("\n")
        mapOf("showHome" to "show_home_camera", "gridLive" to "camera_grid_live", "minimizeStreams" to "minimize_streams", "seconds" to "screensaver_seconds", "showProgress" to "screensaver_show_progress")
            .forEach { (field, pref) -> if (options.has(field)) values[pref] = options.get(field) }
    }
    source["apps"]?.let { apps ->
        mapOf("order" to "order", "hidden" to "hidden_list", "hiddenWatchNext" to "hidden_watching").forEach { (field, pref) ->
            if (apps.has(field)) values[pref] = apps.strings(field).joinToString("\n")
        }
        if (apps.has("hidden")) values["hidden"] = null
        if (apps.has("showAllAppsTile")) values["show_all_apps_tile"] = apps.getBoolean("showAllAppsTile")
    }
    source["launcher"]?.let { launcher ->
        val catching = if (launcher.has("catchHomeKey")) launcher.getBoolean("catchHomeKey") else prefs.catchHomeKey
        val reopening = if (launcher.has("reopenAfterHome")) launcher.getBoolean("reopenAfterHome") else prefs.reopenAfterHome
        require(!(catching || reopening) || prefs.homeOverrideAccepted || file.launcherConsent) { "Accept the Home helper explanation before importing Launcher settings." }
        if (launcher.length() > 0) {
            if (catching || reopening) values["home_override_accepted"] = true
            values["replace_home_auto_off"] = false
        }
        mapOf("catchHomeKey" to "catch_home_key", "reopenAfterHome" to "reopen_after_home").forEach { (field, pref) -> if (launcher.has(field)) values[pref] = launcher.getBoolean(field) }
    }
    source["maintenance"]?.let { section ->
        if (section.has("logHours")) values["log_hours_kept"] = section.getInt("logHours")
        if (section.has("showMemory")) values["show_free_memory"] = section.getBoolean("showMemory")
    }
    source["entityDisplay"]?.let { display ->
        mapOf("dashboard" to "ha_dashboard", "homeDashboard" to "ha_home_dashboard", "bottomRow" to "ha_bottom_row",
            "sectionColumns" to "ha_section_columns", "homeColumns" to "ha_home_columns").forEach { (field, pref) ->
            if (display.has(field)) values[pref] = display.get(field).takeUnless { it == JSONObject.NULL }
        }
        mapOf("layout" to "ha_layout", "homeLayout" to "ha_home_layout").forEach { (field, prefix) -> display.optJSONObject(field)?.let { layout ->
            mapOf("grouping" to "grouping", "alphabetical" to "alphabetical", "twoPerRow" to "two_per_row").forEach { (name, suffix) -> if (layout.has(name)) values["${prefix}_$suffix"] = layout.get(name) }
        } }
    }
    source["dashboardOptions"]?.let { if (it.has("screensaverHomeView")) values["screensaver_home_view"] = it.getInt("screensaverHomeView") }
    source["network"]?.let { if (it.has("pingHost")) values["ping_host"] = it.getString("pingHost") }
    return values
}
