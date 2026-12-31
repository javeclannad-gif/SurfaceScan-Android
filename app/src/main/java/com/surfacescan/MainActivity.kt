package com.surfacescan

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.app.AlertDialog
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private lateinit var preview: PreviewView
    private lateinit var overlay: DetectionOverlay
    private lateinit var status: TextView
    private lateinit var countText: TextView
    private lateinit var scanButton: TextView
    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var scanning = true
    private var latestDetectionSummary = "No scan results are available yet."
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var frameBusy = false
    private val scanLock = Any()
    private var analyzedFrames = 0
    private val scanFindings = linkedMapOf<Int, Pair<Int, Float>>()
    private val defectNames = listOf("Crack-like line", "Peeling paint", "Staining / discoloration", "Dark clustered spotting", "Rough / uneven texture")

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else updateStatus("Camera permission is required")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildInterface()
        updateStatus("Basic visual scanner ready • Live inspection")
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else permission.launch(Manifest.permission.CAMERA)
    }

    private fun buildInterface() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setBackgroundColor(0xFF10070B.toInt())
            fitsSystemWindows = true
        }

        // Compact identity and status header.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(17), dp(14), dp(17), dp(13))
            background = panel(0xFF211017.toInt(), 0xFF542333.toInt(), 1, 20)
            elevation = dp(3).toFloat()
        }
        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brand = TextView(this).apply {
            text = "SURFACE / SCAN"
            textSize = 20f
            letterSpacing = .055f
            typeface = Typeface.create("serif", Typeface.BOLD)
            setTextColor(0xFFFFF1F4.toInt())
        }
        brandRow.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        val live = TextView(this).apply {
            text = "●  LIVE"
            textSize = 10f
            letterSpacing = .08f
            typeface = Typeface.create("serif", Typeface.BOLD)
            setTextColor(0xFFFF718A.toInt())
            setPadding(dp(11), dp(7), dp(11), dp(7))
            background = panel(0x332D101B, 0xFF8F304B.toInt(), 1, 30)
        }
        brandRow.addView(live)
        header.addView(brandRow)
        status = TextView(this).apply {
            text = "Preparing camera…"
            textSize = 12f
            setTextColor(0xFFCBAEB7.toInt())
            setPadding(0, dp(7), 0, 0)
        }
        header.addView(status)
        root.addView(header, LinearLayout.LayoutParams(-1, -2))

        // A dedicated camera stage keeps the live image clear of the controls.
        val stage = FrameLayout(this).apply {
            background = panel(0xFF1A0D13.toInt(), 0xFF713047.toInt(), 1, 22)
            clipToOutline = true
            elevation = dp(2).toFloat()
        }
        preview = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
        overlay = DetectionOverlay(this)
        stage.addView(preview, FrameLayout.LayoutParams(-1, -1))
        stage.addView(overlay, FrameLayout.LayoutParams(-1, -1))

        val stageLabel = TextView(this).apply {
            text = "SURFACE VIEW  /  LIVE ANALYSIS"
            textSize = 9f
            letterSpacing = .12f
            typeface = Typeface.create("serif", Typeface.BOLD)
            setTextColor(0xFFFFDDE5.toInt())
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = panel(0xCC1B0B12.toInt(), 0x668F304B, 1, 9)
        }
        val labelParams = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START)
        labelParams.setMargins(dp(11), dp(11), 0, 0)
        stage.addView(stageLabel, labelParams)
        val aimHint = TextView(this).apply {
            text = "Keep the surface inside the frame"
            textSize = 11f
            setTextColor(0xFFFBEAF0.toInt())
            setPadding(dp(10), dp(7), dp(10), dp(7))
            background = panel(0xCC1B0B12.toInt(), 0x668F304B, 1, 9)
        }
        val hintParams = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        hintParams.setMargins(dp(10), 0, dp(10), dp(11))
        stage.addView(aimHint, hintParams)
        root.addView(stage, LinearLayout.LayoutParams(-1, 0, 1f).apply {
            topMargin = dp(12)
            bottomMargin = dp(12)
        })

        // One compact result strip, not a large panel over the camera.
        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(15), dp(11), dp(15), dp(11))
            background = panel(0xFF211017.toInt(), 0xFF542333.toInt(), 1, 16)
        }
        val summaryCopy = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val summaryTitle = TextView(this).apply {
            text = "INSPECTION STATUS"
            textSize = 9f
            letterSpacing = .13f
            typeface = Typeface.create("serif", Typeface.BOLD)
            setTextColor(0xFFB98A99.toInt())
        }
        summaryCopy.addView(summaryTitle)
        val summaryHint = TextView(this).apply {
            text = "Candidate regions appear in the camera view"
            textSize = 11f
            setTextColor(0xFFE9D4DB.toInt())
            setPadding(0, dp(3), 0, 0)
        }
        summaryCopy.addView(summaryHint)
        summary.addView(summaryCopy, LinearLayout.LayoutParams(0, -2, 1f))
        countText = TextView(this).apply {
            text = "0"
            textSize = 25f
            typeface = Typeface.create("serif", Typeface.BOLD)
            setTextColor(0xFFFF5574.toInt())
            gravity = Gravity.CENTER
        }
        summary.addView(countText, LinearLayout.LayoutParams(dp(48), -2))
        root.addView(summary, LinearLayout.LayoutParams(-1, -2))

        // Primary action is visually dominant; secondary actions are quieter.
        val captureButton = control("CAPTURE & ANALYZE").apply {
            textSize = 13f
            setTextColor(0xFF1B080E.toInt())
            background = panel(0xFFFF5574.toInt(), 0xFFFF5574.toInt(), 0, 15)
            elevation = dp(2).toFloat()
            setOnClickListener { captureAndAnalyze() }
        }
        root.addView(captureButton, LinearLayout.LayoutParams(-1, dp(52)).apply {
            topMargin = dp(11)
        })

        val secondary = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        val torch = control("FLASHLIGHT")
        torch.setOnClickListener {
            val activeCamera = camera
            if (activeCamera?.cameraInfo?.hasFlashUnit() == true) {
                val enabled = activeCamera.cameraInfo.torchState.value != androidx.camera.core.TorchState.ON
                activeCamera.cameraControl.enableTorch(enabled)
                torch.text = if (enabled) "FLASHLIGHT ON" else "FLASHLIGHT"
            } else updateStatus("Flashlight unavailable on this device")
        }
        scanButton = control("PAUSE SCAN")
        scanButton.setOnClickListener {
            scanning = !scanning
            scanButton.text = if (scanning) "PAUSE SCAN" else "RESUME SCAN"
            if (!scanning) overlay.setBoxes(emptyList())
            updateStatus(if (scanning) "Live inspection resumed" else "Inspection paused")
        }
        val safety = control("SAFETY TIPS")
        safety.setOnClickListener { showSafetyTips() }
        for (button in listOf(torch, scanButton, safety)) {
            secondary.addView(button, LinearLayout.LayoutParams(0, dp(43), 1f).apply {
                marginEnd = if (button === safety) 0 else dp(8)
            })
        }
        root.addView(secondary, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(9)
        })

        applyTimesTypography(root)
        setContentView(root)
    }

    private fun applyTimesTypography(view: View) {
        if (view is TextView) {
            val currentStyle = view.typeface?.style ?: Typeface.NORMAL
            // Android's built-in serif is the closest portable Times-style face
            // without requiring a font download or external dependency.
            view.typeface = Typeface.create("serif", currentStyle)
        } else if (view is android.view.ViewGroup) {
            for (index in 0 until view.childCount) applyTimesTypography(view.getChildAt(index))
        }
    }

    private fun captureAndAnalyze() {
        val capture = imageCapture
        if (capture == null) { updateStatus("Camera capture is still starting. Try again shortly."); return }
        updateStatus("Capturing photo for analysis…")
        val photoFile = File(cacheDir, "inspection-" + System.currentTimeMillis() + ".jpg")
        val options = ImageCapture.OutputFileOptions.Builder(photoFile).build()
        capture.takePicture(options, ContextCompat.getMainExecutor(this), object : ImageCapture.OnImageSavedCallback {
            override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                executor.execute {
                    try {
                        val bitmap = decodeUprightBitmap(photoFile) ?: throw IllegalStateException("Captured image could not be opened.")
                        val sourceWidth = bitmap.width
                        val sourceHeight = bitmap.height
                        val boxes = try {
                            BasicSurfaceDetector.detect(bitmap)
                        } finally {
                            bitmap.recycle()
                            photoFile.delete()
                        }
                        recordScanFrame(boxes)
                        runOnUiThread {
                            overlay.setBoxes(boxes, sourceWidth, sourceHeight); countText.text = boxes.size.toString() + " CANDIDATES"
                            val names = defectNames
                            latestDetectionSummary = if (boxes.isEmpty()) {
                                "Captured photo analysis: no candidate regions detected. This does not prove the surface is defect-free."
                            } else {
                                "Captured photo candidate detections: " + boxes.joinToString { box -> box.displayName(names) + " (" + (box.score * 100).roundToInt() + "% " + box.source + ")" }
                            }
                            updateStatus("PHOTO ANALYSIS COMPLETE • " + boxes.size + " candidate regions")
                            showInspectionReport(boxes)
                        }
                    } catch (error: Exception) { photoFile.delete(); updateStatus("Photo analysis failed: " + (error.message ?: "unknown error")) }
                }
            }
            override fun onError(exception: ImageCaptureException) { photoFile.delete(); updateStatus("Photo capture failed: " + (exception.message ?: "camera error")) }
        })
    }

    private fun showInspectionReport(boxes: List<Box>) {
        val names = defectNames
        val report = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(8))
            setBackgroundColor(0xFF19080D.toInt())
        }
        report.addView(TextView(this).apply {
            text = "SURFACESCAN  /  FIELD REPORT"
            textSize = 11f; letterSpacing = .12f
            typeface = Typeface.create("serif", Typeface.BOLD)
            setTextColor(0xFFFF3658.toInt())
        })
        report.addView(TextView(this).apply {
            text = if (boxes.isEmpty()) "No candidates detected" else "Inspection needs review"
            textSize = 23f; typeface = Typeface.create("serif", Typeface.BOLD)
            setTextColor(0xFFFFF0F2.toInt()); setPadding(0, dp(8), 0, dp(5))
        })
        report.addView(reportText("PHOTO ANALYSIS  •  " + java.text.SimpleDateFormat("dd MMM yyyy, HH:mm", java.util.Locale.getDefault()).format(java.util.Date())))
        report.addView(TextView(this).apply {
            text = boxes.size.toString(); textSize = 42f
            typeface = Typeface.create("serif", Typeface.BOLD)
            setTextColor(0xFFFF3658.toInt()); setPadding(0, dp(16), 0, 0)
        })
        report.addView(reportText("CANDIDATE REGION(S)"))
        if (boxes.isEmpty()) {
            report.addView(reportText("The basic visual rules did not find strong candidate regions in this photo. This does not prove the surface is defect-free."))
        } else {
            boxes.forEach { box ->
                val finding = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = panel(0xFF3A101D.toInt(), 0xFFFF526F.toInt(), 1, 12)
                }
                finding.addView(TextView(this).apply {
                    text = box.displayName(names)
                    textSize = 16f; typeface = Typeface.create("serif", Typeface.BOLD)
                    setTextColor(0xFFFFF0F2.toInt())
                })
                finding.addView(reportText((if (box.source == "AI") "Model output score (not a probability): " else "Visual-indicator score (not a probability): ") + (box.score * 100).roundToInt() + "%"))
                finding.addView(reportText(defectGuidance(box.cls)))
                report.addView(finding, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            }
        }
        report.addView(reportText("BASIC SCAN LIMITATION\nThe names describe visual patterns only: crack-like lines, peeling paint patterns, stains, dark spots, or rough texture. A photo alone cannot confirm the cause, prove that dark spots are mold, or assess structural safety."))
        report.addView(reportText("INTERPRETATION\nThese are automated visual-pattern candidates, not confirmed defects. The indicator score is not a probability, and this tool cannot certify structural safety. A result with zero candidates does not mean the surface is clean or safe."))
        report.addView(reportText("EVALUATION METRICS\nPrecision, recall, F1-score per defect, and mean Average Precision (mAP) must be calculated against a separate labeled ground-truth test set. They cannot be truthfully calculated from one live scan without verified labels. This build does not claim validated accuracy scores."))
        report.addView(reportText("GENERAL SAFETY\nDo not touch, scrape, or disturb suspected mold or unknown materials. Keep clear of unstable surfaces, active leaks, and electrical hazards. Ask a qualified adult or building professional to assess serious or spreading damage."))
        applyTimesTypography(report)
        val scroll = android.widget.ScrollView(this).apply { addView(report) }
        AlertDialog.Builder(this).setView(scroll)
            .setPositiveButton("DONE", null)
            .setNegativeButton("TAKE ANOTHER PHOTO", null)
            .show()
    }

    private fun defectGuidance(category: Int): String = when (category) {
        0 -> "NEXT ACTION • CRACK-LIKE LINE\nPhotograph it from a safe position and monitor whether it changes. If it is wide, growing, diagonal near openings, or accompanied by movement or water intrusion, keep clear and request assessment by a qualified building professional. A photo cannot determine whether it is structural."
        1 -> "NEXT ACTION • PEELING-PAINT PATTERN\nDo not scrape or sand it during this scan. Check whether moisture or a leak may be present and have the cause assessed before any repainting. For older coatings or unknown paint, seek qualified advice before disturbing it."
        2 -> "NEXT ACTION • STAINING / DISCOLORATION\nCheck for a moisture source such as a leak or condensation without touching the area. If staining persists or spreads, arrange an inspection and address the moisture source before cosmetic repairs."
        3 -> "NEXT ACTION • DARK CLUSTERED SPOTTING\nThis is not a mold diagnosis. Do not touch, scrape, brush, or smell the material. If mold is suspected, especially over a large or recurring area, keep clear and ask a qualified adult or remediation professional to assess it and the moisture source."
        4 -> "NEXT ACTION • ROUGH / UNEVEN TEXTURE\nCompare with nearby surfaces and take another photo in even lighting if safe. The pattern may be normal material texture or surface wear; seek an in-person assessment if it is loose, spreading, or associated with cracking or dampness."
        else -> "NEXT ACTION • UNCLASSIFIED PATTERN\nTreat this as an uncertain visual clue. Do not attempt repairs based only on this result; ask a qualified person to inspect it if the area appears damaged or unsafe."
    }

    private fun reportText(value: String): TextView = TextView(this).apply {
        text = value; textSize = 13f
        setTextColor(0xFFF3DDE2.toInt())
        setPadding(0, dp(5), 0, dp(12))
    }

    private fun recordScanFrame(boxes: List<Box>) {
        synchronized(scanLock) {
            analyzedFrames++
            for (box in boxes) {
                val previous = scanFindings[box.cls]
                scanFindings[box.cls] = Pair((previous?.first ?: 0) + 1, max(previous?.second ?: 0f, box.score))
            }
        }
    }

    private fun buildFullScanReport(): String {
        synchronized(scanLock) {
            if (analyzedFrames == 0) {
                return "Completed inspection report: no camera frames were successfully analyzed. No conclusions about surface condition can be made."
            }
            val findings = if (scanFindings.isEmpty()) {
                "No candidate detections were produced across the analyzed frames. This does NOT establish that the surface is defect-free."
            } else {
                scanFindings.entries.joinToString("; ") { (cls, stats) ->
                    "${defectNames.getOrElse(cls) { "Unknown candidate" }} appeared in ${stats.first} detection result(s); highest visual-indicator score ${(stats.second * 100).roundToInt()}%"
                }
            }
            return "Completed inspection session. Analyzed frames: $analyzedFrames. Aggregated candidate findings: $findings. " +
                "These are automated visual candidates, not confirmed defects or a structural safety assessment. " +
                "Provide a cautious plain-language summary, explain limitations, and give safe next steps."
        }
    }

    private fun showSafetyTips() {
        AlertDialog.Builder(this).setTitle("Surface inspection • Safety tips")
            .setMessage("• Keep a safe distance from damaged, unstable, wet, or energized areas.\n\n" +
                "• Do not touch, scrape, smell, or disturb suspected mold or unknown materials.\n\n" +
                "• Do not climb or use ladders in unsafe conditions to capture a better image.\n\n" +
                "• Use good lighting and take multiple views only when safe.\n\n" +
                "• Scan labels describe visual patterns only. A missed detection does not mean a surface is safe.\n\n" +
                "• For structural cracks, active leaks, electrical hazards, or extensive mold, keep clear and contact a qualified professional.")
            .setPositiveButton("GOT IT", null).show()
    }
    private fun control(label: String) = TextView(this).apply {
        text = label; gravity = Gravity.CENTER; textSize = 11f; letterSpacing = .06f
        typeface = Typeface.create("serif", Typeface.BOLD); setTextColor(Color.WHITE)
        background = panel(0xFF3A101D.toInt(), 0xFF8A2942.toInt(), 1, 14)
    }

    private fun panel(fill: Int, stroke: Int, strokeWidth: Int, radius: Int) =
        GradientDrawable().apply {
            setColor(fill); cornerRadius = dp(radius).toFloat()
            if (strokeWidth > 0) setStroke(dp(strokeWidth), stroke)
        }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private fun updateStatus(message: String) {
        if (::status.isInitialized) runOnUiThread { status.text = message }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                val previewUseCase = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
                val stillCapture = ImageCapture.Builder().setTargetResolution(Size(1280, 960))
                    .setTargetRotation(preview.display?.rotation ?: android.view.Surface.ROTATION_0)
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).build()
                imageCapture = stillCapture
                val analysis = ImageAnalysis.Builder().setTargetResolution(Size(640, 480))                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                analysis.setAnalyzer(executor) { image ->
                    if (!scanning || frameBusy) image.close()
                    else {
                        frameBusy = true
                        try {
                            val bitmap = image.toBitmapRgb()
                            val sourceWidth = bitmap.width
                            val sourceHeight = bitmap.height
                            val boxes = try {
                                BasicSurfaceDetector.detect(bitmap)
                            } finally {
                                bitmap.recycle()
                            }
                            recordScanFrame(boxes)
                            runOnUiThread {
                                overlay.setBoxes(boxes, sourceWidth, sourceHeight)
                                countText.text = boxes.size.toString() + " CANDIDATES"
                                val classNames = defectNames
                                latestDetectionSummary = if (boxes.isEmpty()) {
                                    "No candidate visual indicators were found in this frame. This does not prove the surface is defect-free."
                                } else {
                                    "Visual candidates: " + boxes.joinToString { box ->
                                        val score = if (box.source == "AI") "model score " + (box.score * 100).roundToInt() + "%" else "visual clue"
                                        box.displayName(classNames) + " (" + score + ")"
                                    }
                                }
                                if (scanning) status.text = "Basic visual scan • " + boxes.size + " candidate regions"
                            }
                        } catch (e: Exception) {
                            Log.e("SurfaceScan", "Inference failed", e)
                            updateStatus("Visual scan issue • try another photo")
                        } finally {
                            image.close()
                            frameBusy = false
                        }
                    }
                }
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, previewUseCase, stillCapture, analysis)
                updateStatus("Camera ready • Basic offline visual scan")
            } catch (e: Exception) {
                Log.e("SurfaceScan", "Camera setup failed", e)
                updateStatus("Camera error: " + (e.message ?: "unable to start"))
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onDestroy() {
        camera?.cameraControl?.enableTorch(false)
        imageCapture = null
        executor.shutdown()
        super.onDestroy()
    }
}

