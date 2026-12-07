package app.codingsachet.runtime

import android.app.*
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import app.codingsachet.Engine
import app.codingsachet.core.ActiveWorkLock

class RuntimeService : Service() {
    private lateinit var activeWork: ActiveWorkLock
    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("runtime", "Codex runtime", NotificationManager.IMPORTANCE_LOW))
        val intent = packageManager.getLaunchIntentForPackage(packageName)!!
        val pending = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, RuntimeService::class.java).setAction("STOP"), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        startForeground(1, Notification.Builder(this, "runtime").setContentTitle("Coding Sachet")
            .setContentText("Bridge Codex aktif · buka aplikasi untuk Stop")
            .setSmallIcon(android.R.drawable.stat_notify_sync).setContentIntent(pending).addAction(android.R.drawable.ic_media_pause, "Stop task", stop).setOngoing(true).build())
        val lock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CodingSachet:runtime").apply { setReferenceCounted(false) }
        activeWork = ActiveWorkLock({ lock.isHeld }, { lock.acquire(it) }, { lock.release() })
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") Engine.get(this).run { stop() }
        else activeWork.update(intent?.action == "ACTIVE")
        return START_NOT_STICKY
    }
    override fun onDestroy() {
        activeWork.update(false)
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onTaskRemoved(rootIntent: Intent?) { Engine.get(this).run { disconnect() }; super.onTaskRemoved(rootIntent) }
}
