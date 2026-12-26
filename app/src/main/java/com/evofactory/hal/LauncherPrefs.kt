package com.evofactory.hal

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import java.util.Locale

internal const val ALL_APPS_TILE_KEY = "dock:all_apps"

internal enum class AppsCardCollapse(val label: String) {
    Off("Off"),
    Up("Up"),
    Down("Down"),
}

internal fun dockTileKeys(appKeys: List<String>, order: List<String>, showAllAppsTile: Boolean): List<String> {
    if (!showAllAppsTile) return appKeys
    val before = order.takeWhile { it != ALL_APPS_TILE_KEY }.toSet()
    val index = if (ALL_APPS_TILE_KEY in order) appKeys.count { it in before } else 0
    return appKeys.toMutableList().apply { add(index, ALL_APPS_TILE_KEY) }
}

/**
 * Remembers the order chosen with "Move" and which apps are hidden, across restarts.
 * Stored in shared_prefs/launcher.xml in the app's private data on the TV.
 */
class LauncherPrefs internal constructor(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("launcher", Context.MODE_PRIVATE))

    private val decoded = PreferenceDecoders.forStorage(prefs)
    private val cameraValue get() = decoded.cameras

    internal val cameraSettingsDamaged get() = cameraValue.read(prefs.getString("cameras", null)).damaged

    internal fun saveHaLogin(server: HaServer, username: String = haUsername) = prefs.edit {
        putString("ha_url", server.url); putString("ha_token", server.token)
        putString("ha_refresh_token", server.refreshToken); putString("ha_username", username)
    }

    internal fun saveAppearance(theme: LauncherTheme, collapse: AppsCardCollapse, base: Int?, cycle: Boolean, video: VideoBackgroundSettings) = prefs.edit {
        putString("appearance_theme", theme.name); putString("apps_card_collapse", collapse.name)
        if (base == null) remove("dashboard_card_opacity") else putInt("dashboard_card_opacity", base)
        putBoolean("cycle_ui_colors", cycle)
        putString("video_backgrounds", video.toJson().toString())
    }

    internal var videoBackgrounds: VideoBackgroundSettings
        get() = decoded.video.read(prefs.getString("video_backgrounds", null))
        set(value) = prefs.edit { putString("video_backgrounds", value.toJson().toString()) }

    /** Values come only from the validated transfer plan, never arbitrary imported preference keys. */
    internal fun applyImportedSettings(values: Map<String, Any?>) = prefs.edit {
        values.forEach { (key, value) -> when (value) {
            null -> remove(key)
            is String -> putString(key, value)
            is Boolean -> putBoolean(key, value)
            is Number -> putInt(key, value.toInt())
            is Set<*> -> putStringSet(key, value.map { it as String }.toSet())
            else -> error("Unsupported imported setting")
        } }
    }

    internal var screensaverHomeView: Int
        get() = prefs.getInt("screensaver_home_view", 0).coerceAtLeast(0)
        set(value) = prefs.edit { putInt("screensaver_home_view", value.coerceAtLeast(0)) }

    internal var lastDashboardArtwork: String?
        get() = prefs.getString("last_dashboard_artwork", null)
        set(value) = prefs.edit { putString("last_dashboard_artwork", value) }

    internal var dashboardCardOpacity: Int?
        get() = prefs.getInt("dashboard_card_opacity", -1).takeIf { it in 0..100 }
        set(value) = prefs.edit {
            if (value == null) remove("dashboard_card_opacity")
            else putInt("dashboard_card_opacity", value)
        }

    internal var appearanceTheme: LauncherTheme
        get() {
            val saved = prefs.getString("appearance_theme", null)
            return LauncherTheme.entries.firstOrNull { it.name == saved } ?: LauncherTheme.Glass
        }
        set(value) = prefs.edit { putString("appearance_theme", value.name) }

    internal var appsCardCollapse: AppsCardCollapse
        get() {
            val saved = prefs.getString("apps_card_collapse", null)
            return AppsCardCollapse.entries.firstOrNull { it.name == saved } ?: AppsCardCollapse.Off
        }
        set(value) = prefs.edit { putString("apps_card_collapse", value.name) }

    internal var cycleUiColors: Boolean
        get() = prefs.getBoolean("cycle_ui_colors", false)
        set(value) = prefs.edit { putBoolean("cycle_ui_colors", value) }

    internal var artworkSettings: ArtworkSettings
        get() {
            val services = prefs.getStringSet("artwork_services", null)?.toSet() ?: run {
                val hiddenPackages = hidden.toSet()
                val visiblePackages = installedApps.map { it.key }.toSet() - hiddenPackages
                streamingServices.filter { service -> service.packages.any { it in visiblePackages } }
                    .map { it.name }.toSet()
            }
            return ArtworkSettings(
                enabled = prefs.getBoolean("media_artwork", false),
                region = artworkRegion(prefs.getString("artwork_region", null) ?: Locale.getDefault().country).orEmpty(),
                services = services,
                useLocal = prefs.getBoolean("local_artwork", false),
            )
        }
        set(value) = prefs.edit {
            putBoolean("media_artwork", value.enabled)
            putString("artwork_region", value.region)
            putStringSet("artwork_services", value.services)
            putBoolean("local_artwork", value.useLocal)
        }

    /** Package names of visible apps, in row order */
    var order: List<String>
        get() = readList("order")
        set(value) = writeList("order", value)

    /** Package names of hidden apps, in the order they were hidden */
    val hidden: List<String>
        get() = readList("hidden_list").ifEmpty {
            // Earlier versions stored an unordered set
            prefs.getStringSet("hidden", null)?.sorted() ?: emptyList()
        }

    fun saveDockLayout(order: List<String>, hidden: List<String>) = prefs.edit {
        putString("order", order.joinToString("\n"))
        putString("hidden_list", hidden.joinToString("\n"))
        remove("hidden")
    }

    var showAllAppsTile: Boolean
        get() = prefs.getBoolean("show_all_apps_tile", true)
        set(value) = prefs.edit { putBoolean("show_all_apps_tile", value) }

    /** Cards hidden from Watch Next. */
    var hiddenWatchNext: List<String>
        get() = readList("hidden_watching")
        set(value) = writeList("hidden_watching", value)

    /** Last address entered in the Ping utility */
    var pingHost: String
        get() = prefs.getString("ping_host", null) ?: ""
        set(value) = prefs.edit { putString("ping_host", value) }

    /** The [NetworkKind] last connected, for which icon to cross out without a network */
    var lastNetworkKind: String
        get() = prefs.getString("last_network_kind", null) ?: ""
        set(value) = prefs.edit { putString("last_network_kind", value) }

    /** Cameras, in the order chosen; their addresses may include the camera's login */
    var cameras: List<Camera>
        get() = if (prefs.contains("cameras")) cameraValue.read(prefs.getString("cameras", null)).cameras else
            // Earlier versions had a single camera
            prefs.getString("camera_url", null)?.takeIf { it.isNotEmpty() }?.let { url ->
                listOf(Camera(id = "camera1", name = "Camera", url = url, useTcp = prefs.getBoolean("camera_tcp", true)))
            }
            ?: emptyList()
        set(value) = prefs.edit {
            if (cameraSettingsDamaged) putString("cameras_invalid_previous", prefs.getString("cameras", null))
            putString("cameras", camerasToJson(value))
            remove("camera_url")
            remove("camera_tcp")
        }

    /** Id of the camera shown on the home screen */
    var selectedCamera: String
        get() = prefs.getString("camera_selected", null) ?: ""
        set(value) = prefs.edit { putString("camera_selected", value) }

    /** Home Assistant address, e.g. http://192.168.1.20:8123; empty = not set up */
    var haUrl: String
        get() = prefs.getString("ha_url", null) ?: ""
        set(value) = prefs.edit { putString("ha_url", value) }

    /** Home Assistant long-lived access token, when logging in with one */
    var haToken: String
        get() = prefs.getString("ha_token", null) ?: ""
        set(value) = prefs.edit { putString("ha_token", value) }

    /** Home Assistant refresh token, when logging in with a username and password (never stored) */
    var haRefreshToken: String
        get() = prefs.getString("ha_refresh_token", null) ?: ""
        set(value) = prefs.edit { putString("ha_refresh_token", value) }

    /** Username of that login, to show it again in the settings */
    var haUsername: String
        get() = prefs.getString("ha_username", null) ?: ""
        set(value) = prefs.edit { putString("ha_username", value) }

    /**
     * Everything from Home Assistant on the Assistant tab, in its order there: weather, sensors,
     * scenes, scripts and buttons. The sensors and weather also show next to the camera.
     */
    val haEntities: List<String>
        get() = if (prefs.contains("ha_top_bar")) readList("ha_entities") else readList("ha_entities").filterNot(::isHaAction) + oldHaActions()

    /** The scenes, scripts and buttons also in the top bar, at most [MAX_HA_ACTIONS] */
    val haTopBar: List<String>
        get() = if (prefs.contains("ha_top_bar")) readList("ha_top_bar") else oldHaActions().take(MAX_HA_ACTIONS)

    val dashboardLayouts get() = readDashboardLayouts("dashboard_layouts") ?: DashboardLayouts()
    internal var assistantDashboardRetired: Boolean
        get() = prefs.getBoolean("assistant_dashboard_retired", false)
        set(value) = prefs.edit { putBoolean("assistant_dashboard_retired", value) }
    private val previousDashboardLayouts get() = readDashboardLayouts("dashboard_layouts_previous")

    fun previousDashboardSurface(surface: String): DashboardLayout? {
        require(surface in listOf("home", "assistant"))
        val key = "dashboard_previous_$surface"
        return (if (prefs.contains(key)) readDashboardLayouts(key) else previousDashboardLayouts)?.surface(surface)
    }

    private fun readDashboardLayouts(key: String): DashboardLayouts? =
        synchronized(decoded.layouts) { decoded.layouts.getOrPut(key) { PreferenceValue { raw ->
            raw?.let { runCatching { DashboardLayouts.fromJson(org.json.JSONObject(it)) }.getOrNull() }
        } } }.read(prefs.getString(key, null))

    internal fun snapshotDashboardSave(value: DashboardLayouts, previous: DashboardLayouts, surface: String? = null, restoring: Boolean = false): DashboardSave {
        val checkpoints = mutableMapOf<String, DashboardLayouts>()
        for (name in listOf("home", "assistant")) {
            val key = "dashboard_previous_$name"
            val changed = if (surface != null) surface == name else value.surface(name) != previous.surface(name)
            if (changed || !prefs.contains(key)) {
                // Restore consumes the checkpoint. Imports invalidate checkpoints on replaced layouts.
                val old = when {
                    !changed -> previousDashboardSurface(name)
                    restoring || surface == null -> null
                    else -> previous.surface(name)
                }
                val snapshot = if (name == "home") DashboardLayouts(home = old) else DashboardLayouts(assistant = old)
                checkpoints[key] = snapshot
            }
        }
        return DashboardSave(value, checkpoints)
    }

    fun saveDashboardLayouts(value: DashboardLayouts, previous: DashboardLayouts, surface: String? = null, restoring: Boolean = false,
        encoded: Map<String, String>? = null) {
        val values = encoded ?: snapshotDashboardSave(value, previous, surface, restoring).encode()
        val edit = prefs.edit()
        values.forEach { (key, json) -> edit.putString(key, json) }
        edit.remove("dashboard_layouts_previous").apply()
    }

    /** What the Assistant tab and the Home tab's panel show of Home Assistant */
    val haDisplay: HaDisplay
        get() = HaDisplay(
            dashboard = prefs.getString("ha_dashboard", null),
            bottomRow = prefs.getBoolean("ha_bottom_row", false),
            sectionColumns = prefs.getBoolean("ha_section_columns", false),
            homeDashboard = prefs.getString("ha_home_dashboard", null),
            homeColumns = prefs.getBoolean("ha_home_columns", true),
            layout = readHaLayout("ha_layout"),
            homeLayout = readHaLayout("ha_home_layout"),
        )

    private fun readHaLayout(key: String) = HaCardLayout(
        grouping = HaCardGrouping.entries.firstOrNull { it.name == prefs.getString("${key}_grouping", null) }
            ?: HaCardGrouping.Area,
        alphabetical = prefs.getBoolean("${key}_alphabetical", false),
        twoPerRow = prefs.getBoolean("${key}_two_per_row", false),
    )

    // Together: before the top bar was a choice of its own, the actions were in another list
    fun saveHaChoice(entities: List<String>, topBar: List<String>) {
        prefs.edit {
            putString("ha_entities", entities.joinToString("\n"))
            putString("ha_top_bar", topBar.joinToString("\n"))
            remove("ha_actions")
        }
    }

    // Earlier versions kept the top bar's actions in "ha_actions", and before that with the sensors
    private fun oldHaActions() = if (prefs.contains("ha_actions")) readList("ha_actions") else readList("ha_entities").filter(::isHaAction)

    /** Frigate's address and login; the password is kept, see [FrigateServer] */
    var frigate: FrigateServer
        get() = FrigateServer(
            prefs.getString("frigate_url", null) ?: "",
            prefs.getString("frigate_username", null) ?: "",
            prefs.getString("frigate_password", null) ?: "",
            prefs.getString("frigate_cert_pin", null) ?: "",
        )
        set(value) = prefs.edit {
            putString("frigate_url", value.url)
            putString("frigate_username", value.username)
            putString("frigate_password", value.password)
            putString("frigate_cert_pin", value.certPin)
        }

    // Earlier versions had one switch, which did what both of these do. Both off by default.
    private val replaceHomeBefore get() = prefs.getBoolean("replace_home", false)

    /** Catch the Home button so the TV's home screen never opens. May stop a held volume button from repeating. */
    var catchHomeKey: Boolean
        get() = prefs.getBoolean("catch_home_key", replaceHomeBefore)
        set(value) = prefs.edit { putBoolean("catch_home_key", value) }

    /** Reopen this launcher whenever the TV's own home screen opens */
    var reopenAfterHome: Boolean
        get() = prefs.getBoolean("reopen_after_home", replaceHomeBefore)
        set(value) = prefs.edit { putBoolean("reopen_after_home", value) }

    /** Either way of taking over from the TV's home screen is on (see HomeOverrideService) */
    val replaceHome: Boolean get() = catchHomeKey || reopenAfterHome

    fun stopReplacingHome() {
        catchHomeKey = false
        reopenAfterHome = false
    }

    var showHomeCamera: Boolean
        get() = prefs.getBoolean("show_home_camera", true)
        set(value) = prefs.edit { putBoolean("show_home_camera", value) }

    /** The Cameras tab plays substreams live; otherwise it shows still pictures */
    var cameraGridLive: Boolean
        get() = prefs.getBoolean("camera_grid_live", true)
        set(value) = prefs.edit { putBoolean("camera_grid_live", value) }

    /**
     * For older TVs: the cameras stop while a clip plays, and the clip waits until their players have
     * released. Decoders open one at a time.
     * Otherwise videos play side by side, and open together.
     */
    var minimizeVideoStreams: Boolean
        get() = prefs.getBoolean("minimize_video_streams", false)
        set(value) = prefs.edit { putBoolean("minimize_video_streams", value) }

    /** How long the screensaver shows each camera, one of [SCREENSAVER_SECONDS] */
    var screensaverSeconds: Int
        get() = prefs.getInt("screensaver_seconds", SCREENSAVER_SECONDS_DEFAULT).takeIf { it in SCREENSAVER_SECONDS } ?: SCREENSAVER_SECONDS_DEFAULT
        set(value) = prefs.edit { putInt("screensaver_seconds", value) }

    /** Ids of the cameras the screensaver leaves out; new cameras show */
    var screensaverHiddenCameras: List<String>
        get() = readList("screensaver_hidden_cameras")
        set(value) = writeList("screensaver_hidden_cameras", value)

    /** The screensaver shows a camera's status while it connects; off, only once something fails */
    var screensaverShowProgress: Boolean
        get() = prefs.getBoolean("screensaver_show_progress", false)
        set(value) = prefs.edit { putBoolean("screensaver_show_progress", value) }

    /** How many hours of the app's log to keep, see [AppLog] */
    var logHoursKept: Int
        get() = prefs.getInt("log_hours_kept", LOG_HOURS_DEFAULT).coerceIn(LOG_HOURS_MIN, LOG_HOURS_MAX)
        set(value) = prefs.edit { putInt("log_hours_kept", value) }

    /** Show the memory left on the TV in the top bar */
    var showFreeMemory: Boolean
        get() = prefs.getBoolean("show_free_memory", false)
        set(value) = prefs.edit { putBoolean("show_free_memory", value) }

    /** The user accepted what the home override does, asked the first time they turn on either option */
    var homeOverrideAccepted: Boolean
        get() = prefs.getBoolean("home_override_accepted", false)
        set(value) = prefs.edit { putBoolean("home_override_accepted", value) }

    /** Set when the crash guard turned replaceHome off, so HAL settings can say why */
    var replaceHomeAutoOff: Boolean
        get() = prefs.getBoolean("replace_home_auto_off", false)
        set(value) = prefs.edit { putBoolean("replace_home_auto_off", value) }

    /**
     * Crash guard: launches by the home override since the launcher last started properly, counted
     * from [overrideLaunchesSince]. Written to disk at once, since a crash follows a failed launch.
     */
    var overrideLaunches: Int
        get() = prefs.getInt("override_launches", 0)
        set(value) = prefs.edit(commit = true) { putInt("override_launches", value) }

    var overrideLaunchesSince: Long
        get() = prefs.getLong("override_launches_since", 0)
        set(value) = prefs.edit(commit = true) { putLong("override_launches_since", value) }

    /** The listener is only weakly held: keep a reference to it */
    fun addChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(listener)

    fun removeChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    /** The apps found last time */
    var installedApps: List<InstalledApp>
        get() = decoded.apps.read(prefs.getString("installed_apps", null))
        set(value) = prefs.edit { putString("installed_apps", installedAppsToJson(value)) }

    private fun readList(key: String): List<String> =
        prefs.getString(key, null)?.split('\n')?.filter { it.isNotEmpty() } ?: emptyList()

    private fun writeList(key: String, value: List<String>) = prefs.edit { putString(key, value.joinToString("\n")) }
}

/** Applies the saved order and drops hidden apps; apps not ordered yet (e.g. newly installed) go last. */
fun arrange(apps: List<InstalledApp>, order: List<String>, hidden: List<String>): List<InstalledApp> {
    val rank = order.withIndex().associate { (index, key) -> key to index }
    val hiddenKeys = hidden.toSet()
    // sortedBy is stable, so unranked apps keep their alphabetical order
    return apps.filter { it.key !in hiddenKeys }.sortedBy { rank[it.key] ?: Int.MAX_VALUE }
}