private fun decodeUprightBitmap(file: File): Bitmap? {
    val decoded = BitmapFactory.decodeFile(file.absolutePath) ?: return null
    val rotation = runCatching { ExifInterface(file).rotationDegrees }.getOrDefault(0)
    if (rotation == 0) return decoded
    val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
    return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
        if (it !== decoded) decoded.recycle()
    }
}

private fun ImageProxy.toBitmapRgb(): Bitmap {
    val w = width; val h = height
    val y = planes[0]; val u = planes[1]; val v = planes[2]
    val output = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val pixels = IntArray(w * h)
    val yy = y.buffer; val uu = u.buffer; val vv = v.buffer
    for (j in 0 until h) for (i in 0 until w) {
        val luminance = (yy.get(j * y.rowStride + i * y.pixelStride).toInt() and 255)
        val chromaU = (uu.get((j / 2) * u.rowStride + (i / 2) * u.pixelStride).toInt() and 255) - 128
        val chromaV = (vv.get((j / 2) * v.rowStride + (i / 2) * v.pixelStride).toInt() and 255) - 128
        val c = max(0, luminance - 16) * 1192
        val red = (c + 1634 * chromaV).shr(10).coerceIn(0, 255)
        val green = (c - 833 * chromaV - 400 * chromaU).shr(10).coerceIn(0, 255)
        val blue = (c + 2066 * chromaU).shr(10).coerceIn(0, 255)
        pixels[j * w + i] = Color.rgb(red, green, blue)
    }
    output.setPixels(pixels, 0, w, 0, 0, w, h)
    val rotation = imageInfo.rotationDegrees
    if (rotation == 0) return output
    val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
    return Bitmap.createBitmap(output, 0, 0, w, h, matrix, true).also {
        if (it !== output) output.recycle()
    }
}

