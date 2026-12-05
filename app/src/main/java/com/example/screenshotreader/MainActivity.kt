package com.example.screenshotreader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var btnToggle: Button
    private var tts: TextToSpeech? = null
    private var isServiceRunning = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val allGranted = grants.values.all { it }
        if (allGranted) {
            startScreenshotService()
        } else {
            Toast.makeText(this, "請允許讀取圖片與通知權限，才能自動朗讀截圖", Toast.LENGTH_LONG).show()
        }
    }

    private val pickImageLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        uri?.let { recognizeAndSpeak(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        btnToggle = findViewById(R.id.btnToggleService)
        val btnPick = findViewById<Button>(R.id.btnPickImage)
        val btnStop = findViewById<Button>(R.id.btnStopSpeech)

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

        btnToggle.setOnClickListener {
            if (isServiceRunning) {
                stopService(Intent(this, ScreenshotService::class.java))
                isServiceRunning = false
                updateUi()
            } else {
                checkPermissionsAndStart()
            }
        }

        btnPick.setOnClickListener {
            pickImageLauncher.launch("image/*")
        }

        btnStop.setOnClickListener {
            tts?.stop()
            sendBroadcast(Intent(ScreenshotService.ACTION_STOP_SPEECH).setPackage(packageName))
        }
    }

    private fun checkPermissionsAndStart() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_MEDIA_IMAGES)
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        }

        if (needed.isEmpty()) {
            startScreenshotService()
        } else {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun startScreenshotService() {
        val intent = Intent(this, ScreenshotService::class.java)
        ContextCompat.startForegroundService(this, intent)
        isServiceRunning = true
        updateUi()
    }

    private fun updateUi() {
        if (isServiceRunning) {
            tvStatus.text = "狀態：背景監聽截圖中（截圖後將自動朗讀）"
            btnToggle.text = "停止截圖自動朗讀"
        } else {
            tvStatus.text = "狀態：尚未啟動自動監聽"
            btnToggle.text = "啟動截圖自動朗讀"
        }
    }

    private fun recognizeAndSpeak(uri: Uri) {
        val image = InputImage.fromFilePath(this, uri)
        val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        recognizer.process(image)
            .addOnSuccessListener { result ->
                val text = TextSortHelper.formatText(result, image.height)
                if (text.isNotEmpty()) {
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "manual_read")
                } else {
                    tts?.speak("這張圖片裡沒有偵測到文字", TextToSpeech.QUEUE_FLUSH, null, "manual_empty")
                }
            }
            .addOnFailureListener {
                Toast.makeText(this, "圖片辨識失敗：${it.message}", Toast.LENGTH_SHORT).show()
            }
    }

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
    }
}
