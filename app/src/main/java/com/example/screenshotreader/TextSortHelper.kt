package com.example.screenshotreader

import com.google.mlkit.vision.text.Text

object TextSortHelper {
    fun formatText(visionText: Text, imageHeight: Int, filterTopBar: Boolean = true): String {
        val validLines = visionText.textBlocks
            .flatMap { it.lines }
            .filter { line ->
                val box = line.boundingBox ?: return@filter false
                if (line.text.isBlank()) return@filter false
                if (filterTopBar && imageHeight > 0 && box.centerY() < imageHeight * 0.05f) return@filter false
                true
            }

        if (validLines.isEmpty()) return ""

        val sortedY = validLines.sortedBy { it.boundingBox!!.centerY() }
        val rows = mutableListOf<MutableList<Text.Line>>()
        var rowTop = 0
        var rowBottom = 0

        for (line in sortedY) {
            val box = line.boundingBox!!
            if (rows.isEmpty()) {
                rows.add(mutableListOf(line))
                rowTop = box.top
                rowBottom = box.bottom
            } else {
                val overlap = minOf(rowBottom, box.bottom) - maxOf(rowTop, box.top)
                val minH = minOf(rowBottom - rowTop, box.height()).coerceAtLeast(1)
                if (overlap > minH * 0.4f) {
                    rows.last().add(line)
                } else {
                    rows.add(mutableListOf(line))
                    rowTop = box.top
                    rowBottom = box.bottom
                }
            }
        }

        return rows.mapNotNull { row ->
            val rowText = row.sortedBy { it.boundingBox!!.left }
                .joinToString(" ") { it.text.trim() }
            rowText.ifBlank { null }
        }.joinToString("\n")
    }
}