private data class Box(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val score: Float, val cls: Int, val source: String = "AI")

private fun Box.displayName(modelNames: List<String>): String {
    if (source == "basic scan") return modelNames.getOrElse(cls) { "Unclassified visual pattern" }
    return modelNames.getOrElse(cls) { "Unknown candidate" }
}

private object BasicSurfaceDetector {
    /** Appearance-based screening only: labels describe patterns, not proven causes. Peeling paint is a dedicated visual category. */
    fun detect(input: Bitmap): List<Box> {
        val scale = min(512f / input.width, 512f / input.height).coerceAtMost(1f)
        val w = (input.width * scale).roundToInt().coerceAtLeast(48)
        val h = (input.height * scale).roundToInt().coerceAtLeast(48)
        val small = Bitmap.createScaledBitmap(input, w, h, true)
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        if (small !== input) small.recycle()

        val gray = IntArray(pixels.size)
        for (i in pixels.indices) {
            val c = pixels[i]
            gray[i] = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
        }
        val cell = 8
        val cols = w / cell
        val rows = h / cell
        if (cols < 3 || rows < 3) return emptyList()
        val size = cols * rows
        val means = FloatArray(size)
        val variances = FloatArray(size)
        val edges = FloatArray(size)
        val reds = FloatArray(size)
        val greens = FloatArray(size)
        val blues = FloatArray(size)

        for (cy in 0 until rows) for (cx in 0 until cols) {
            var sum = 0.0; var sumSq = 0.0; var edgeCount = 0; var count = 0
            var red = 0.0; var green = 0.0; var blue = 0.0
            for (y in cy * cell until (cy + 1) * cell) for (x in cx * cell until (cx + 1) * cell) {
                val index = y * w + x
                val value = gray[index].toDouble()
                val color = pixels[index]
                sum += value; sumSq += value * value
                red += Color.red(color); green += Color.green(color); blue += Color.blue(color)
                count++
                if (x + 1 < w && kotlin.math.abs(gray[index] - gray[index + 1]) > 24) edgeCount++
                if (y + 1 < h && kotlin.math.abs(gray[index] - gray[index + w]) > 24) edgeCount++
            }
            val idx = cy * cols + cx
            val mean = sum / count
            means[idx] = mean.toFloat()
            variances[idx] = (sumSq / count - mean * mean).coerceAtLeast(0.0).toFloat()
            edges[idx] = edgeCount.toFloat() / (count * 2f)
            reds[idx] = (red / count).toFloat()
            greens[idx] = (green / count).toFloat()
            blues[idx] = (blue / count).toFloat()
        }

        val active = BooleanArray(size)
        val classes = IntArray(size)
        val scores = FloatArray(size)
        for (cy in 1 until rows - 1) for (cx in 1 until cols - 1) {
            val idx = cy * cols + cx
            var nearbyLuma = 0f; var nearbyR = 0f; var nearbyG = 0f; var nearbyB = 0f
            var neighbors = 0
            for (dy in -1..1) for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val ni = (cy + dy) * cols + cx + dx
                nearbyLuma += means[ni]; nearbyR += reds[ni]; nearbyG += greens[ni]; nearbyB += blues[ni]
                neighbors++
            }
            val localLuma = nearbyLuma / neighbors
            val contrast = kotlin.math.abs(means[idx] - localLuma)
            val colorDelta = kotlin.math.sqrt(
                (reds[idx] - nearbyR / neighbors) * (reds[idx] - nearbyR / neighbors) +
                (greens[idx] - nearbyG / neighbors) * (greens[idx] - nearbyG / neighbors) +
                (blues[idx] - nearbyB / neighbors) * (blues[idx] - nearbyB / neighbors)
            )
            val edge = edges[idx]
            val texture = variances[idx]
            val darkerThanNeighbors = means[idx] < localLuma - 12f

            // Heuristics describe appearance, not material identity or biological growth.
            val crackLike = darkerThanNeighbors && edge > .075f && texture > 65f && contrast > 7f
            val peelingLike = edge > .13f && texture > 115f && means[idx] > 95f
            val darkSpotLike = darkerThanNeighbors && edge > .055f && colorDelta > 10f && texture > 28f
            val stainLike = (colorDelta > 13f || contrast > 10f) && texture > 30f
            val roughLike = edge > .17f && texture > 190f

            val category = when {
                crackLike -> 0
                peelingLike -> 1
                darkSpotLike -> 3
                stainLike -> 2
                roughLike -> 4
                else -> -1
            }
            if (category >= 0) {
                active[idx] = true
                classes[idx] = category
                val strength = edge * .55f + contrast / 150f + colorDelta / 280f + texture / 2200f
                scores[idx] = (0.30f + strength).coerceIn(.30f, .82f)
            }
        }

