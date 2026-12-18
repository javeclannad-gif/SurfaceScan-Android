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
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.nio.FloatBuffer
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
    @Volatile private var detector: OnnxDetector? = null
    @Volatile private var scanning = true
    private var latestDetectionSummary = "No scan results are available yet."
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var frameBusy = false
    private val scanLock = Any()
    private var analyzedFrames = 0
    private val scanFindings = linkedMapOf<Int, Pair<Int, Float>>()
    private val defectNames = listOf("Crack", "Water damage", "Material loss", "Corrosion", "Bulging")

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else updateStatus("Camera permission is required")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildInterface()
        updateStatus("Loading offline AI model…")
        executor.execute {
            try {
                detector = OnnxDetector(this)
                updateStatus("AI model ready • Live inspection")
            } catch (e: Exception) {
                Log.e("SurfaceScan", "Model initialization failed", e)
                updateStatus("Model error: " + (e.message ?: "initialization failed"))
            }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else permission.launch(Manifest.permission.CAMERA)
    }

    private fun buildInterface() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.rgb(18, 7, 11)) }
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        overlay = DetectionOverlay(this)
        root.addView(preview, FrameLayout.LayoutParams(-1, -1))
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))

        val quickActions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        val captureButton = control("TAKE PHOTO\n& ANALYZE").apply {
            textSize = 10f; setTextColor(0xFF19080D.toInt())
            background = panel(0xFFFF3658.toInt(), 0xFFFF3658.toInt(), 0, 14)
            setOnClickListener { captureAndAnalyze() }
        }
        quickActions.addView(captureButton, LinearLayout.LayoutParams(dp(104), dp(66)).apply { bottomMargin = dp(10) })
        val tipsButton = control("SAFETY\nTIPS").apply {
            textSize = 10f; background = panel(0xE62B0D18.toInt(), 0xFFFF3658.toInt(), 1, 14)
            setOnClickListener { showSafetyTips() }
        }
        quickActions.addView(tipsButton, LinearLayout.LayoutParams(dp(104), dp(58)))
        val quickParams = FrameLayout.LayoutParams(-2, -2, Gravity.CENTER_VERTICAL or Gravity.END)
        quickParams.setMargins(0, 0, dp(12), dp(36))
        root.addView(quickActions, quickParams)

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(14))
            background = panel(0xE62B0D18.toInt(), 0xE62B0D18.toInt(), 0, 20)
        }
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val brand = TextView(this).apply {
            text = "SURFACE\nSCAN"
            setTextColor(Color.WHITE); textSize = 17f
            typeface = Typeface.create("serif", Typeface.BOLD); letterSpacing = .08f
        }
        header.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        val live = TextView(this).apply {
            text = "●  LIVE AI"; setTextColor(0xFFFF3658.toInt()); textSize = 11f
            typeface = Typeface.create("serif", Typeface.BOLD); setPadding(dp(12), dp(8), dp(12), dp(8))
            background = panel(0x33FF3658, 0xFFFF3658.toInt(), 1, 30)
        }
        header.addView(live)
        top.addView(header)
        status = TextView(this).apply {
            text = "Preparing camera…"; setTextColor(0xFFF3DDE2.toInt())
            textSize = 12f; setPadding(0, dp(12), 0, 0)
        }
        top.addView(status)
        val topParams = FrameLayout.LayoutParams(-1, -2, Gravity.TOP)
        topParams.setMargins(dp(12), dp(12), dp(12), 0)
        root.addView(top, topParams)

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(18))
            background = panel(0xF01C1517.toInt(), 0xFF8A2942.toInt(), 1, 22)
        }
        val summary = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val heading = TextView(this).apply {
            text = "INSPECTION SUMMARY"; setTextColor(0xFFE2A4B0.toInt())
            textSize = 10f; typeface = Typeface.create("serif", Typeface.BOLD); letterSpacing = .12f
        }
        summary.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        countText = TextView(this).apply {
            text = "0 DETECTED"; setTextColor(0xFFFF3658.toInt())
            textSize = 11f; typeface = Typeface.create("serif", Typeface.BOLD)
        }
        summary.addView(countText)
        bottom.addView(summary)
        val hint = TextView(this).apply {
            text = "Aim at a surface. Candidate regions appear as detection boxes."
            setTextColor(0xFFEBC1CA.toInt()); textSize = 12f
            setPadding(0, dp(9), 0, dp(15))
        }
        bottom.addView(hint)
        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val torch = control("FLASHLIGHT")
        torch.setOnClickListener {
            val activeCamera = camera
            if (activeCamera?.cameraInfo?.hasFlashUnit() == true) {
                val enabled = activeCamera.cameraInfo.torchState.value != androidx.camera.core.TorchState.ON
                activeCamera.cameraControl.enableTorch(enabled)
                torch.text = if (enabled) "FLASHLIGHT ON" else "FLASHLIGHT"
            } else updateStatus("Flashlight unavailable on this device")
        }
        scanButton = control("PAUSE SCAN").apply {
            setTextColor(0xFF19080D.toInt())
            background = panel(0xFFFF3658.toInt(), 0xFFFF3658.toInt(), 0, 14)
        }
        scanButton.setOnClickListener {
            scanning = !scanning
            scanButton.text = if (scanning) "PAUSE SCAN" else "RESUME SCAN"
            if (!scanning) overlay.setBoxes(emptyList())
            updateStatus(if (scanning) "Live inspection resumed" else "Inspection paused")
        }
        controls.addView(torch, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(10) })
        controls.addView(scanButton, LinearLayout.LayoutParams(0, dp(48), 1f))
        bottom.addView(controls)
        val bottomParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        bottomParams.setMargins(dp(12), 0, dp(12), dp(14))
        root.addView(bottom, bottomParams)
        setContentView(root)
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
                            val aiBoxes = detector?.let { model ->
                                runCatching { model.detect(bitmap) }
                                    .onFailure { Log.w("SurfaceScan", "AI inference failed; using visual fallback", it) }
                                    .getOrDefault(emptyList())
                            } ?: emptyList()
                            mergeDetections(aiBoxes, BasicSurfaceDetector.detect(bitmap))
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
            report.addView(reportText("The model did not identify candidate regions in this photo. This does not prove the surface is defect-free."))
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
                report.addView(finding, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
            }
        }
        report.addView(reportText("MODEL COVERAGE LIMITATION\nThis installed model recognizes only five trained categories: cracks, water damage, surface material loss, corrosion, and bulging. It has no dedicated mold or mildew class. Discoloration may be visible in the photo but cannot be reliably identified as mold by this model."))
        report.addView(reportText("INTERPRETATION\nThese are automated visual candidates, not confirmed defects. Model scores are not probabilities that damage is present, and this tool cannot certify structural safety. A result with zero candidates does not mean the surface is clean or safe."))
        report.addView(reportText("RECOMMENDED NEXT STEPS\nReview suspicious discoloration in good lighting. If you see persistent dampness, spreading staining, or suspected mold, avoid touching or disturbing it and ask a qualified adult or building professional to assess it."))
        val scroll = android.widget.ScrollView(this).apply { addView(report) }
        AlertDialog.Builder(this).setView(scroll)
            .setPositiveButton("DONE", null)
            .setNegativeButton("TAKE ANOTHER PHOTO", null)
            .show()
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
                    "${defectNames.getOrElse(cls) { "Unknown candidate" }} appeared in ${stats.first} detection result(s); highest model confidence ${(stats.second * 100).roundToInt()}%"
                }
            }
            return "Completed inspection session. Analyzed frames: $analyzedFrames. Aggregated candidate findings: $findings. " +
                "These are automated model candidates, not confirmed defects or a structural safety assessment. " +
                "Provide a cautious plain-language summary, explain limitations, and give safe next steps."
        }
    }

    private fun showSafetyTips() {
        AlertDialog.Builder(this).setTitle("Surface inspection • Safety tips")
            .setMessage("• Keep a safe distance from damaged, unstable, wet, or energized areas.\n\n" +
                "• Do not touch, scrape, smell, or disturb suspected mold or unknown materials.\n\n" +
                "• Do not climb or use ladders in unsafe conditions to capture a better image.\n\n" +
                "• Use good lighting and take multiple views only when safe.\n\n" +
                "• AI results are candidate detections only. A missed detection does not mean a surface is safe.\n\n" +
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
                                val aiBoxes = detector?.let { model ->
                                    runCatching { model.detect(bitmap) }
                                        .onFailure { Log.w("SurfaceScan", "AI inference failed; using visual fallback", it) }
                                        .getOrDefault(emptyList())
                                } ?: emptyList()
                                mergeDetections(aiBoxes, BasicSurfaceDetector.detect(bitmap))
                            } finally {
                                bitmap.recycle()
                            }
                            recordScanFrame(boxes)
                            runOnUiThread {
                                overlay.setBoxes(boxes, sourceWidth, sourceHeight)
                                countText.text = boxes.size.toString() + " CANDIDATES"
                                val classNames = listOf("Crack", "Water damage", "Material loss", "Corrosion", "Bulging")
                                latestDetectionSummary = if (boxes.isEmpty()) {
                                    "No candidate visual indicators were found in this frame. This does not prove the surface is defect-free."
                                } else {
                                    "Visual candidates: " + boxes.joinToString { box ->
                                        val score = if (box.source == "AI") "model score " + (box.score * 100).roundToInt() + "%" else "visual clue"
                                        box.displayName(classNames) + " (" + score + ")"
                                    }
                                }
                                if (scanning) status.text = if (detector == null) {
                                    "Basic visual scan • AI model unavailable"
                                } else {
                                    "Hybrid inspection • " + boxes.size + " candidate regions"
                                }
                            }
                        } catch (e: Exception) {
                            Log.e("SurfaceScan", "Inference failed", e)
                            updateStatus("Inference issue • verify ONNX model compatibility")
                        } finally {
                            image.close()
                            frameBusy = false
                        }
                    }
                }
                provider.unbindAll()
                camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, previewUseCase, stillCapture, analysis)
                updateStatus(if (detector != null) "Camera ready • Hybrid offline inspection" else "Camera ready • Basic visual scan (AI model unavailable)")
            } catch (e: Exception) {
                Log.e("SurfaceScan", "Camera setup failed", e)
                updateStatus("Camera error: " + (e.message ?: "unable to start"))
            }
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onDestroy() {
        camera?.cameraControl?.enableTorch(false)
        imageCapture = null
        val modelToClose = detector
        detector = null
        // Queue model disposal behind any in-flight inference on the single worker.
        executor.execute {
            runCatching { modelToClose?.close() }
                .onFailure { Log.w("SurfaceScan", "Could not close ONNX session cleanly", it) }
        }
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
    if (source == "basic scan") {
        return when (cls) {
            0 -> "Crack-like line"
            1 -> "Surface contrast patch"
            else -> "Unusual surface texture"
        }
    }
    return modelNames.getOrElse(cls) { "Unknown candidate" }
}

