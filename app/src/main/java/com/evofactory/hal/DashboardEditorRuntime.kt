package com.evofactory.hal

import android.content.Context
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** No Compose, window, player, live entity subscription or repeating refresh owns this listener. */
internal class DashboardEditorRuntime(
    private val context: Context,
    private val scope: CoroutineScope,
    tvAction: (String, String) -> Unit,
) {
    private val storage = LauncherPrefs(context)
    private val configuration = WebConfiguration(context, {}, tvAction)
    private val store = EditorSettingsStore(context, storage, scope)
    private var editor: DashboardEditorServer? = null
    private var stopped = false
    private var revision = UUID.randomUUID().toString()
    private var catalog = emptyList<HaEntity>()
    private var templates = emptyList<Pair<HaDashboardInfo, HaDashboard>>()
    private var loading = true
    private var catalogError: String? = null
    private var catalogLoadedFor: HaServer? = null
    private var catalogJob: Job? = null
    private val currentHaServer get() = HaServer(storage.haUrl, storage.haToken, storage.haRefreshToken)
    private val legacyDisplay get() = storage.haDisplay
    private val apps get() = storage.installedApps
    private val currentCameraVisible get() = storage.showHomeCamera && storage.cameras.isNotEmpty()
    private fun readLayouts() = store.layouts(catalog, templates)
    private fun readSavedLayouts() = storage.dashboardLayouts
    private fun readVideos() = storage.videoBackgrounds
    private fun currentSaveVideos(next: VideoBackgroundSettings) { storage.videoBackgrounds = next }
    private fun readPrevious(surface: String) = storage.previousDashboardSurface(surface)
    private fun currentSave(next: DashboardLayouts, previous: DashboardLayouts, surface: String, restoring: Boolean, encoded: Map<String, String>) =
        storage.saveDashboardLayouts(next, previous, surface, restoring, encoded)
    private fun currentExport() = store.export(catalog.associateBy { it.id }, readLayouts())
    private fun currentImport(file: SettingsFile) = store.import(file, readLayouts().home!!)
    private fun effectiveLayouts() = readLayouts()
    private fun restoreState() = JSONObject().put("home", readPrevious("home") != null).put("assistant", false)
    private fun serverClosed() = stopped || editor == null
    private var lastSavedLayouts = readSavedLayouts()

    fun stopAccepting() { stopped = true; editor?.stopAccepting() }

    private suspend fun invalidateCatalog() {
        catalogJob?.cancelAndJoin()
        catalogJob = null
        catalogLoadedFor = null
        loading = true
    }

    private suspend fun state(): JSONObject {
        val version = revision
        val restore = restoreState()
        val camera = currentCameraVisible
        val appSnapshot = apps.toList()
        val layout = readLayouts().home!!
        return withContext(editorWorker) {
            JSONObject().put("revision", version).put("canRestore", restore).put("camera", camera)
                .put("apps", JSONArray(appSnapshot.map { JSONObject().put("id", it.key).put("name", it.label) }))
                .put("assistant", seedDashboardLayout(null, emptyList(), 1, false).toJson()).put("home", layout.toJson())
        }
    }

    suspend fun start(): String {
        val address = withContext(Dispatchers.IO) { editorAddress(context) }
            ?: error("Connect this TV to Wi-Fi or Ethernet, then try again.")
        val listener = DashboardEditorServer(address, context.applicationContext) { path, body ->
            if (readSavedLayouts() != lastSavedLayouts) {
                lastSavedLayouts = readSavedLayouts()
                revision = UUID.randomUUID().toString()
            }
            if (path == "/api/state" || path == "/api/catalog") ensureCatalog()
            when (path) {
                "/api/config" -> configuration.request(body) { !serverClosed() }.also { result ->
                    if (result.optBoolean("saved") && body?.optString("section") in listOf("ha-login", "ha-logout")) {
                        invalidateCatalog()
                    }
                }
                "/api/videos" -> if (body == null) readVideos().toJson() else {
                    require(body.optInt("schema") == 4) { "Reload the editor to configure video playlists and card opacity." }
                    val next = withContext(editorWorker) { videoBackgroundSettingsFromJson(body) }
                    check(!serverClosed()) { "Editor session ended while validating." }
                    require(next.revision == readVideos().revision) { "The video library changed. Reload it before saving again." }
                    val saved = next.copy(revision = next.revision + 1)
                    currentSaveVideos(saved)
                    check(readVideos() == saved) { "Video library save was not confirmed." }
                    JSONObject().put("saved", true).put("settings", saved.toJson())
                }
                "/api/state" -> if (loading) JSONObject().put("loading", true) else state()
                "/api/card/preview" -> withContext(editorWorker) {
                    normalizeCardTransfer(requireNotNull(body))
                }
                "/api/settings/options" -> {
                    val images = withContext(Dispatchers.IO) { LocalArtwork(context).manifest() }
                    val saved = currentExport().copy(uploadedArtwork = images)
                    withContext(editorWorker) { JSONObject().put("choices", settingsChoices(saved)) }
                }
                "/api/catalog" -> {
                    val entitySnapshot = catalog.toList()
                    val templateSnapshot = templates.toList()
                    val busy = loading
                    val notice = catalogError
                    withContext(editorWorker) {
                    JSONObject().put("loading", busy).put("notice", notice)
                    .put("entities", JSONArray(entitySnapshot.map { entity ->
                        JSONObject().put("id", entity.id).put("name", entity.name)
                            .put("area", entity.area).put("domain", entity.domain)
                    }))
                    .put("templates", JSONArray(templateSnapshot.map { (info, board) ->
                        JSONObject().put("title", info.title)
                            .put("layout", seedDashboardLayout(board, emptyList(), 3, false).toJson())
                            .put("skipped", JSONArray(board.skipped))
                    }))
                    }
                }
                else -> {
                    if (body == null || body.optString("revision") != revision) null else {
                        when (path) {
                            "/api/settings/export" -> {
                                val images = withContext(Dispatchers.IO) { LocalArtwork(context).manifest() }
                                val saved = currentExport().copy(uploadedArtwork = images)
                                withContext(editorWorker) { JSONObject().put("settings", selectedSettings(saved, body.getJSONArray("keys")).toJson()) }
                            }
                            "/api/settings/preview" -> {
                                val file = withContext(editorWorker) { settingsFromJson(body.getJSONObject("settings")) }
                                    ?: throw IllegalArgumentException("Invalid settings file")
                                withContext(editorWorker) { JSONObject().put("choices", settingsChoices(file)) }
                            }
                            "/api/settings/import" -> {
                                val expected = revision
                                val selected = withContext(editorWorker) {
                                    val file = settingsFromJson(body.getJSONObject("settings")) ?: throw IllegalArgumentException("Invalid settings file")
                                    selectedSettings(file, body.getJSONArray("keys"))
                                }
                                selected.uploadedArtwork?.let { images ->
                                    val imported = body.getJSONArray("uploadedArtworkIds")
                                    val ids = List(imported.length()) { imported.getString(it) }
                                    val saved = withContext(Dispatchers.IO) { LocalArtwork(context).slides().toSet() }
                                    require(ids.size == images.size && ids.distinct().size == ids.size && ids.all { it in saved }) { "Upload the selected archive images before importing settings." }
                                }
                                check(revision == expected && !serverClosed()) { "Settings changed while validating. Reload before importing." }
                                currentImport(selected.copy(launcherConsent = body.optBoolean("launcherConsent")))
                                if (selected.login != null) invalidateCatalog()
                                lastSavedLayouts = readSavedLayouts()
                                revision = UUID.randomUUID().toString()
                                JSONObject().put("revision", revision).put("imported", true)
                            }
                            else -> {
                                check(!loading)
                                val surface = body.getString("surface")
                                require(surface == "home") { "Assistant has been retired. Reload the Home editor." }
                                val previous = effectiveLayouts()
                                val expected = revision
                                val saved = readSavedLayouts()
                                val restoring = path == "/api/restore"
                                val layout = if (restoring) requireNotNull(readPrevious(surface))
                                    else withContext(editorWorker) { dashboardLayoutFromJson(body.getJSONObject("layout")) }
                                check(revision == expected && readSavedLayouts() == saved && !serverClosed()) { "Layout changed while validating. Reload before saving." }
                                // The browser draft already contains any projected legacy Assistant views.
                                val next = DashboardLayouts(home = layout)
                                val plan = storage.snapshotDashboardSave(next, previous, surface, restoring)
                                val encoded = withContext(editorWorker) { plan.encode() }
                                check(revision == expected && readSavedLayouts() == saved && !serverClosed()) { "Layout changed while preparing the save. Reload before saving." }
                                currentSave(next, previous, surface, restoring, encoded)
                                storage.assistantDashboardRetired = true
                                lastSavedLayouts = readSavedLayouts()
                                revision = UUID.randomUUID().toString()
                                val confirmedRevision = revision
                                val confirmedRestore = restoreState()
                                withContext(editorWorker) { JSONObject().put("revision", confirmedRevision).put("applied", path == "/api/apply")
                                    .put("restored", path == "/api/restore").put("surface", surface)
                                    .put("layout", next.surface(surface)!!.toJson())
                                    .put("canRestore", confirmedRestore) }
                            }
                        }
                    }
                }
            }
        }
        editor = listener
        try { withContext(Dispatchers.IO) { listener.start(5000, true) } }
        catch (e: Exception) { editor = null; withContext(NonCancellable + Dispatchers.IO) { listener.close() }; throw e }
        check(!stopped) { "Editor session ended while starting." }
        return listener.url
    }

    suspend fun close() {
        stopAccepting()
        val previous = editor
        editor = null // In-flight requests must fail ownership checks before teardown.
        catalogJob?.cancelAndJoin()
        withContext(NonCancellable + Dispatchers.IO) { previous?.close() }
    }

    private fun ensureCatalog() {
        val server = currentHaServer
        if (catalogJob?.isActive == true || catalogLoadedFor == server) return
        catalogJob = scope.launch {
            loading = true
            catalog = emptyList()
            templates = emptyList()
            catalogError = null
            try {
                val installed = withContext(Dispatchers.IO) { loadInstalledApps(context) }
                if (storage.installedApps != installed) storage.installedApps = installed
                if (server.isSet) {
                    withTimeout(25_000) {
                        haSession(server) {
                            val entities = getStates()
                            val boards = dashboards()
                            val loaded = mutableListOf<Pair<HaDashboardInfo, HaDashboard>>()
                            for (info in boards.sortedBy { it.key !in legacyDisplay.dashboards }) {
                                parseDashboard(dashboardConfig(info.urlPath))?.let { loaded += info to it }
                            }
                            if (server == currentHaServer && !serverClosed()) { catalog = entities; templates = loaded }
                        }
                    }
                } else catalogError = "Connect Home Assistant in the Home Assistant section to browse entities."
            } catch (e: TimeoutCancellationException) { catalogError = "Home Assistant did not finish responding." }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { catalogError = "Home Assistant is unavailable. Reload the editor to try again." }
            finally { loading = false }
            catalogLoadedFor = server
        }
    }
}
