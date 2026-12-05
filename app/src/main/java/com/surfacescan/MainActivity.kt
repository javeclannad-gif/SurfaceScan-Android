package com.surfacescan

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession

class MainActivity : ComponentActivity() {
    private lateinit var preview: PreviewView
    private lateinit var overlay: DetectionOverlay
    private lateinit var status: TextView
    private val executor = Executors.newSingleThreadExecutor()
    private var detector: OnnxDetector? = null
    private var lastBoxes: List<Box> = emptyList()
    private var frameBusy = false

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else status.text = "Camera permission required"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        preview = PreviewView(this).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
        overlay = DetectionOverlay(this)
        status = TextView(this).apply {
            text = "SurfaceScan • loading model"
            setTextColor(Color.WHITE); textSize = 16f
            setBackgroundColor(0x990D1720.toInt()); setPadding(24,18,24,18)
        }
        root.addView(preview, FrameLayout.LayoutParams(-1,-1))
        root.addView(overlay, FrameLayout.LayoutParams(-1,-1))
        root.addView(status, FrameLayout.LayoutParams(-1, FrameLayout.LayoutParams.WRAP_CONTENT))
        setContentView(root)
        executor.execute {
            try { detector = OnnxDetector(this); runOnUiThread { status.text = "SurfaceScan • model ready" } }
            catch (e: Exception) { Log.e("SurfaceScan", "Model init", e); runOnUiThread { status.text = "Model error: ${e.message}" } }
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
        else permission.launch(Manifest.permission.CAMERA)
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val provider = providerFuture.get()
            val previewUseCase = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            val analysis = ImageAnalysis.Builder().setTargetResolution(android.util.Size(640,480))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
            analysis.setAnalyzer(executor) { image ->
                if (frameBusy) image.close() else {
                    frameBusy = true
                    try {
                        val d = detector
                        if (d != null) {
                            val bitmap = image.toBitmapRgb()
                            val boxes = d.detect(bitmap)
                            lastBoxes = boxes
                            runOnUiThread { overlay.setBoxes(boxes); status.text = "SurfaceScan • ${boxes.size} detections" }
                            bitmap.recycle()
                        }
                    } catch (e: Exception) { Log.e("SurfaceScan", "Frame inference failed", e) }
                    finally { image.close(); frameBusy = false }
                }
            }
            try { provider.unbindAll(); provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, previewUseCase, analysis) }
            catch (e: Exception) { Log.e("SurfaceScan", "Camera binding failed", e); status.text = "Camera error: ${e.message}" }
        }, ContextCompat.getMainExecutor(this))
    }
    override fun onDestroy() { super.onDestroy(); executor.shutdown(); detector?.close() }
}

private fun ImageProxy.toBitmapRgb(): Bitmap {
    val w=width; val h=height; val y=planes[0]; val u=planes[1]; val v=planes[2]
    val out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
    val rowY=y.rowStride; val pixY=y.pixelStride; val rowU=u.rowStride; val pixU=u.pixelStride; val rowV=v.rowStride; val pixV=v.pixelStride
    val yy=y.buffer; val uu=u.buffer; val vv=v.buffer
    val pixels=IntArray(w*h)
    for (j in 0 until h) for (i in 0 until w) {
        val Y=yy.get(j*rowY+i*pixY).toInt() and 255
        val U=(uu.get((j/2)*rowU+(i/2)*pixU).toInt() and 255)-128
        val V=(vv.get((j/2)*rowV+(i/2)*pixV).toInt() and 255)-128
        val c=max(0,Y-16)*1192; val r=(c+1634*V).shr(10).coerceIn(0,255); val g=(c-833*V-400*U).shr(10).coerceIn(0,255); val b=(c+2066*U).shr(10).coerceIn(0,255)
        pixels[j*w+i]=Color.rgb(r,g,b)
    }
    out.setPixels(pixels,0,w,0,0,w,h); return out
}

private data class Box(val x1:Float,val y1:Float,val x2:Float,val y2:Float,val score:Float,val cls:Int)