private class OnnxDetector(context: MainActivity) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    init {
        val model = context.assets.open("SurfaceScan.onnx").use { it.readBytes() }
        session = env.createSession(model, OrtSession.SessionOptions())
    }

    fun detect(bitmap: Bitmap): List<Box> {
        // Ultralytics YOLO exports expect aspect-ratio-preserving letterbox
        // preprocessing, not a stretched square image.
        val size = 640
        val scale = min(size.toFloat() / bitmap.width, size.toFloat() / bitmap.height)
        val resizedWidth = (bitmap.width * scale).roundToInt().coerceIn(1, size)
        val resizedHeight = (bitmap.height * scale).roundToInt().coerceIn(1, size)
        val padLeft = (size - resizedWidth) / 2
        val padTop = (size - resizedHeight) / 2
        val resized = Bitmap.createScaledBitmap(bitmap, resizedWidth, resizedHeight, true)
        val letterboxed = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(letterboxed)
        canvas.drawColor(Color.rgb(114, 114, 114))
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(resized, padLeft.toFloat(), padTop.toFloat(), paint)
        resized.recycle()

        val data = FloatArray(3 * size * size)
        val pixels = IntArray(size * size)
        letterboxed.getPixels(pixels, 0, size, 0, 0, size, size)
        letterboxed.recycle()
        for (p in pixels.indices) {
            data[p] = Color.red(pixels[p]) / 255f
            data[size * size + p] = Color.green(pixels[p]) / 255f
            data[2 * size * size + p] = Color.blue(pixels[p]) / 255f
        }
        val tensor = ai.onnxruntime.OnnxTensor.createTensor(env, FloatBuffer.wrap(data), longArrayOf(1, 3, 640, 640))
        val inputName = session.inputNames.firstOrNull()
            ?: throw IllegalStateException("The ONNX model has no input tensor.")
        val result = session.run(mapOf(inputName to tensor))
        try { return decode(result.get(0).value, padLeft.toFloat(), padTop.toFloat(), resizedWidth.toFloat(), resizedHeight.toFloat()) }
        finally { tensor.close(); result.close() }
    }

    private fun decode(raw: Any, padLeft: Float, padTop: Float, resizedWidth: Float, resizedHeight: Float): List<Box> {
        // Current decoder assumption: YOLO-style [1,9,8400] or [1,8400,9], with five classes.
        val batch = (raw as? Array<*>)?.firstOrNull() as? Array<*> ?: return emptyList()
        val transposed: Boolean
        val rows: Array<*>
        if (batch.size == 9 && batch.firstOrNull() is FloatArray) { rows = batch; transposed = true }
        else if (batch.firstOrNull() is FloatArray) { rows = batch; transposed = false }
        else return emptyList()
        val count = if (transposed) (rows[0] as FloatArray).size else rows.size
        val features = if (transposed) rows.size else (rows[0] as FloatArray).size
        if (features < 9) return emptyList()
        fun value(i: Int, j: Int) = if (transposed) (rows[j] as FloatArray)[i] else (rows[i] as FloatArray)[j]
        val candidates = ArrayList<Box>()
        for (i in 0 until count) {
            var cls = -1; var score = 0f
            for (c in 0 until 5) {
                val candidate = value(i, 4 + c)
                if (candidate > score) { score = candidate; cls = c }
            }
            if (!score.isFinite() || score < .25f || cls < 0) continue
            val cx = value(i, 0); val cy = value(i, 1); val bw = value(i, 2); val bh = value(i, 3)
            if (!cx.isFinite() || !cy.isFinite() || !bw.isFinite() || !bh.isFinite() || bw <= 0f || bh <= 0f) continue
            // Remove letterbox padding, then normalize back to the original image's 640-unit space.
            val x1 = ((cx - bw / 2f - padLeft) / resizedWidth * 640f).coerceIn(0f, 640f)
            val y1 = ((cy - bh / 2f - padTop) / resizedHeight * 640f).coerceIn(0f, 640f)
            val x2 = ((cx + bw / 2f - padLeft) / resizedWidth * 640f).coerceIn(0f, 640f)
            val y2 = ((cy + bh / 2f - padTop) / resizedHeight * 640f).coerceIn(0f, 640f)
            if (x2 <= x1 || y2 <= y1) continue
            candidates.add(Box(x1, y1, x2, y2, score, cls))
        }
        val pending = candidates.sortedByDescending { it.score }.toMutableList()
        val output = ArrayList<Box>()
        while (pending.isNotEmpty() && output.size < 30) {
            val best = pending.removeAt(0); output.add(best)
            pending.removeAll { it.cls == best.cls && iou(it, best) > .45f }
        }
        return output
    }

    private fun iou(a: Box, b: Box): Float {
        val width = max(0f, min(a.x2, b.x2) - max(a.x1, b.x1))
        val height = max(0f, min(a.y2, b.y2) - max(a.y1, b.y1))
        val intersection = width * height
        val union = (a.x2 - a.x1) * (a.y2 - a.y1) + (b.x2 - b.x1) * (b.y2 - b.y1) - intersection
        return if (union <= 0f) 0f else intersection / union
    }
    override fun close() { session.close() }
}


