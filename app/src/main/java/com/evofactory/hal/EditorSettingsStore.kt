package com.evofactory.hal

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.UUID

/** Saved preferences are authoritative whether or not a launcher Activity exists. */
internal class EditorSettingsStore(
    private val prefs: LauncherPrefs,
    private val prune: (List<Camera>) -> Unit,
    private val revoke: (HaServer) -> Unit,
) {
    constructor(context: Context, prefs: LauncherPrefs, scope: CoroutineScope) : this(prefs,
        { cameras -> pruneCameraSnapshots(context, cameras.flatMap { listOf(it.url, it.substreamUrl) }) },
        { server -> scope.launch { haRevoke(server) } })
    private val cameras get() = prefs.cameras
    private val haServer get() = HaServer(prefs.haUrl, prefs.haToken, prefs.haRefreshToken)
    private val haEntities get() = prefs.haEntities
    private val haTopBar get() = prefs.haTopBar
    private val dashboardLayouts get() = prefs.dashboardLayouts
    private data class ProjectionInput(
        val saved: DashboardLayouts, val display: HaDisplay, val entities: List<String>,
        val dock: List<String>, val retired: Boolean, val catalog: List<HaEntity>,
        val templates: List<Pair<HaDashboardInfo, HaDashboard>>,
    )
    private var projectionInput: ProjectionInput? = null
    private var projection: DashboardLayouts? = null

    fun layouts(catalog: List<HaEntity>, templates: List<Pair<HaDashboardInfo, HaDashboard>>): DashboardLayouts {
        val saved = dashboardLayouts
        val display = prefs.haDisplay
        val names = catalog.associateBy { it.id }
        val visible = arrange(prefs.installedApps, prefs.order, prefs.hidden)
        val dock = dockTileKeys(visible.map { it.key }, prefs.order, prefs.showAllAppsTile)
        val input = ProjectionInput(saved, display, haEntities, dock, prefs.assistantDashboardRetired, catalog, templates)
        if (input == projectionInput) return projection!!
        val home = (saved.home ?: seedDashboardLayout(templates.firstOrNull { it.first.key == display.homeDashboard }?.second,
            display.homeLayout.selectionCards(haEntities, names), 1, display.homeLayout.twoPerRow)).migrateAppsCard(dock)
        val retired = saved.assistant ?: if (!prefs.assistantDashboardRetired && display.dashboard != null && display.dashboard != display.homeDashboard) {
            seedDashboardLayout(templates.firstOrNull { it.first.key == display.dashboard }?.second,
                display.layout.selectionCards(haEntities, names), 3, display.layout.twoPerRow)
        } else if (!prefs.assistantDashboardRetired && display.dashboard == null && saved.home != null) {
            haEntities.filter { it !in home.entityIds }.takeIf { it.isNotEmpty() }?.let {
                seedDashboardLayout(null, display.layout.selectionCards(it, names), 3, display.layout.twoPerRow)
            }
        } else null
        val result = if (retired != null) DashboardLayouts(home = saved.home, assistant = retired).retireAssistant(home)
            else DashboardLayouts(home = home)
        projectionInput = input
        projection = result
        return result
    }

    fun export(entities: Map<String, HaEntity>, layouts: DashboardLayouts) = SettingsFile(
        cameras = cameras, login = haServer.takeIf { it.isSet }, username = prefs.haUsername,
        sensors = haEntities.filterNot(::isHaAction).map { NamedEntity(it, entities[it]?.name ?: it) },
        actions = (haEntities.filter(::isHaAction) + haTopBar).distinct().map { NamedEntity(it, entities[it]?.name ?: it) },
        order = haEntities, topBar = haTopBar, dashboards = layouts,
        frigate = prefs.frigate.takeIf { it.isSet }, options = settingsOptionsForExport(prefs),
    )

    fun import(file: SettingsFile, currentHome: DashboardLayout) {
        // The same camera, by its exact addresses, only takes the imported name. Each camera here
        // matches one in the file; any more copies in the file aren't added.
        val sameUrls = { a: Camera, b: Camera -> a.url == b.url && a.substreamUrl == b.substreamUrl }
        val renamed = mutableMapOf<String, String>()
        val new = mutableListOf<Camera>()
        val cameraIds = mutableMapOf<String, String>()
        file.cameras.forEach { camera ->
            val same = cameras.filter { sameUrls(it, camera) }
            val free = same.firstOrNull { it.id !in renamed }
            when {
                free != null -> { renamed[free.id] = camera.name; cameraIds[camera.id] = free.id }
                same.isNotEmpty() -> cameraIds[camera.id] = same.first().id
                else -> {
                    val added = new.firstOrNull { sameUrls(it, camera) } ?: camera.copy(id = UUID.randomUUID().toString()).also { new += it }
                    cameraIds[camera.id] = added.id
                }
            }
        }
        val names = cameras.filter { it.id !in renamed }.map { it.name }.toMutableSet()
        fun uniqueName(wanted: String): String {
            var name = wanted
            while (name in names) name += " (imported)"
            names += name
            return name
        }
        val merged = cameras.map { camera -> renamed[camera.id]?.let { camera.copy(name = uniqueName(it)) } ?: camera } +
            new.map { it.copy(name = uniqueName(it.name)) }
        // All additional sections are validated against the destination before any preference write.
        val importedOptions = settingsOptionsImportPlan(prefs, file, merged, cameraIds)
        if (merged != cameras) { prefs.cameras = merged; prune(merged) }
        file.login?.let { server ->
            // A replaced username-and-password login is ended in Home Assistant
            if (haServer.refreshToken != server.refreshToken) revoke(haServer)
            if (haServer != server) clearMediaImages()
            prefs.saveHaLogin(server, file.username)
        }
        // Files from earlier versions: the sensors, then the actions, the first ones in the top bar
        file.importedHaChoice(haEntities, haTopBar)?.let { (entities, topBar) -> prefs.saveHaChoice(entities, topBar) }
        file.importedHomeLayout(currentHome)?.let { home ->
            if (file.dashboards?.let { it.home != null || it.assistant != null } == true) {
                prefs.saveDashboardLayouts(DashboardLayouts(home = home), dashboardLayouts)
                prefs.assistantDashboardRetired = true
            } else prefs.saveDashboardLayouts(dashboardLayouts.copy(home = home), dashboardLayouts)
        }
        file.frigate?.let { prefs.frigate = it }
        prefs.applyImportedSettings(importedOptions)
        if ("log_hours_kept" in importedOptions) AppLog.keepHours(prefs.logHoursKept)
    }
}
