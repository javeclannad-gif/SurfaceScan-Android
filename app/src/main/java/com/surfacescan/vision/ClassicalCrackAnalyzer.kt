package com.surfacescan

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.max
import kotlin.math.min

/**
 * Classical crack-like line candidate detector.
 *
 * It deliberately reports geometric candidates, not confirmed cracks. Thresholds are
 * conservative starting points and must be tuned against a labelled image set.
 */
internal class ClassicalCrackAnalyzer {
    fun analyze(bitmap: Bitmap): List<Box> {
        val rgba = Mat()
        val gray = Mat()
        val enhanced = Mat()
        val blurred = Mat()
        val edges = Mat()
        val closed = Mat()
        val hierarchy = Mat()
        val contours = ArrayList<MatOfPoint>()
        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            val clahe = Imgproc.createCLAHE(2.0, Size(8.0, 8.0))
            clahe.apply(gray, enhanced)
            Imgproc.GaussianBlur(enhanced, blurred, Size(3.0, 3.0), 0.0)
            Imgproc.Canny(blurred, edges, 42.0, 126.0)
            val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0))
            Imgproc.morphologyEx(edges, closed, Imgproc.MORPH_CLOSE, kernel)
            Imgproc.findContours(closed, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE)

            val results = ArrayList<Box>()
            val imageArea = bitmap.width.toDouble() * bitmap.height
            for (contour in contours) {
                val area = Imgproc.contourArea(contour)
                val rect = Imgproc.boundingRect(contour)
                val longSide = max(rect.width, rect.height).toDouble()
                val shortSide = min(rect.width, rect.height).toDouble()
                if (longSide < 18.0 || shortSide < 1.0) continue
                val aspect = longSide / shortSide
                val boxArea = rect.width.toDouble() * rect.height
                val fill = if (boxArea <= 0.0) 1.0 else area / boxArea
                if (aspect < 2.4 || fill > 0.82 || area > imageArea * 0.025) continue

                // This is a geometric ranking score, not a probability or model confidence.
                val score = ((aspect / 8.0).coerceIn(0.0, 0.65) +
                    (longSide / max(bitmap.width, bitmap.height) * 0.35)).toFloat().coerceIn(0.1f, 0.85f)
                val sx = 640f / bitmap.width
                val sy = 640f / bitmap.height
                results += Box(
                    rect.x * sx,
                    rect.y * sy,
                    (rect.x + rect.width) * sx,
                    (rect.y + rect.height) * sy,
                    score,
                    0,
                    CandidateSource.CLASSICAL
                )
                if (results.size >= 18) break
            }
            return results
        } finally {
            contours.forEach { it.release() }
            rgba.release(); gray.release(); enhanced.release(); blurred.release()
            edges.release(); closed.release(); hierarchy.release()
        }
    }
}
