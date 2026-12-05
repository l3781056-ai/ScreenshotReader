package com.example.screenshotreader

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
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

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Settings.canDrawOverlays(this)) {
            startFloatingFlow()
        } else {
            Toast.makeText(this, "尚未開啟懸浮視窗權限", Toast.LENGTH_SHORT).show()
        }
    }

    private val notifForFloatLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) requestScreenCapture()
        else Toast.makeText(this, "請允許通知權限以啟動懸浮窗服務", Toast.LENGTH_SHORT).show()
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            try {
                val intent = Intent(this, FloatingReaderService::class.java).apply {
                    putExtra(FloatingReaderService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(FloatingReaderService.EXTRA_DATA, result.data)
                }
                ContextCompat.startForegroundService(this, intent)
                tvStatus.text = "狀態：懸浮「框讀」按鈕已啟動（若看不到請檢查小米「其他權限→顯示懸浮窗」）"
            } catch (e: Exception) {
                tvStatus.text = "啟動懸浮服務失敗：${e.message}"
            }
        } else {
            tvStatus.text = "狀態：未授權螢幕擷取 (code=${result.resultCode})"
            Toast.makeText(this, "未授權螢幕擷取，無法啟動懸浮窗選", Toast.LENGTH_SHORT).show()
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
        val btnFloating = findViewById<Button>(R.id.btnFloating)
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

        btnFloating.setOnClickListener {
            startFloatingFlow()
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
            sendBroadcast(Intent(FloatingReaderService.ACTION_STOP_SPEECH).setPackage(packageName))
        }
    }

    private fun startFloatingFlow() {
        if (!Settings.canDrawOverlays(this)) {
            tvStatus.text = "狀態：缺少懸浮視窗權限，正在前往設定..."
            Toast.makeText(this, "請先開啟「顯示在其他應用程式上層」權限", Toast.LENGTH_LONG).show()
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            overlayPermissionLauncher.launch(intent)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            tvStatus.text = "狀態：正在請求通知權限..."
            notifForFloatLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        tvStatus.text = "狀態：已取得懸浮權限，正在請求螢幕擷取..."
        requestScreenCapture()
    }

    private fun requestScreenCapture() {
        try {
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            screenCaptureLauncher.launch(mpm.createScreenCaptureIntent())
        } catch (e: Exception) {
            tvStatus.text = "無法開啟螢幕擷取授權：${e.message}"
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
