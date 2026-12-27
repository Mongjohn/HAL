package com.evofactory.hal

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** These paths run with saved preferences only, with no Activity, view, player or UI callback. */
class EditorSettingsStoreTest {
    private val values = mutableMapOf<String, Any?>()
    private val prefs = LauncherPrefs(preferences(values))
    private var prunes = 0
    private val store = EditorSettingsStore(prefs, { prunes++ }, { error("Unexpected login revocation") })
    private fun home(name: String) = seedDashboardLayout(null, emptyList(), 3, false).copy(
        names = mapOf("sensor.temp" to name))

    @Test fun readingLegacyProjectionDoesNotSaveOrLoseAssistantCards() {
        val first = home("Home")
        val retired = home("Assistant")
        prefs.saveDashboardLayouts(DashboardLayouts(home = first, assistant = retired), DashboardLayouts())
        val before = values.toMap()
        val projected = store.layouts(emptyList(), emptyList())
        assertNull(projected.assistant)
        assertNotNull(projected.home)
        assertSame(projected, store.layouts(emptyList(), emptyList()))
        assertEquals(before, values)
        assertEquals(retired, prefs.dashboardLayouts.assistant)
    }

    @Test fun exportsReadLatestSavedPreferencesWithoutLauncherCallbacks() {
        prefs.appearanceTheme = LauncherTheme.Calm
        prefs.videoBackgrounds = VideoBackgroundSettings(shuffle = true, switchSeconds = 120)
        val file = store.export(emptyMap(), DashboardLayouts(home = home("First")))
        assertEquals("Calm", file.options.getValue("appearance").getString("theme"))
        assertTrue(file.options.getValue("backgroundVideos").getBoolean("shuffle"))
        prefs.appearanceTheme = LauncherTheme.Glass
        prefs.videoBackgrounds = prefs.videoBackgrounds.copy(shuffle = false)
        val updated = store.export(emptyMap(), DashboardLayouts(home = home("Second")))
        assertEquals("Glass", updated.options.getValue("appearance").getString("theme"))
        assertFalse(updated.options.getValue("backgroundVideos").getBoolean("shuffle"))
        assertEquals("Second", updated.dashboards!!.home!!.names["sensor.temp"])
    }

    @Test fun unrelatedImportPreservesSavedHomeRestorePointAndVideoLibrary() {
        val old = home("Old")
        val current = home("Current")
        prefs.saveDashboardLayouts(DashboardLayouts(home = old), DashboardLayouts())
        prefs.saveDashboardLayouts(DashboardLayouts(home = current), DashboardLayouts(home = old), "home")
        prefs.videoBackgrounds = VideoBackgroundSettings(shuffle = true, switchSeconds = 120)
        val before = values.toMap()
        store.import(SettingsFile(options = mapOf("appearance" to JSONObject().put("theme", "Calm"))), current)
        assertEquals(LauncherTheme.Calm, prefs.appearanceTheme)
        for (key in before.keys.filter { it != "appearance_theme" }) assertEquals(key, before[key], values[key])
        assertEquals(old, prefs.previousDashboardSurface("home"))
        assertEquals(0, prunes)
    }

    @Test fun invalidAdditionalSectionCannotPartiallyMergeCameras() {
        val original = Camera(id = "existing", name = "Existing", url = "rtsp://example.org/original")
        prefs.cameras = listOf(original)
        val before = values.toMap()
        val incoming = Camera(id = "source", name = "Incoming", url = "rtsp://example.org/incoming")
        try {
            store.import(SettingsFile(cameras = listOf(incoming), options = mapOf("appearance" to JSONObject().put("theme", "invalid"))), home("Current"))
            fail("Invalid settings were imported")
        } catch (_: IllegalArgumentException) { }
        assertEquals(before, values)
        assertEquals(0, prunes)
    }

    @Test fun backgroundCameraMergeUsesDestinationIdsForOptions() {
        val original = Camera(id = "existing", name = "Existing", url = "rtsp://example.org/original")
        prefs.cameras = listOf(original)
        store.import(SettingsFile(cameras = listOf(original.copy(id = "source", name = "Renamed")),
            options = mapOf("cameraOptions" to JSONObject().put("selected", "source"))), home("Current"))
        assertEquals(listOf(original.copy(name = "Renamed")), prefs.cameras)
        assertEquals("existing", prefs.selectedCamera)
        assertEquals(1, prunes)
    }

    @Test fun explicitBackgroundHomeImportClearsItsRestorePoint() {
        val old = home("Old")
        val current = home("Current")
        val imported = home("Imported")
        prefs.saveDashboardLayouts(DashboardLayouts(home = old), DashboardLayouts())
        prefs.saveDashboardLayouts(DashboardLayouts(home = current), DashboardLayouts(home = old), "home")
        store.import(SettingsFile(dashboards = DashboardLayouts(home = imported)), current)
        assertEquals(imported, prefs.dashboardLayouts.home)
        assertNull(prefs.previousDashboardSurface("home"))
        assertTrue(prefs.assistantDashboardRetired)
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
