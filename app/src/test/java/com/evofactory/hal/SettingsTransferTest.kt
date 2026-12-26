package com.evofactory.hal

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SettingsTransferTest {
    private val values = mutableMapOf<String, Any?>()
    private val prefs = LauncherPrefs(preferences(values))
    private fun parse(json: JSONObject) = requireNotNull(settingsFromJson(json))
    private fun envelope() = JSONObject().put("format", "hal-settings").put("version", 1)
    private fun apply(file: SettingsFile, cameras: List<Camera> = emptyList(), ids: Map<String, String> = emptyMap()) =
        prefs.applyImportedSettings(settingsOptionsImportPlan(prefs, file, cameras, ids))
    private fun home() = seedDashboardLayout(null, emptyList(), 3, false)
    private fun library() = VideoBackgroundSettings(revision = 92,
        videos = listOf(BackgroundVideo("v", "Été æøå", "https://example.org/a.mp4?token=private-link", true, true, true)),
        playlists = listOf(VideoPlaylist("p", "Evening", listOf("v"), true)), shuffle = true, switchSeconds = 120,
        dashboardDim = 43, screensaverDim = 61, focusedCardOpacity = 90, unfocusedCardOpacity = 10,
        popupCardOpacity = 80, popupCardColumns = 2, dashboardForecast = ForecastDisplay.Both,
        screensaverForecast = ForecastDisplay.Hourly, cardForecast = ForecastDisplay.Daily)

    @Test fun allSettingsRoundTripWithVideoPlaylistsNamesAndSeparateAppearanceWeather() {
        prefs.videoBackgrounds = library(); prefs.appearanceTheme = LauncherTheme.Calm; prefs.dashboardCardOpacity = 30
        prefs.appsCardCollapse = AppsCardCollapse.Down; prefs.cycleUiColors = true
        prefs.artworkSettings = ArtworkSettings(true, "DK", setOf("Netflix"), true)
        prefs.saveDockLayout(listOf("app.one", ALL_APPS_TILE_KEY), listOf("app.hidden")); prefs.showAllAppsTile = false
        prefs.hiddenWatchNext = listOf("content://example/watch/3"); prefs.pingHost = "example.org"
        prefs.logHoursKept = 24; prefs.showFreeMemory = true; prefs.screensaverHomeView = 2
        val original = settingsOptionsForExport(prefs)
        val file = SettingsFile(options = original)
        val json = file.toJson()
        assertFalse(json.getJSONObject("backgroundVideos").has("revision"))
        assertFalse(json.getJSONObject("backgroundVideos").has("focusedCardOpacity"))
        assertFalse(json.getJSONObject("backgroundVideos").has("dashboardForecast"))
        val restored = parse(JSONObject(json.toString()))
        values.clear(); apply(restored)
        val exported = settingsOptionsForExport(prefs)
        for (section in transferSections) assertEquals(section.key, original.getValue(section.key).toString(), exported.getValue(section.key).toString())
        assertEquals(1L, prefs.videoBackgrounds.revision)
        assertEquals("https://example.org/a.mp4?token=private-link", prefs.videoBackgrounds.videos.single().url)
    }

    @Test fun videoOnlySelectionOmitsEveryOtherSectionAndPreservesDestinationPreferences() {
        val saved = SettingsFile(options = mapOf("backgroundVideos" to settingsOptionsForExport(prefs).getValue("backgroundVideos")),
            sensors = listOf(NamedEntity("sensor.a", "A")), actions = listOf(NamedEntity("scene.a", "Action")),
            order = listOf("sensor.a", "scene.a"), topBar = listOf("scene.a"), dashboards = DashboardLayouts(home = home()))
        val file = parse(selectedSettings(saved, JSONArray().put("backgroundVideos")).toJson())
        assertFalse(file.hasEntitySelection)
        assertNull(file.importedHomeLayout(home()))
        assertNull(file.importedHaChoice(listOf("sensor.old"), listOf("script.old")))
        assertEquals(setOf("format", "version", "backgroundVideos"), file.toJson().keys().asSequence().toSet())
        prefs.videoBackgrounds = library().copy(revision = 8); prefs.appearanceTheme = LauncherTheme.GlassDark
        prefs.dashboardCardOpacity = 70; prefs.artworkSettings = ArtworkSettings(true, "DK", setOf("Netflix"))
        prefs.haUrl = "http://destination"; prefs.haToken = "keep-token"
        prefs.saveHaChoice(listOf("sensor.old"), listOf("script.old")); prefs.replaceHomeAutoOff = true
        val before = values.toMap(); val videoBefore = prefs.videoBackgrounds
        val plan = settingsOptionsImportPlan(prefs, file, emptyList(), emptyMap())
        assertEquals(setOf("video_backgrounds"), plan.keys)
        prefs.applyImportedSettings(plan)
        assertEquals(before - "video_backgrounds", values - "video_backgrounds")
        assertTrue(prefs.videoBackgrounds.videos.isEmpty()); assertTrue(prefs.videoBackgrounds.playlists.isEmpty())
        assertEquals(videoBefore.focusedCardOpacity, prefs.videoBackgrounds.focusedCardOpacity)
        assertEquals(videoBefore.popupCardOpacity, prefs.videoBackgrounds.popupCardOpacity)
        assertEquals(videoBefore.dashboardForecast, prefs.videoBackgrounds.dashboardForecast)
        assertEquals(9L, prefs.videoBackgrounds.revision)
    }

    @Test fun missingSectionsAndEmptyLegacyDashboardDoNotProduceAnyWritesOrLayoutReplacement() {
        prefs.videoBackgrounds = library(); prefs.haUrl = "keep"; prefs.pingHost = "keep-host"
        values["ha_actions"] = "scene.legacy"; values["dashboard_previous_home"] = "keep-checkpoint"
        val before = values.toMap()
        for (json in listOf(envelope(), envelope().put("dashboards", JSONObject().put("version", 1)), envelope().put("sensors", JSONArray()).put("actions", JSONArray()))) {
            val file = parse(json)
            assertNull(file.importedHomeLayout(home()))
            assertNull(file.importedHaChoice(prefs.haEntities, prefs.haTopBar))
            assertTrue(settingsOptionsImportPlan(prefs, file, emptyList(), emptyMap()).isEmpty())
            apply(file); assertEquals(before, values)
        }
        val homeOnly = SettingsFile(dashboards = DashboardLayouts(home = home()), order = emptyList(), topBar = emptyList())
        val selected = selectedSettings(homeOnly, JSONArray().put("dashboards"))
        assertFalse(selected.hasEntitySelection); assertFalse(selected.toJson().has("order")); assertFalse(selected.toJson().has("topBar"))
    }

    @Test fun appearanceAndWeatherPatchOnlyTheirOwnedFieldsAndAdvanceLocalRevision() {
        prefs.videoBackgrounds = library().copy(revision = 5); prefs.dashboardCardOpacity = 40
        apply(parse(envelope().put("appearance", JSONObject().put("theme", "GlassDark").put("popupOpacity", JSONObject.NULL))))
        assertEquals(LauncherTheme.GlassDark, prefs.appearanceTheme); assertEquals(40, prefs.dashboardCardOpacity)
        assertNull(prefs.videoBackgrounds.popupCardOpacity)
        assertEquals(library().videos, prefs.videoBackgrounds.videos); assertEquals(library().playlists, prefs.videoBackgrounds.playlists)
        assertEquals(ForecastDisplay.Both, prefs.videoBackgrounds.dashboardForecast); assertEquals(6L, prefs.videoBackgrounds.revision)
        apply(parse(envelope().put("weather", JSONObject().put("card", "hourly"))))
        assertEquals(ForecastDisplay.Hourly, prefs.videoBackgrounds.cardForecast)
        assertEquals(ForecastDisplay.Both, prefs.videoBackgrounds.dashboardForecast)
        assertEquals(7L, prefs.videoBackgrounds.revision)
        apply(parse(envelope().put("backgroundVideos", JSONObject().put("shuffle", false))))
        assertFalse(prefs.videoBackgrounds.shuffle); assertEquals(library().videos, prefs.videoBackgrounds.videos)
    }

    @Test fun invalidSettingsAreRejectedBeforeAnyWriteIncludingDestinationPlaylistConflicts() {
        prefs.videoBackgrounds = library(); val before = values.toMap()
        val invalid = listOf(
            "appearance" to JSONObject().put("theme", "not-a-theme"),
            "appearance" to JSONObject().put("focusedOpacity", 42.5),
            "appearance" to JSONObject().put("cycleColors", "true"),
            "weather" to JSONObject().put("card", "tomorrow"),
            "artwork" to JSONObject().put("region", "invalid"),
            "artwork" to JSONObject().put("services", JSONArray().put("unknown")),
            "cameraOptions" to JSONObject().put("seconds", 17),
            "apps" to JSONObject().put("order", JSONArray().put("bad\nname")),
            "maintenance" to JSONObject().put("logHours", 73),
            "backgroundVideos" to JSONObject().put("videos", JSONArray().put(JSONObject().put("id", "v").put("title", "X").put("url", "file:///private"))),
        )
        for ((key, value) in invalid) { assertNull(key, settingsFromJson(envelope().put(key, value))); assertEquals(before, values) }
        assertNull(settingsFromJson(envelope().put("appearance", JSONObject.NULL)))
        val incompatible = parse(envelope().put("backgroundVideos", JSONObject().put("videos", JSONArray())))
        assertThrows(IllegalArgumentException::class.java) { settingsOptionsImportPlan(prefs, incompatible, emptyList(), emptyMap()) }
        assertEquals(before, values)
    }

    @Test fun launcherConsentIsExplicitAndAndroidAndRuntimeMarkersAreNeverImported() {
        val file = parse(envelope().put("launcher", JSONObject().put("catchHomeKey", true).put("homeOverrideAccepted", true)))
        assertThrows(IllegalArgumentException::class.java) { apply(file) }
        assertTrue(values.isEmpty())
        apply(file.copy(launcherConsent = true))
        assertTrue(prefs.catchHomeKey); assertTrue(prefs.homeOverrideAccepted)
        assertFalse(file.toJson().has("launcherConsent"))
        assertFalse(file.toJson().getJSONObject("launcher").has("homeOverrideAccepted"))
        assertFalse(settingsOptionsForExport(prefs).keys.any { it in setOf("permissions", "screensaver_components", "overrideLaunches", "installedApps") })
    }

    @Test fun importedCameraChoicesMapToMergedCameraIdsAndUnknownSelectionIsPreserved() {
        val camera = Camera("destination", "Door", "rtsp://camera.local/main")
        prefs.selectedCamera = camera.id
        apply(parse(envelope().put("cameraOptions", JSONObject().put("selected", "source").put("hidden", JSONArray().put("source")))), listOf(camera), mapOf("source" to camera.id))
        assertEquals(listOf(camera.id), prefs.screensaverHiddenCameras)
        apply(parse(envelope().put("cameraOptions", JSONObject().put("selected", "not-imported"))), listOf(camera))
        assertEquals(camera.id, prefs.selectedCamera)
    }

    @Test fun playlistOnlyPatchesPreserveVideosAndRejectUnknownDestinationReferencesBeforeSaving() {
        prefs.videoBackgrounds = library()
        val playlist = JSONObject().put("id", "new").put("title", "Subset").put("videoIds", JSONArray().put("v")).put("enabled", false)
        val file = parse(envelope().put("backgroundVideos", JSONObject().put("playlists", JSONArray().put(playlist))))
        apply(file)
        assertEquals(library().videos, prefs.videoBackgrounds.videos)
        assertEquals("new", prefs.videoBackgrounds.playlists.single().id)
        val before = values.toMap()
        playlist.put("videoIds", JSONArray().put("missing"))
        val invalid = parse(envelope().put("backgroundVideos", JSONObject().put("playlists", JSONArray().put(playlist))))
        assertThrows(IllegalArgumentException::class.java) { apply(invalid) }
        assertEquals(before, values)
    }

    @Test fun selectionMetadataOmitsSecretsAndOptionalFilesAndRetainsOnlyChosenSections() {
        prefs.videoBackgrounds = library()
        val image = UploadedArtworkFile("12345678-1234-1234-1234-123456789012_picture.png", "picture.png")
        val file = SettingsFile(options = settingsOptionsForExport(prefs), uploadedArtwork = listOf(image))
        val choices = settingsChoices(file).toString()
        assertFalse(choices.contains("private-link")); assertFalse(choices.contains("example.org/a.mp4"))
        assertTrue(choices.contains("\"optional\":true"))
        val selected = selectedSettings(file, JSONArray().put("uploadedArtwork").put("weather"))
        val json = selected.toJson()
        assertFalse(json.has("backgroundVideos")); assertFalse(json.has("appearance")); assertFalse(json.has("sensors"))
        assertEquals(listOf(image), parse(json).uploadedArtwork)
        assertNull(settingsFromJson(envelope().put("uploadedArtwork", JSONArray().put(JSONObject().put("id", "../../escape.png").put("name", "bad")))))
    }

    private fun preferences(storage: MutableMap<String, Any?>): SharedPreferences {
        fun <T> stub(type: Class<T>, call: (Any, String, Array<out Any?>) -> Any?): T = type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, args -> call(proxy, method.name, args ?: emptyArray()) })!!
        return stub(SharedPreferences::class.java) { _, method, args -> when (method) {
            "contains" -> storage.containsKey(args[0])
            "getString", "getBoolean", "getInt", "getLong", "getStringSet" -> storage[args[0]] ?: args[1]
            "edit" -> {
                val writes = mutableMapOf<String, Any?>()
                stub(SharedPreferences.Editor::class.java) { editor, operation, params -> when (operation) {
                    "putString", "putBoolean", "putInt", "putLong", "putStringSet" -> editor.also { writes[params[0] as String] = params[1] }
                    "remove" -> editor.also { writes[params[0] as String] = null }
                    "apply", "commit" -> { writes.forEach { (key, value) -> if (value == null) storage.remove(key) else storage[key] = value }; if (operation == "commit") true else null }
                    else -> error("Unexpected edit $operation")
                } }
            }
            else -> error("Unexpected preference read $method")
        } }
    }
}
