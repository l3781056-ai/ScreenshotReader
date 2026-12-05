package com.example.screenshotreader

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.util.Locale

class ScreenshotService : Service() {

    companion object {
        const val CHANNEL_ID = "screenshot_reader_channel"
        const val NOTIF_ID = 1001
        const val ACTION_STOP_SPEECH = "com.example.screenshotreader.STOP_SPEECH"
        const val ACTION_STOP_SERVICE = "com.example.screenshotreader.STOP_SERVICE"
    }

    private var tts: TextToSpeech? = null
    private var observer: ContentObserver? = null
    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }
    private var lastProcessedId: Long = -1L
    private var lastProcessedTime: Long = 0L

    private val controlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_STOP_SPEECH -> tts?.stop()
                ACTION_STOP_SERVICE -> stopSelf()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIF_ID, buildNotification())

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.TRADITIONAL_CHINESE
                tts?.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
            }
        }

        val filter = IntentFilter().apply {
            addAction(ACTION_STOP_SPEECH)
            addAction(ACTION_STOP_SERVICE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(controlReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(controlReceiver, filter)
        }

        observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                super.onChange(selfChange, uri)
                Handler(Looper.getMainLooper()).postDelayed({ checkLatestScreenshot() }, 500)
            }
        }
        contentResolver.registerContentObserver(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            true,
            observer!!
        )
    }

    private fun checkLatestScreenshot() {
        val projection = mutableListOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.DATA
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Images.Media.RELATIVE_PATH)
                add(MediaStore.Images.Media.IS_PENDING)
            }
        }.toTypedArray()

        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"
        contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            sortOrder
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return

            val id = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID))
            val dateAdded = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED))
            val dataPath = cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATA)) ?: ""
            val relPath = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.Images.Media.RELATIVE_PATH)) ?: ""
            } else ""
            val isPending = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cursor.getInt(cursor.getColumnIndexOrThrow(MediaStore.Images.Media.IS_PENDING))
            } else 0

            val nowSec = System.currentTimeMillis() / 1000
            if (isPending != 0) return
            if (nowSec - dateAdded > 10) return
            if (id == lastProcessedId) return
            if (System.currentTimeMillis() - lastProcessedTime < 2500) return

            val isScreenshot = dataPath.contains("Screenshot", ignoreCase = true) ||
                relPath.contains("Screenshot", ignoreCase = true)
            if (!isScreenshot) return

            lastProcessedId = id
            lastProcessedTime = System.currentTimeMillis()

            val imageUri = Uri.withAppendedPath(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                id.toString()
            )
            processImageUri(imageUri)
        }
    }

    private fun processImageUri(uri: Uri) {
        try {
            val image = InputImage.fromFilePath(this, uri)
            recognizer.process(image)
                .addOnSuccessListener { result ->
                    val text = TextSortHelper.formatText(result, image.height)
                    if (text.isNotEmpty()) {
                        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ss_${System.currentTimeMillis()}")
                    }
                }
        } catch (_: Exception) {
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "截圖自動朗讀服務",
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setContentTitle("截圖自動朗讀運行中")
        .setContentText("截圖後將自動辨識並唸出畫面文字")
        .setSmallIcon(android.R.drawable.ic_btn_speak_now)
        .setOngoing(true)
        .addAction(
            android.R.drawable.ic_media_pause,
            "停止語音",
            PendingIntent.getBroadcast(
                this, 1,
                Intent(ACTION_STOP_SPEECH).setPackage(packageName),
                PendingIntent.FLAG_IMMUTABLE
            )
        )
        .addAction(
            android.R.drawable.ic_menu_close_clear_cancel,
            "關閉監聽",
            PendingIntent.getBroadcast(
                this, 2,
                Intent(ACTION_STOP_SERVICE).setPackage(packageName),
                PendingIntent.FLAG_IMMUTABLE
            )
        )
        .build()

    override fun onDestroy() {
        observer?.let { contentResolver.unregisterContentObserver(it) }
        try { unregisterReceiver(controlReceiver) } catch (_: Exception) {}
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
