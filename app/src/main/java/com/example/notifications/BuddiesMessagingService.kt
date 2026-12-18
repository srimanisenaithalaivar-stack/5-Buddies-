package com.example.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.local.PreferencesStore
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

object LocalNotificationHelper {
    const val CHANNEL_MESSAGES = "buddies_messages"
    const val CHANNEL_CALLS = "buddies_calls"
    const val CHANNEL_ANNOUNCEMENTS = "buddies_announcements"

    private val shownKeys = LinkedHashSet<String>()

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val msgChannel = NotificationChannel(
            CHANNEL_MESSAGES,
            "OUR GANG Messages",
            NotificationManager.IMPORTANCE_HIGH
        ).apply { description = "Private encrypted group messages" }

        val callChannel = NotificationChannel(
            CHANNEL_CALLS,
            "Incoming Voice & Video Calls",
            NotificationManager.IMPORTANCE_HIGH
        ).apply { description = "Incoming BUDDIES calls" }

        val announceChannel = NotificationChannel(
            CHANNEL_ANNOUNCEMENTS,
            "Group Announcements",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply { description = "Owner announcements in OUR GANG" }

        manager.createNotificationChannels(listOf(msgChannel, callChannel, announceChannel))
    }

    fun showNotification(
        context: Context,
        dedupKey: String,
        channelId: String,
        title: String,
        body: String
    ) {
        synchronized(shownKeys) {
            if (!shownKeys.add(dedupKey)) return
            if (shownKeys.size > 100) {
                val it = shownKeys.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
        }
        ensureChannels(context)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            dedupKey.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build()

        NotificationManagerCompat.from(context).notify(dedupKey.hashCode(), notification)
    }
}

class BuddiesMessagingService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        try {
            val dbId = applicationContext.getString(R.string.firestore_database_id)
            FirebaseFirestore.getInstance(dbId)
                .collection("users")
                .document(uid)
                .update(
                    mapOf(
                        "fcmToken" to token,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                )
        } catch (e: Exception) {
            Log.w("BuddiesFCM", "Failed to save refreshed FCM token: ${e.message}")
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val prefsStore = PreferencesStore(applicationContext)
        CoroutineScope(Dispatchers.IO).launch {
            val prefs = prefsStore.preferences.first()
            if (prefs.notificationsMuted) return@launch

            val type = message.data["type"] ?: "MESSAGE"
            val sender = message.data["senderName"] ?: "OUR GANG"
            val dedupKey = message.data["eventId"] ?: message.messageId ?: System.currentTimeMillis().toString()
            val channel = when (type) {
                "CALL" -> LocalNotificationHelper.CHANNEL_CALLS
                "ANNOUNCEMENT" -> LocalNotificationHelper.CHANNEL_ANNOUNCEMENTS
                else -> LocalNotificationHelper.CHANNEL_MESSAGES
            }
            val title = when (type) {
                "CALL" -> "Incoming call from $sender"
                "ANNOUNCEMENT" -> "OUR GANG Announcement"
                else -> sender
            }
            val body = if (prefs.showNotificationPreview) {
                message.data["body"] ?: message.notification?.body ?: "New encrypted activity in OUR GANG"
            } else {
                "New private activity in OUR GANG"
            }
            LocalNotificationHelper.showNotification(applicationContext, dedupKey, channel, title, body)
        }
    }
}
