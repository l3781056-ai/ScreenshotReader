package com.example.screenshotreader

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.util.Locale
import kotlin.math.abs

class FloatingReaderService : Service() {

    companion object {
        const val CHANNEL_ID = "floating_reader_channel"
        const val NOTIF_ID = 1002
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"
        const val ACTION_STOP_SPEECH = "com.example.screenshotreader.FLOAT_STOP_SPEECH"
        const val ACTION_STOP_SERVICE = "com.example.screenshotreader.FLOAT_STOP_SERVICE"
    }

    private lateinit var windowManager: WindowManager
    private var floatingView: TextView? = null
    private var floatingParams: WindowManager.LayoutParams? = null
    private var selectionView: SelectionOverlayView? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var screenWidth = 1080
    private var screenHeight = 1920
    private var screenDensity = 320

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private val handler = Handler(Looper.getMainLooper())
    private val recognizer by lazy {
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
    }

    private val controlReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_STOP_SPEECH -> tts?.stop(); ScreenReaderAccessibilityService.stopReading()
                ACTION_STOP_SERVICE -> stopSelf()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        initScreenMetrics()
        createNotificationChannel()

        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }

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

        showFloatingButton()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)

        if (resultCode == Activity.RESULT_OK && data != null && mediaProjection == null) {
            val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mpm.getMediaProjection(resultCode, data)
            mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    handler.post { stopSelf() }
                }
            }, handler)
            setupVirtualDisplay()
        }
        return START_NOT_STICKY
    }

    private fun initScreenMetrics() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            screenWidth = bounds.width()
            screenHeight = bounds.height()
            screenDensity = resources.displayMetrics.densityDpi
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            screenWidth = metrics.widthPixels
            screenHeight = metrics.heightPixels
            screenDensity = metrics.densityDpi
        }
    }

    private fun setupVirtualDisplay() {
        imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "FloatingReaderCapture",
            screenWidth,
            screenHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader!!.surface,
            null,
            handler
        )
    }

    private fun showFloatingButton() {
        val btn = TextView(this).apply {
            text = "框讀"
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            val bg = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#CC1976D2"))
                setStroke(3, Color.WHITE)
            }
            background = bg
            contentDescription = "框選螢幕區域朗讀，長按關閉"
        }

        val sizePx = (58 * resources.displayMetrics.density).toInt()
        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth - sizePx - 24
            y = screenHeight / 3
        }

        var initialX = 0
        var initialY = 0
        var touchX = 0f
        var touchY = 0f
        var isDragging = false
        var isLongPressed = false
        var longPressRunnable: Runnable? = null

        btn.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    isDragging = false
                    isLongPressed = false
                    longPressRunnable = Runnable {
                        if (!isDragging) {
                            isLongPressed = true
                            tts?.stop(); ScreenReaderAccessibilityService.stopReading()
                            Toast.makeText(this, "已關閉懸浮窗", Toast.LENGTH_SHORT).show()
                            stopSelf()
                        }
                    }
                    handler.postDelayed(longPressRunnable!!, 650)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 12 || abs(dy) > 12) {
                        isDragging = true
                        longPressRunnable?.let { handler.removeCallbacks(it) }
                        params.x = initialX + dx
                        params.y = initialY + dy
                        windowManager.updateViewLayout(btn, params)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    longPressRunnable?.let { handler.removeCallbacks(it) }
                    if (!isDragging && !isLongPressed) {
                        if (!ScreenReaderAccessibilityService.readScreenNow()) { openSelectionOverlay() }
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    longPressRunnable?.let { handler.removeCallbacks(it) }
                    true
                }
                else -> false
            }
        }

        floatingView = btn
        floatingParams = params
        try {
            windowManager.addView(btn, params)
            Toast.makeText(this, "「框讀」懸浮球已啟動", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "無法顯示懸浮球：${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun if (!ScreenReaderAccessibilityService.readScreenNow()) { openSelectionOverlay() } {
        if (selectionView != null) return
        floatingView?.visibility = View.GONE

        val overlay = SelectionOverlayView(this) { rect ->
            closeSelectionOverlay()
            if (rect != null && rect.width() > 20 && rect.height() > 20) {
                handler.postDelayed({ captureAndReadRect(rect) }, 140)
            } else {
                floatingView?.visibility = View.VISIBLE
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        selectionView = overlay
        windowManager.addView(overlay, params)
    }

    private fun closeSelectionOverlay() {
        selectionView?.let {
            try { windowManager.removeView(it) } catch (_: Exception) {}
        }
        selectionView = null
    }

    private fun captureAndReadRect(rect: Rect) {
        val reader = imageReader
        if (reader == null) {
            floatingView?.visibility = View.VISIBLE
            return
        }

        val image = reader.acquireLatestImage()
        if (image == null) {
            handler.postDelayed({
                val retryImg = reader.acquireLatestImage()
                if (retryImg != null) {
                    processCapturedImage(retryImg, rect)
                } else {
                    floatingView?.visibility = View.VISIBLE
                    Toast.makeText(this, "尚未取得螢幕畫面，請再試一次", Toast.LENGTH_SHORT).show()
                }
            }, 100)
            return
        }
        processCapturedImage(image, rect)
    }

    private fun processCapturedImage(image: android.media.Image, rect: Rect) {
        try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * screenWidth

            val fullBitmap = Bitmap.createBitmap(
                screenWidth + rowPadding / pixelStride,
                screenHeight,
                Bitmap.Config.ARGB_8888
            )
            fullBitmap.copyPixelsFromBuffer(buffer)
            image.close()

            val left = rect.left.coerceIn(0, screenWidth - 1)
            val top = rect.top.coerceIn(0, screenHeight - 1)
            val right = rect.right.coerceIn(left + 1, screenWidth)
            val bottom = rect.bottom.coerceIn(top + 1, screenHeight)

            val cropped = Bitmap.createBitmap(fullBitmap, left, top, right - left, bottom - top)
            fullBitmap.recycle()

            floatingView?.visibility = View.VISIBLE

            val inputImage = InputImage.fromBitmap(cropped, 0)
            recognizer.process(inputImage)
                .addOnSuccessListener { result ->
                    val text = TextSortHelper.formatText(result, cropped.height, filterTopBar = false)
                    cropped.recycle()
                    if (text.isNotEmpty() && ttsReady) {
                        text.chunked(3500).forEachIndexed { index, chunk ->
                            val mode = if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
                            tts?.speak(chunk, mode, null, "float_${System.currentTimeMillis()}_$index")
                        }
                    } else if (ttsReady) {
                        tts?.speak("框選區域沒有偵測到文字", TextToSpeech.QUEUE_FLUSH, null, "float_empty")
                    }
                }
                .addOnFailureListener {
                    cropped.recycle()
                }
        } catch (_: Exception) {
            try { image.close() } catch (_: Exception) {}
            floatingView?.visibility = View.VISIBLE
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "懸浮窗選朗讀服務",
            NotificationManager.IMPORTANCE_LOW
        )
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(channel)
    }

    private fun buildNotification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setContentTitle("浩川朗讀懸浮窗運行中")
        .setContentText("點擊「框讀」懸浮球即可框選螢幕文字朗讀")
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
            "關閉懸浮窗",
            PendingIntent.getBroadcast(
                this, 2,
                Intent(ACTION_STOP_SERVICE).setPackage(packageName),
                PendingIntent.FLAG_IMMUTABLE
            )
        )
        .build()

    override fun onDestroy() {
        closeSelectionOverlay()
        floatingView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        try { unregisterReceiver(controlReceiver) } catch (_: Exception) {}
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private class SelectionOverlayView(
        context: Context,
        private val onSelected: (Rect?) -> Unit
    ) : View(context) {

        private val dimPaint = Paint().apply { color = Color.parseColor("#44000000") }
        private val borderPaint = Paint().apply {
            color = Color.parseColor("#FF2196F3")
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        private val fillPaint = Paint().apply {
            color = Color.parseColor("#222196F3")
            style = Paint.Style.FILL
        }
        private val hintPaint = Paint().apply {
            color = Color.WHITE
            textSize = 44f
            textAlign = Paint.Align.CENTER
            isAntiAlias = true
        }

        private var startX = 0f
        private var startY = 0f
        private var endX = 0f
        private var endY = 0f
        private var isDrawing = false

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
            if (!isDrawing) {
                canvas.drawText("請拖曳框選要朗讀的區域（輕點取消）", width / 2f, height * 0.15f, hintPaint)
            } else {
                val left = minOf(startX, endX)
                val top = minOf(startY, endY)
                val right = maxOf(startX, endX)
                val bottom = maxOf(startY, endY)
                canvas.drawRect(left, top, right, bottom, fillPaint)
                canvas.drawRect(left, top, right, bottom, borderPaint)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.rawX
                    startY = event.rawY
                    endX = startX
                    endY = startY
                    isDrawing = true
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    endX = event.rawX
                    endY = event.rawY
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val left = minOf(startX, endX).toInt()
                    val top = minOf(startY, endY).toInt()
                    val right = maxOf(startX, endX).toInt()
                    val bottom = maxOf(startY, endY).toInt()
                    isDrawing = false
                    if (right - left > 20 && bottom - top > 20) {
                        onSelected(Rect(left, top, right, bottom))
                    } else {
                        onSelected(null)
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }
}