private class OnnxDetector(context: MainActivity) : AutoCloseable {
    private val env=OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val names=arrayOf("crack","water_damage","surface_material_loss","corrosion","bulging")
    init {
        val bytes=context.assets.open("SurfaceScan.onnx").use { it.readBytes() }
        session=env.createSession(bytes, OrtSession.SessionOptions())
    }
    fun detect(bitmap: Bitmap): List<Box> {
        val size=640; val scaled=Bitmap.createScaledBitmap(bitmap,size,size,true)
        val data=FloatArray(3*size*size); val pix=IntArray(size*size); scaled.getPixels(pix,0,size,0,0,size,size)
        for (p in pix.indices) { data[p]=(Color.red(pix[p])/255f); data[size*size+p]=(Color.green(pix[p])/255f); data[2*size*size+p]=(Color.blue(pix[p])/255f) }
        scaled.recycle()
        val tensor=ai.onnxruntime.OnnxTensor.createTensor(env, java.nio.FloatBuffer.wrap(data), longArrayOf(1,3,size.toLong(),size.toLong()))
        val result=session.run(mapOf(session.inputNames.iterator().next() to tensor))
        try {
            val output=result.get(0).value
            return decode(output)
        } finally { tensor.close(); result.close() }
    }
    private fun decode(raw: Any): List<Box> {
        // Expected common YOLO export: [1, 9, 8400] or [1, 8400, 9] (4 box values + 5 class scores).
        val a=raw as? Array<*> ?: return emptyList()
        val batch=a.firstOrNull() as? Array<*> ?: return emptyList()
        val rows: Array<*>; val transposed: Boolean
        if (batch.size==9 && batch.firstOrNull() is FloatArray) { rows=batch; transposed=true }
        else if (batch.firstOrNull() is FloatArray) { rows=batch; transposed=false }
        else return emptyList()
        val n=if(transposed) (rows[0] as FloatArray).size else rows.size
        val f=if(transposed) rows.size else (rows[0] as FloatArray).size
        if(f<9) return emptyList()
        fun value(i:Int,j:Int):Float = if(transposed) (rows[j] as FloatArray)[i] else (rows[i] as FloatArray)[j]
        val candidates=ArrayList<Box>()
        for(i in 0 until n) {
            var cls=-1; var score=0f
            for(c in 0 until 5) { val s=value(i,4+c); if(s>score){score=s;cls=c} }
            if(score<0.35f || cls<0) continue
            val cx=value(i,0); val cy=value(i,1); val w=value(i,2); val h=value(i,3)
            candidates.add(Box((cx-w/2).coerceIn(0f,640f),(cy-h/2).coerceIn(0f,640f),(cx+w/2).coerceIn(0f,640f),(cy+h/2).coerceIn(0f,640f),score,cls))
        }
        return nms(candidates,0.45f).take(30)
    }
    private fun nms(boxes:List<Box>,threshold:Float):List<Box> {
        val out=ArrayList<Box>(); val pending=boxes.sortedByDescending{it.score}.toMutableList()
        while(pending.isNotEmpty() && out.size<100) { val best=pending.removeAt(0); out.add(best); pending.removeAll { it.cls==best.cls && iou(it,best)>threshold } }
        return out
    }
    private fun iou(a:Box,b:Box):Float { val x=max(0f,min(a.x2,b.x2)-max(a.x1,b.x1)); val y=max(0f,min(a.y2,b.y2)-max(a.y1,b.y1)); val inter=x*y; val union=(a.x2-a.x1)*(a.y2-a.y1)+(b.x2-b.x1)*(b.y2-b.y1)-inter; return if(union<=0)0f else inter/union }
    override fun close(){session.close()}
}

private class DetectionOverlay(context: android.content.Context): View(context) {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private var boxes:List<Box> = emptyList()
    private val labels=arrayOf("Crack","Water damage","Material loss","Corrosion","Bulging")
    fun setBoxes(value:List<Box>){boxes=value;invalidate()}
    override fun onDraw(canvas:Canvas){super.onDraw(canvas); val sx=width/640f; val sy=height/640f
        paint.style=Paint.Style.STROKE; paint.strokeWidth=5f; paint.color=Color.GREEN
        for(b in boxes){val rect=RectF(b.x1*sx,b.y1*sy,b.x2*sx,b.y2*sy); canvas.drawRect(rect,paint); paint.style=Paint.Style.FILL; paint.textSize=36f; canvas.drawText("${labels.getOrElse(b.cls){"Defect"}} ${(b.score*100).roundToInt()}%",rect.left, max(36f,rect.top-8),paint);paint.style=Paint.Style.STROKE}
    }
}
