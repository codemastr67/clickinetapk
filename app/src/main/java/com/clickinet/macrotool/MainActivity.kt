package com.clickinet.macrotool

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity(), MacroManager.Listener {

    private lateinit var grantOverlayButton: Button
    private lateinit var grantAccessibilityButton: Button
    private lateinit var recordButton: Button
    private lateinit var playbackButton: Button
    private lateinit var saveButton: Button
    private lateinit var loadButton: Button
    private lateinit var statusLabel: TextView
    private lateinit var countLabel: TextView
    private lateinit var logText: TextView
    private lateinit var logScroll: ScrollView

    private var playbackRunning = false

    private val createDocumentLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            if (uri != null) writeMacroTo(uri)
        }

    private val openDocumentLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) readMacroFrom(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        grantOverlayButton = findViewById(R.id.grantOverlayButton)
        grantAccessibilityButton = findViewById(R.id.grantAccessibilityButton)
        recordButton = findViewById(R.id.recordButton)
        playbackButton = findViewById(R.id.playbackButton)
        saveButton = findViewById(R.id.saveButton)
        loadButton = findViewById(R.id.loadButton)
        statusLabel = findViewById(R.id.statusLabel)
        countLabel = findViewById(R.id.countLabel)
        logText = findViewById(R.id.logText)
        logScroll = findViewById(R.id.logScroll)

        grantOverlayButton.setOnClickListener {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        grantAccessibilityButton.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        recordButton.setOnClickListener { onRecordClicked() }
        playbackButton.setOnClickListener { onPlaybackClicked() }
        saveButton.setOnClickListener { createDocumentLauncher.launch("macro.cnet") }
        loadButton.setOnClickListener { openDocumentLauncher.launch(arrayOf("*/*")) }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(this, arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        MacroManager.setListener(this)
        refreshPermissionUi()
        updateUiState()
    }

    override fun onPause() {
        MacroManager.setListener(null)
        super.onPause()
    }

    // -- Permission checks --

    private fun hasOverlayPermission(): Boolean = Settings.canDrawOverlays(this)

    private fun hasAccessibilityPermission(): Boolean {
        val expected = ComponentName(this, MacroAccessibilityService::class.java).flattenToString()
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        while (splitter.hasNext()) {
            if (splitter.next().equals(expected, ignoreCase = true)) return true
        }
        return false
    }

    private fun refreshPermissionUi() {
        val overlayOk = hasOverlayPermission()
        val axOk = hasAccessibilityPermission()

        grantOverlayButton.visibility = if (overlayOk) android.view.View.GONE else android.view.View.VISIBLE
        grantAccessibilityButton.visibility = if (axOk) android.view.View.GONE else android.view.View.VISIBLE

        val bothGranted = overlayOk && axOk
        recordButton.isEnabled = bothGranted
        if (!bothGranted) {
            statusLabel.text = "Status: Grant the permissions above to enable recording/playback"
        } else if (statusLabel.text.startsWith("Status: Grant")) {
            statusLabel.text = "Status: Idle"
        }
    }

    // -- Actions --

    private fun onRecordClicked() {
        if (!hasOverlayPermission() || !hasAccessibilityPermission()) {
            refreshPermissionUi()
            return
        }
        val intent = Intent(this, OverlayService::class.java)
        if (!MacroManager.isRecording) {
            appendLog("Starting overlay — switch to any app; tap the floating dot or use the button below to stop.")
            intent.action = OverlayService.ACTION_START_RECORDING
        } else {
            intent.action = OverlayService.ACTION_STOP_RECORDING
        }
        ContextCompat.startForegroundService(this, intent)
    }

    private fun onPlaybackClicked() {
        if (MacroManager.eventCount() == 0 || playbackRunning) return
        if (!hasAccessibilityPermission()) {
            refreshPermissionUi()
            return
        }

        playbackRunning = true
        updateUiState()
        appendLog("Playback started.")
        statusLabel.text = "Status: Playing back..."

        Thread {
            MacroManager.playback()
        }.start()
    }

    private fun writeMacroTo(uri: Uri) {
        try {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(MacroManager.serialize())
            }
            appendLog("Macro successfully saved.")
        } catch (e: Exception) {
            appendLog("Error: Could not write file. (${e.localizedMessage})")
        }
    }

    private fun readMacroFrom(uri: Uri) {
        statusLabel.text = "Status: Loading macro..."
        Thread {
            var events: List<InputEvent>? = null
            var error: String? = null
            try {
                contentResolver.openInputStream(uri)?.use { input ->
                    val bytes = input.readBytes()
                    events = MacroManager.deserialize(bytes)
                    if (events == null) error = "File is too short or malformed."
                } ?: run { error = "Could not open file for reading." }
            } catch (e: Exception) {
                error = e.localizedMessage ?: "Unknown error."
            }

            runOnUiThread {
                statusLabel.text = "Status: Idle"
                val loaded = events
                if (loaded != null) {
                    MacroManager.replaceBuffer(loaded)
                    appendLog("Macro successfully loaded. ${loaded.size} events.")
                } else {
                    appendLog("Error: ${error ?: "Unknown error."}")
                }
                updateUiState()
            }
        }.start()
    }

    // -- MacroManager.Listener --

    override fun onLog(line: String) = runOnUiThread { appendLog(line) }

    override fun onBufferChanged(count: Int) = runOnUiThread {
        countLabel.text = "Events recorded: $count"
        updateUiState()
    }

    override fun onRecordingStateChanged(recording: Boolean) = runOnUiThread {
        recordButton.text = if (recording) "Stop Recording" else "Start Recording"
        statusLabel.text = if (recording) "Status: Recording... switch apps and interact normally" else "Status: Idle"
        updateUiState()
    }

    override fun onPlaybackProgress(current: Int, total: Int) = runOnUiThread {
        statusLabel.text = "Status: Playing back... ($current/$total)"
    }

    override fun onPlaybackFinished() = runOnUiThread {
        playbackRunning = false
        statusLabel.text = "Status: Idle"
        appendLog("Playback finished.")
        updateUiState()
    }

    // -- UI helpers --

    private fun appendLog(line: String) {
        logText.append(if (logText.text.isEmpty()) line else "\n$line")
        logScroll.post { logScroll.fullScroll(android.view.View.FOCUS_DOWN) }
    }

    private fun updateUiState() {
        val hasEvents = MacroManager.eventCount() > 0
        val active = MacroManager.isRecording || playbackRunning
        playbackButton.isEnabled = hasEvents && !active
        saveButton.isEnabled = hasEvents && !active
        loadButton.isEnabled = !active
        recordButton.isEnabled = !playbackRunning && hasOverlayPermission() && hasAccessibilityPermission()
    }
}
