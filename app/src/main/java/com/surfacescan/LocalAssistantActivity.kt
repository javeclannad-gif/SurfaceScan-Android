package com.surfacescan

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.SamplerConfig
import java.io.File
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

    private val modelFile: File by lazy { File(filesDir, "assistant_model.litertlm") }
    private val scanContext: String by lazy {
        intent.getStringExtra(EXTRA_SCAN_CONTEXT) ?: "No current scan context was supplied."
    }

    private val modelPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importModel(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        if (modelFile.exists() && modelFile.length() > 0L) {
            loadModel()
        } else {
            setStatus("No local language model installed. Import a .litertlm model to begin.")
        }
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

        val modelButton = Button(this).apply {
            text = "IMPORT LOCAL MODEL"
            setOnClickListener { modelPicker.launch(arrayOf("*/*")) }
        }
        root.addView(modelButton)

        val scroll = ScrollView(this)
        transcript = TextView(this).apply {
            textSize = 15f
            setTextColor(0xFFE6EDF5.toInt())
            setPadding(4, 14, 4, 14)
            text = "Welcome to SurfaceScan AI.\nImport a compatible .litertlm model to start an offline conversation."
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

    private fun importModel(uri: Uri) {
        setStatus("Importing model into private app storage…")
        sendButton.isEnabled = false
        worker.execute {
            try {
                val displayName = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
                if (displayName != null && !displayName.endsWith(".litertlm", ignoreCase = true)) {
                    throw IllegalArgumentException("Choose a .litertlm model file.")
                }
                releaseModel()
                val temp = File(filesDir, "assistant_model.importing")
                temp.delete()
                contentResolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().buffered().use { output -> input.copyTo(output) }
                } ?: throw IllegalStateException("Could not open the selected file.")
                if (temp.length() == 0L) throw IllegalStateException("The selected model file is empty.")
                if (modelFile.exists() && !modelFile.delete()) {
                    throw IllegalStateException("Could not replace the previous model file.")
                }
                if (!temp.renameTo(modelFile)) throw IllegalStateException("Could not save the model file.")
                runOnUiThread {
                    transcript.text = "Model imported: ${displayName ?: "local model"}\n"
                    setStatus("Model imported. Initializing offline inference…")
                }
                initializeModel()
            } catch (error: Exception) {
                runOnUiThread {
                    setStatus("Import failed: ${error.message ?: "unknown error"}")
                    sendButton.isEnabled = false
                }
            }
        }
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
                        "You are SurfaceScan AI, an offline surface-inspection assistant. " +
                            "Explain model findings clearly, distinguish AI candidate detections from confirmed defects, " +
                            "never claim that a structure is safe based only on camera predictions, and state uncertainty. " +
                            "Use the current scan context when relevant: $scanContext"
                    ),
                    samplerConfig = SamplerConfig(topK = 20, topP = 0.9, temperature = 0.35)
                )
            )
            runOnUiThread {
                setStatus("LOCAL AI READY • CPU backend • Offline")
                sendButton.isEnabled = true
                transcript.append("\nAssistant initialized. Your messages stay on this device.\n")
            }
        } catch (error: Exception) {
            try { releaseModel() } catch (_: Exception) { }
            runOnUiThread {
                setStatus("Model could not start: ${error.message ?: "check model compatibility"}")
                sendButton.isEnabled = false
            }
        }
    }

    private fun sendPrompt() {
        val question = prompt.text.toString().trim()
        if (question.isEmpty()) return
        val activeConversation = conversation ?: run {
            setStatus("Import a compatible .litertlm model first.")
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
    }
}