/**
 * Lightweight, offline image-processing fallback.
 * It flags unusual local contrast/texture and thin dark line patterns as candidates.
 * These are visual clues only; this is not a trained classifier or a defect diagnosis.
 */
/**
 * Offline visual screening: local edges, texture, luminance contrast and colour deviation.
 * Results are visual candidates only; this cannot diagnose mold or confirm damage.
 */
private object BasicSurfaceDetector {
    fun detect(input: Bitmap): List<Box> {
        val scale = min(384f / input.width, 384f / input.height).coerceAtMost(1f)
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
        val cell = 12
        val cols = w / cell; val rows = h / cell
        if (cols < 3 || rows < 3) return emptyList()
        val size = cols * rows
        val means = FloatArray(size); val variances = FloatArray(size); val edges = FloatArray(size)
        val reds = FloatArray(size); val greens = FloatArray(size); val blues = FloatArray(size)
        for (cy in 0 until rows) for (cx in 0 until cols) {
            var sum = 0.0; var sumSq = 0.0; var edgeCount = 0; var count = 0
            var red = 0.0; var green = 0.0; var blue = 0.0
            for (y in cy * cell until (cy + 1) * cell) for (x in cx * cell until (cx + 1) * cell) {
                val index = y * w + x; val value = gray[index].toDouble(); val color = pixels[index]
                sum += value; sumSq += value * value
                red += Color.red(color); green += Color.green(color); blue += Color.blue(color); count++
                if (x + 1 < w && kotlin.math.abs(gray[index] - gray[index + 1]) > 26) edgeCount++
                if (y + 1 < h && kotlin.math.abs(gray[index] - gray[index + w]) > 26) edgeCount++
            }
            val idx = cy * cols + cx; val mean = sum / count
            means[idx] = mean.toFloat()
            variances[idx] = (sumSq / count - mean * mean).coerceAtLeast(0.0).toFloat()
            edges[idx] = edgeCount.toFloat() / (count * 2f)
            reds[idx] = (red / count).toFloat(); greens[idx] = (green / count).toFloat(); blues[idx] = (blue / count).toFloat()
        }
        val active = BooleanArray(size); val classes = IntArray(size); val scores = FloatArray(size)
        for (cy in 1 until rows - 1) for (cx in 1 until cols - 1) {
            val idx = cy * cols + cx
            var luma = 0f; var nr = 0f; var ng = 0f; var nb = 0f; var n = 0
            for (dy in -1..1) for (dx in -1..1) {
                if (dx == 0 && dy == 0) continue
                val ni = (cy + dy) * cols + cx + dx
                luma += means[ni]; nr += reds[ni]; ng += greens[ni]; nb += blues[ni]; n++
            }
            val contrast = kotlin.math.abs(means[idx] - luma / n)
            val colorDelta = kotlin.math.sqrt(
                (reds[idx] - nr / n) * (reds[idx] - nr / n) +
                (greens[idx] - ng / n) * (greens[idx] - ng / n) +
                (blues[idx] - nb / n) * (blues[idx] - nb / n))
            val edge = edges[idx]; val texture = variances[idx]
            val lineLike = edge > 0.12f && texture > 150f
            val patchLike = contrast > 11f && texture > 100f
            val colorPatchLike = colorDelta > 19f && texture > 65f
            val roughLike = edge > 0.20f && texture > 300f
            if (lineLike || patchLike || colorPatchLike || roughLike) {
                active[idx] = true
                classes[idx] = when { lineLike && edge > 0.18f -> 0; patchLike || colorPatchLike -> 1; else -> 2 }
                scores[idx] = (0.30f + edge * 0.65f + contrast / 120f + colorDelta / 220f).coerceIn(0.30f, 0.78f)
            }
        }
        val visited = BooleanArray(size); val found = ArrayList<Box>()
        for (start in active.indices) {
            if (!active[start] || visited[start]) continue
            val queue = java.util.ArrayDeque<Int>(); queue.add(start); visited[start] = true
            var minX = cols; var minY = rows; var maxX = 0; var maxY = 0
            var totalScore = 0f; var total = 0; val votes = IntArray(3)
            while (queue.isNotEmpty()) {
                val idx = queue.removeFirst(); val x = idx % cols; val y = idx / cols
                minX = min(minX, x); minY = min(minY, y); maxX = max(maxX, x); maxY = max(maxY, y)
                totalScore += scores[idx]; total++; votes[classes[idx].coerceIn(0, 2)]++
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx; val ny = y + dy
                    if (nx !in 0 until cols || ny !in 0 until rows) continue
                    val ni = ny * cols + nx
                    if (active[ni] && !visited[ni]) { visited[ni] = true; queue.add(ni) }
                }
            }
            if (total < 2) continue
            val bw = maxX - minX + 1; val bh = maxY - minY + 1
            if (bw * bh > cols * rows * 0.55f) continue
            val cls = votes.indices.maxByOrNull { votes[it] } ?: 2
            found.add(Box(minX.toFloat() / cols * 640f, minY.toFloat() / rows * 640f,
                (maxX + 1).toFloat() / cols * 640f, (maxY + 1).toFloat() / rows * 640f,
                totalScore / total, cls, "basic scan"))
        }
        return found.sortedByDescending { it.score }.take(12)
    }
}