        val visited = BooleanArray(size)
        val found = ArrayList<Box>()
        for (start in active.indices) {
            if (!active[start] || visited[start]) continue
            val queue = java.util.ArrayDeque<Int>()
            queue.add(start); visited[start] = true
            var minX = cols; var minY = rows; var maxX = 0; var maxY = 0
            var totalScore = 0f; var total = 0
            val votes = IntArray(5)
            while (queue.isNotEmpty()) {
                val idx = queue.removeFirst()
                val x = idx % cols; val y = idx / cols
                minX = min(minX, x); minY = min(minY, y)
                maxX = max(maxX, x); maxY = max(maxY, y)
                totalScore += scores[idx]; total++
                votes[classes[idx].coerceIn(0, 4)]++
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx; val ny = y + dy
                    if (nx !in 0 until cols || ny !in 0 until rows) continue
                    val ni = ny * cols + nx
                    if (active[ni] && !visited[ni]) { visited[ni] = true; queue.add(ni) }
                }
            }
            if (total < 1) continue
            val boxWidth = maxX - minX + 1
            val boxHeight = maxY - minY + 1
            if (boxWidth * boxHeight > cols * rows * .55f) continue
            val category = votes.indices.maxByOrNull { votes[it] } ?: 4
            found.add(Box(
                minX.toFloat() / cols * 640f,
                minY.toFloat() / rows * 640f,
                (maxX + 1).toFloat() / cols * 640f,
                (maxY + 1).toFloat() / rows * 640f,
                totalScore / total,
                category,
                "basic scan"
            ))
        }
        return found.sortedByDescending { it.score }.take(12)
    }
}

