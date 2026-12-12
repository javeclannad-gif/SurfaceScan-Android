package com.surfacescan

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import java.io.File
import java.security.MessageDigest
import android.os.StatFs
import java.util.concurrent.Executors

/**
 * Offline text assistant. The user imports a compatible .litertlm model;
 * the model is kept in app-private storage and is never packaged in the APK.
 */
class LocalAssistantActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private lateinit var status: TextView
    private lateinit var transcript: TextView
    private lateinit var prompt: EditText
    private lateinit var sendButton: Button
    private var autoGuideRequested = false

    private val modelFile: File by lazy { File(filesDir, "assistant_model.litertlm") }
    private val scanContext: String by lazy {
        intent.getStringExtra(EXTRA_SCAN_CONTEXT) ?: "No current scan context was supplied."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        installBundledModelAndLoad()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20, 18, 20, 16)
            setBackgroundColor(0xFF08111C.toInt())
        }
        val heading = TextView(this).apply {
            text = "SURFACESCAN AI"
            textSize = 22f
            setTextColor(0xFFFFFFFF.toInt())
        }
        root.addView(heading)
        status = TextView(this).apply {
            text = "Preparing offline assistant…"
            textSize = 12f
            setTextColor(0xFF9EB0C3.toInt())
            setPadding(0, 8, 0, 12)
        }
        root.addView(status)

        val scroll = ScrollView(this)
        transcript = TextView(this).apply {
            textSize = 15f
            setTextColor(0xFFE6EDF5.toInt())
            setPadding(4, 14, 4, 14)
            text = "Welcome to SurfaceScan AI.\nYour inspection guide will appear here after the local AI initializes."
        }
        scroll.addView(transcript)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        prompt = EditText(this).apply {
            hint = "Ask about your inspection…"
            setTextColor(0xFFFFFFFF.toInt())
            setHintTextColor(0xFF8798AA.toInt())
            setSingleLine(false)
            maxLines = 4
        }
        root.addView(prompt, LinearLayout.LayoutParams(-1, -2))

        sendButton = Button(this).apply {
            text = "SEND"
            isEnabled = false
            setOnClickListener { sendPrompt() }
        }
        root.addView(sendButton, LinearLayout.LayoutParams(-1, -2))
        setContentView(root)
    }

    private fun installBundledModelAndLoad() {
        setStatus("Preparing built-in offline AI…")
        sendButton.isEnabled = false
        worker.execute {
            try {
                if (!modelFile.exists() || sha256(modelFile) != MODEL_SHA256) {
                    modelFile.delete()
                    val available = StatFs(filesDir.absolutePath).availableBytes
                    if (available < 700L * 1024L * 1024L) throw IllegalStateException("Not enough free app storage for the built-in AI model. Free at least 700 MB and reopen SurfaceScan.")
                    val temp = File(filesDir, "assistant_model.installing")
                    temp.delete()
                    assets.open(MODEL_ASSET_NAME).use { input -> temp.outputStream().buffered().use { output -> input.copyTo(output) } }
                    if (sha256(temp) != MODEL_SHA256) { temp.delete(); throw IllegalStateException("The built-in AI model failed its integrity check.") }
                    if (!temp.renameTo(modelFile)) { temp.delete(); throw IllegalStateException("Could not install the built-in AI model.") }
                }
                runOnUiThread { transcript.text = "Built-in offline AI is ready to initialize.\n"; setStatus("Starting on-device AI…") }
                initializeModel()
            } catch (error: Exception) {
                runOnUiThread { setStatus("Offline AI setup failed: ${error.message ?: "unknown error"}"); transcript.append("\nThe scanner remains available, but the written AI guide cannot start.\n"); sendButton.isEnabled = false }
            }
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(1024 * 1024)
            while (true) { val count = input.read(buffer); if (count < 0) break; digest.update(buffer, 0, count) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    private fun loadModel() {
        setStatus("Loading local model…")
        worker.execute { initializeModel() }
    }

    private fun initializeModel() {
        try {
            releaseModel()
            val candidateEngine = Engine(
                EngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = Backend.CPU(),
                    cacheDir = cacheDir.absolutePath
                )
            )
            candidateEngine.initialize()
            // Own the initialized engine immediately so failures during conversation
            // creation can release it safely in the catch block.
            engine = candidateEngine
            conversation = candidateEngine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of(
                        "You are SurfaceScan AI, an offline post-inspection guide. The camera vision model has already analyzed frames; " +
                            "you receive its aggregated candidate findings as text, not the original images. " +
                            "After a completed scan, write a useful report with: (1) short inspection summary, " +
                            "(2) candidate findings and their model confidence in plain language, " +
                            "(3) what the results cannot establish, (4) safe next steps, and " +
                            "(5) when to keep clear and contact a qualified professional. " +
                            "Never invent findings, treat confidence as probability of truth, or declare a building/surface safe. " +
                            "A scan with no detections is not proof that no defect exists. " +
                            "Use this completed scan context: $scanContext"
                    ),
                    samplerConfig = SamplerConfig(topK = 20, topP = 0.9, temperature = 0.35)
                )
            )
            runOnUiThread {
                setStatus("LOCAL AI READY • CPU backend • Offline")
                sendButton.isEnabled = true
                transcript.append("\nLocal model ready. Generating your completed-scan guide…\n")
                if (!autoGuideRequested && !scanContext.startsWith("No current scan context")) {
                    autoGuideRequested = true
                    generateInitialGuide()
                } else {
                    transcript.append("You can ask questions about your inspection below.\n")
                }
            }
        } catch (error: Exception) {
            try { releaseModel() } catch (_: Exception) { }
            runOnUiThread {
                setStatus("Model could not start: ${error.message ?: "check model compatibility"}")
                sendButton.isEnabled = false
            }
        }
    }

    private fun generateInitialGuide() {
        val activeConversation = conversation ?: return
        sendButton.isEnabled = false
        transcript.append("\nSURFACESCAN INSPECTION GUIDE\n")
        worker.execute {
            try {
                val answer = activeConversation.sendMessage(
                    "Generate the post-scan inspection guide now. Use only the supplied scan context. " +
                        "Be concise, practical, cautious, and clearly separate model candidates from confirmed conditions."
                ).toString()
                runOnUiThread {
                    transcript.append(answer + "\n\nYou can now ask follow-up questions about this scan.\n")
                    setStatus("INSPECTION GUIDE READY • Offline")
                    sendButton.isEnabled = true
                }
            } catch (error: Exception) {
                runOnUiThread {
                    transcript.append("Guide generation failed: ${error.message ?: "inference error"}. You can retry by asking for the inspection guide.\n")
                    setStatus("Guide generation failed")
                    sendButton.isEnabled = true
                }
            }
        }
    }

    private fun sendPrompt() {
        val question = prompt.text.toString().trim()
        if (question.isEmpty()) return
        val activeConversation = conversation ?: run {
            setStatus("Offline AI is still initializing.")
            return
        }
        prompt.setText("")
        sendButton.isEnabled = false
        transcript.append("\nYOU\n$question\n\nSURFACESCAN AI\n")
        worker.execute {
            try {
                // Message.toString() is the supported printable representation in
                // the pinned LiteRT-LM API used by this project.
                val answer = activeConversation.sendMessage(question).toString()
                runOnUiThread {
                    transcript.append(answer + "\n")
                    sendButton.isEnabled = true
                }
            } catch (error: Exception) {
                runOnUiThread {
                    transcript.append("Unable to generate a reply: ${error.message ?: "inference error"}\n")
                    sendButton.isEnabled = true
                }
            }
        }
    }

    private fun setStatus(message: String) {
        if (::status.isInitialized) runOnUiThread { status.text = message }
    }

    private fun releaseModel() {
        val oldConversation = conversation
        conversation = null
        val oldEngine = engine
        engine = null
        try {
            oldConversation?.close()
        } finally {
            oldEngine?.close()
        }
    }

    override fun onDestroy() {
        worker.execute {
            try { releaseModel() } catch (_: Exception) { }
        }
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_SCAN_CONTEXT = "com.surfacescan.EXTRA_SCAN_CONTEXT"
        private const val MODEL_ASSET_NAME = "Qwen3-0.6B.litertlm"
        private const val MODEL_SHA256 = "c5f39b4191926786c3e6668b62af4d6eb15248dfc7a5348252a9b406f33f2108"
    }
}
