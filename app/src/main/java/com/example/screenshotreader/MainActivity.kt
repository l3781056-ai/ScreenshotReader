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
import androidx.core.content.FileProvider
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.io.File
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var tvStatus: TextView
    private lateinit var btnToggle: Button
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var isServiceRunning = false
    private var photoUri: Uri? = null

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
        uri?.let { recognizeAndSpeak(it, filterTopBar = true) }
    }

    private val takePhotoLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success: Boolean ->
        if (success) {
            photoUri?.let { recognizeAndSpeak(it, filterTopBar = false) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        btnToggle = findViewById(R.id.btnToggleService)
        val btnTakePhoto = findViewById<Button>(R.id.btnTakePhoto)
        val btnPick = findViewById<Button>(R.id.btnPickImage)
        val btnStop = findViewById<Button>(R.id.btnStopSpeech)

        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale.TRADITIONAL_CHINESE)
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.language = Locale.getDefault()
                }
                tts?.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                ttsReady = true
                val prefs = getSharedPreferences("app_prefs", MODE_PRIVATE)
                if (!prefs.getBoolean("welcomed", false)) {
                    prefs.edit().putBoolean("welcomed", true).apply()
                    tts?.speak("歡迎使用浩川朗讀", TextToSpeech.QUEUE_FLUSH, null, "welcome_msg")
                }
            } else {
                Toast.makeText(this, "語音引擎初始化失敗 ($status)", Toast.LENGTH_LONG).show()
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

        btnTakePhoto.setOnClickListener {
            val file = File(cacheDir, "camera_capture.jpg")
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            photoUri = uri
            takePhotoLauncher.launch(uri)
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

    private fun speakText(text: String) {
        if (!ttsReady) {
            Toast.makeText(this, "語音引擎尚未就緒，請稍候再試", Toast.LENGTH_SHORT).show()
            return
        }
        val chunks = text.chunked(3500)
        chunks.forEachIndexed { index, chunk ->
            val mode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val ret = tts?.speak(chunk, mode, null, "manual_$index")
            if (ret == TextToSpeech.ERROR) {
                Toast.makeText(this, "語音播放失敗", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun recognizeAndSpeak(uri: Uri, filterTopBar: Boolean) {
        tvStatus.text = "狀態：正在辨識圖片..."
        val image = InputImage.fromFilePath(this, uri)
        val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        recognizer.process(image)
            .addOnSuccessListener { result ->
                val text = TextSortHelper.formatText(result, image.height, filterTopBar)
                if (text.isNotEmpty()) {
                    tvStatus.text = "辨識成功（${text.length}字）：\n${text.take(80)}"
                    speakText(text)
                } else {
                    tvStatus.text = "狀態：這張圖片裡沒有偵測到文字"
                    speakText("這張圖片裡沒有偵測到文字")
                }
            }
            .addOnFailureListener {
                tvStatus.text = "圖片辨識失敗：${it.message}"
                Toast.makeText(this, "圖片辨識失敗：${it.message}", Toast.LENGTH_SHORT).show()
            }
    }

    override fun onDestroy() {
        tts?.shutdown()
        super.onDestroy()
    }
}
