package com.rishitgoklani.hermes_front_mobile

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** Keeps the process (bridge server, audio pipeline) alive. specialUse so it may also start at boot. */
class BotService : Service() {
    override fun onCreate() {
        super.onCreate()
        (application as DeskbotApp).container.startBridge()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Deskbot", NotificationManager.IMPORTANCE_LOW))
        val micGranted = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
        var gotMic = micGranted
        try {
            // Microphone type is refused when the service is started from the background (e.g. boot); fall back to specialUse only.
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(this), ForegroundTypes.types(micGranted))
        } catch (e: SecurityException) {
            gotMic = false
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        }
        val container = (application as DeskbotApp).container
        if (ForegroundTypes.needsReArm(micGranted, gotMic, container.wakeWanted())) {
            // Without the microphone type Android 14+ hands a background app silence: listening would look on but hear nothing. Ask the user to open the app instead.
            manager.createNotificationChannel(NotificationChannel(REARM_CHANNEL, "Listening needs a tap", NotificationManager.IMPORTANCE_DEFAULT))
            manager.notify(REARM_ID, rearmNotification(this))
        } else {
            manager.cancel(REARM_ID)
            container.resumeWakeIfEnabled()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CHANNEL = "deskbot"
        const val NOTIFICATION_ID = 1

        fun notification(context: Context): Notification =
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Deskbot is running")
                .setOngoing(true)
                .build()

        const val REARM_CHANNEL = "deskbot_rearm"
        const val REARM_ID = 2

        fun rearmNotification(context: Context): Notification =
            NotificationCompat.Builder(context, REARM_CHANNEL)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("Tap to start listening")
                .setContentText("After a restart Android only lets Deskbot use the microphone once the app is opened.")
                .setContentIntent(android.app.PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT))
                .setAutoCancel(true)
                .build()

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, BotService::class.java))
    }
}

/** Which foreground-service types the bot asks for, and when listening has to wait for the user. */
object ForegroundTypes {
    fun types(micGranted: Boolean): Int = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or if (micGranted) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
    /** Listening was wanted and permitted, but the system refused the microphone type: the loop would hear nothing until the app is opened. */
    fun needsReArm(micGranted: Boolean, gotMicType: Boolean, wakeWanted: Boolean) = wakeWanted && micGranted && !gotMicType
}
