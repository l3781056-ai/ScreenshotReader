package com.example.screenshotreader

import android.accessibilityservice.AccessibilityService
import android.speech.tts.TextToSpeech
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.Locale

class ScreenReaderAccessibilityService : AccessibilityService(), TextToSpeech.OnInitListener {

    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    companion object {
        var instance: ScreenReaderAccessibilityService? = null

        fun readScreenNow(): Boolean {
            val service = instance ?: return false
            service.speakCurrentScreen()
            return true
        }

        fun stopReading() {
            instance?.tts?.stop()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        tts = TextToSpeech(this, this)
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.TRADITIONAL_CHINESE
            isTtsReady = true
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {
        tts?.stop()
    }

    fun speakCurrentScreen() {
        if (!isTtsReady) return
        val root = rootInActiveWindow ?: return
        val collected = mutableListOf<String>()
        collectTextNodes(root, collected)
        val fullText = collected
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString("，")

        if (fullText.isNotEmpty()) {
            tts?.stop()
            tts?.speak(fullText, TextToSpeech.QUEUE_FLUSH, null, "screen_read")
        }
    }

    private fun collectTextNodes(node: AccessibilityNodeInfo?, out: MutableList<String>) {
        if (node == null || !node.isVisibleToUser) return
        val text = node.text?.toString()
        val desc = node.contentDescription?.toString()
        if (!text.isNullOrBlank()) {
            out.add(text)
        } else if (!desc.isNullOrBlank()) {
            out.add(desc)
        }
        for (i in 0 until node.childCount) {
            collectTextNodes(node.getChild(i), out)
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        instance = null
        super.onDestroy()
    }
}
