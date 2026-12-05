package com.example.screenshotreader

import com.google.mlkit.vision.text.Text
import kotlin.math.abs

object TextSortHelper {
    fun formatText(visionText: Text, imageHeight: Int): String {
        val validLines = visionText.textBlocks
            .flatMap { it.lines }
            .filter { line ->
                val box = line.boundingBox ?: return@filter false
                if (line.text.isBlank()) return@filter false
                if (imageHeight > 0 && box.centerY() < imageHeight * 0.05f) return@filter false
                true
            }

        if (validLines.isEmpty()) return ""

        // 1. 依字體高度由小而大排序，相差 15% 以內視為同一種大小
        val sortedBySize = validLines.sortedBy { it.boundingBox!!.height() }
        val sizeGroups = mutableListOf<MutableList<Text.Line>>()
        var baseHeight = 0

        for (line in sortedBySize) {
            val h = line.boundingBox!!.height().coerceAtLeast(1)
            if (sizeGroups.isEmpty() || h > baseHeight * 1.15f) {
                sizeGroups.add(mutableListOf(line))
                baseHeight = h
            } else {
                sizeGroups.last().add(line)
            }
        }

        // 2. 各字級群組內：先由上而下分列，同一列內嚴格由左而右
        val output = mutableListOf<String>()
        for (group in sizeGroups) {
            val sortedY = group.sortedBy { it.boundingBox!!.centerY() }
            val rows = mutableListOf<MutableList<Text.Line>>()
            var rowCenterY = 0f
            var rowHeight = 0f

            for (line in sortedY) {
                val box = line.boundingBox!!
                val cy = box.centerY().toFloat()
                val h = box.height().coerceAtLeast(1).toFloat()

                if (rows.isEmpty() || abs(cy - rowCenterY) > rowHeight * 0.55f) {
                    rows.add(mutableListOf(line))
                    rowCenterY = cy
                    rowHeight = h
                } else {
                    rows.last().add(line)
                    rowCenterY = rows.last().map { it.boundingBox!!.centerY() }.average().toFloat()
                }
            }

            for (row in rows) {
                val rowText = row.sortedBy { it.boundingBox!!.left }
                    .joinToString(" ") { it.text.trim() }
                if (rowText.isNotBlank()) output.add(rowText)
            }
        }

        return output.joinToString("\n")
    }
}
