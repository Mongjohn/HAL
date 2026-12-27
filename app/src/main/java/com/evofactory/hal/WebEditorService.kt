package com.evofactory.hal

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Explicit, non-sticky LAN editor session. Never starts an Activity except a requested TV action. */
class WebEditorService : Service() {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(job + Dispatchers.Main.immediate)
    private var runtime: DashboardEditorRuntime? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == Disable) {
            enabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action != Enable) { stopSelf(); return START_NOT_STICKY }
        if (enabled) return START_NOT_STICKY
        enabled = true
        error = null
        try { publishNotification("Starting local web editor…") }
        catch (e: RuntimeException) { fail("Could not start the web editor service."); return START_NOT_STICKY }
        scope.launch {
            // A rapid disable/re-enable must wait for the old socket to close before rebinding.
            listenerLease.withLock {
                val next = DashboardEditorRuntime(applicationContext, scope, ::tvAction)
                runtime = next
                try {
                    url = next.start()
                    publishNotification(url!!)
                    awaitCancellation()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { fail("Could not open the web editor. Check the TV network and port 8765.") }
                finally { withContext(NonCancellable) { next.close() } }
            }
        }
        return START_NOT_STICKY
    }

    private fun fail(message: String) {
        error = message
        enabled = false
        stopSelf()
    }

    private fun publishNotification(message: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(Channel, "HAL web editor", NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
        val stop = PendingIntent.getService(this, 0, Intent(this, WebEditorService::class.java).setAction(Disable),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, Channel)
            .setSmallIcon(android.R.drawable.ic_menu_preferences).setContentTitle("HAL web editor enabled")
            .setContentText(message).setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(Notification.Action.Builder(null, "Disable", stop).build()).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NotificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NotificationId, notification)
    }

    private fun tvAction(name: String, id: String) {
        // Only explicit Open/Run on TV commands may leave the current player. Normal reads/saves never do.
        scope.launch {
            delay(750)
            startActivity(Intent(this@WebEditorService, MainActivity::class.java)
                .setAction(TvAction).putExtra("action", name).putExtra("camera", id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    override fun onDestroy() {
        enabled = false
        url = null
        runtime?.stopAccepting()
        runtime = null
        // Clear ownership synchronously; the session's finally block closes sockets on IO.
        job.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        internal const val Enable = "com.evofactory.hal.ENABLE_WEB_EDITOR"
        internal const val Disable = "com.evofactory.hal.DISABLE_WEB_EDITOR"
        internal const val TvAction = "com.evofactory.hal.WEB_TV_ACTION"
        private const val Channel = "hal-web-editor"
        private const val NotificationId = 8765
        private val listenerLease = Mutex()
        internal var enabled by mutableStateOf(false)
            private set
        internal var url by mutableStateOf<String?>(null)
            private set
        internal var error by mutableStateOf<String?>(null)
            private set

        internal fun enable(context: Context) {
            try { context.startForegroundService(Intent(context, WebEditorService::class.java).setAction(Enable)) }
            catch (e: RuntimeException) { error = "Could not start the web editor service." }
        }

        internal fun disable(context: Context) { context.stopService(Intent(context, WebEditorService::class.java)) }
    }
}