private fun mergeDetections(ai: List<Box>, basic: List<Box>): List<Box> {
    val extras = basic.filter { candidate ->
        ai.none { existing ->
            val ix = max(0f, min(existing.x2, candidate.x2) - max(existing.x1, candidate.x1))
            val iy = max(0f, min(existing.y2, candidate.y2) - max(existing.y1, candidate.y1))
            val intersection = ix * iy
            val union = (existing.x2 - existing.x1) * (existing.y2 - existing.y1) +
                (candidate.x2 - candidate.x1) * (candidate.y2 - candidate.y1) - intersection
            union > 0f && intersection / union > 0.35f
        }
    }
    return (ai + extras).take(20)
}

private class DetectionOverlay(context: android.content.Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var boxes: List<Box> = emptyList()
    private var sourceWidth = 640
    private var sourceHeight = 640
    private val labels = arrayOf("Crack", "Water damage", "Material loss", "Corrosion", "Bulging")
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
            val label = box.displayName(labels.toList()) + "  " + (if (box.source == "AI") (box.score * 100).roundToInt().toString() + "%" else "VISUAL CLUE")
            val labelTop = max(0f, rect.top - 40f)
            paint.color = 0xDD390D1A.toInt()
            canvas.drawRoundRect(RectF(rect.left, labelTop, rect.left + paint.measureText(label) + 22f, labelTop + 36f), 8f, 8f, paint)
            paint.color = Color.WHITE
            canvas.drawText(label, rect.left + 11f, labelTop + 25f, paint)
        }
    }
}
