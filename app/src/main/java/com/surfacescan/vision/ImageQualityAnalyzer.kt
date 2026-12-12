package com.surfacescan

import android.graphics.Bitmap
import kotlin.math.abs

/**
 * Lightweight on-device capture-quality checks. These warnings do not block analysis:
 * they tell the user when blur or lighting may reduce the reliability of visual findings.
 */
internal class ImageQualityAnalyzer {
    fun analyze(bitmap: Bitmap): ImageQuality {
        val sampleWidth = 128
        val sampleHeight = (bitmap.height.toFloat() / bitmap.width * sampleWidth)
            .toInt().coerceIn(1, 128)
        val sample = Bitmap.createScaledBitmap(bitmap, sampleWidth, sampleHeight, true)
        val pixels = IntArray(sampleWidth * sampleHeight)
        sample.getPixels(pixels, 0, sampleWidth, 0, 0, sampleWidth, sampleHeight)
        sample.recycle()

        val gray = IntArray(pixels.size)
        var sum = 0L
        for (i in pixels.indices) {
            val p = pixels[i]
            val y = (77 * ((p shr 16) and 255) + 150 * ((p shr 8) and 255) + 29 * (p and 255)) shr 8
            gray[i] = y
            sum += y
        }
        val brightness = sum.toDouble() / gray.size
        var laplacianSum = 0.0
        var laplacianSquared = 0.0
        var samples = 0
        for (y in 1 until sampleHeight - 1) {
            for (x in 1 until sampleWidth - 1) {
                val i = y * sampleWidth + x
                val lap = (4 * gray[i] - gray[i - 1] - gray[i + 1] -
                    gray[i - sampleWidth] - gray[i + sampleWidth]).toDouble()
                laplacianSum += lap
                laplacianSquared += lap * lap
                samples++
            }
        }
        val mean = if (samples == 0) 0.0 else laplacianSum / samples
        val sharpness = if (samples == 0) 0.0 else laplacianSquared / samples - mean * mean
        val warnings = mutableListOf<String>()
        if (brightness < 42.0) warnings += "Low light"
        if (brightness > 224.0) warnings += "Very bright or overexposed"
        if (sharpness < 22.0) warnings += "Possible blur"
        val summary = if (warnings.isEmpty()) "No major quality warning detected" else warnings.joinToString(", ")
        return ImageQuality(brightness, sharpness, warnings, summary)
    }
}

internal data class ImageQuality(
    val averageBrightness: Double,
    val sharpnessVariance: Double,
    val warnings: List<String>,
    val summary: String
)