private class DetectionOverlay(context: android.content.Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var boxes: List<Box> = emptyList()
    private var sourceWidth = 640
    private var sourceHeight = 640
    private val labels = arrayOf("Crack-like line", "Peeling paint", "Staining / discoloration", "Dark clustered spotting", "Rough / uneven texture")
    fun setBoxes(value: List<Box>, imageWidth: Int = 640, imageHeight: Int = 640) {
        boxes = value
        sourceWidth = imageWidth.coerceAtLeast(1)
        sourceHeight = imageHeight.coerceAtLeast(1)
        invalidate()
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Match PreviewView's FILL_CENTER behavior instead of stretching boxes to the view.
        val scale = max(width.toFloat() / sourceWidth, height.toFloat() / sourceHeight)
        val drawnWidth = sourceWidth * scale
        val drawnHeight = sourceHeight * scale
        val offsetX = (width - drawnWidth) / 2f
        val offsetY = (height - drawnHeight) / 2f
        val sx = drawnWidth / 640f
        val sy = drawnHeight / 640f
        for (box in boxes) {
            val rect = RectF(offsetX + box.x1 * sx, offsetY + box.y1 * sy,
                offsetX + box.x2 * sx, offsetY + box.y2 * sy)
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 4f; paint.color = 0xFFFF3658.toInt()
            canvas.drawRoundRect(rect, 10f, 10f, paint)
            paint.style = Paint.Style.FILL; paint.textSize = 28f; paint.typeface = Typeface.create("serif", Typeface.BOLD)
            val label = box.displayName(labels.toList()) + "  " + ("VISUAL CLUE")
            val labelTop = max(0f, rect.top - 40f)
            paint.color = 0xDD390D1A.toInt()
            canvas.drawRoundRect(RectF(rect.left, labelTop, rect.left + paint.measureText(label) + 22f, labelTop + 36f), 8f, 8f, paint)
            paint.color = Color.WHITE
            canvas.drawText(label, rect.left + 11f, labelTop + 25f, paint)
        }
    }
}
