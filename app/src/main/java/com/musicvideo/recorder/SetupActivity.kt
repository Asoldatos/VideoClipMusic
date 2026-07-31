package com.musicvideo.recorder

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton

class SetupActivity : AppCompatActivity() {

    private var selectedAudioUri: Uri? = null

    private lateinit var resolutionSpinner: Spinner
    private lateinit var stabilizationSwitch: Switch
    private lateinit var audioFileText: TextView
    private lateinit var startButton: MaterialButton

    private val resolutionOptions = listOf(
        "4K (3840x2160) @30fps" to Prefs.RES_4K,
        "1080p (1920x1080) @30fps" to Prefs.RES_1080P,
        "720p (1280x720) @30fps" to Prefs.RES_720P
    )

    private val audioPickerLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: SecurityException) {
                // Some providers don't support persistable permissions; ignore.
            }
            selectedAudioUri = uri
            audioFileText.text = queryFileName(uri) ?: uri.toString()
            updateStartButtonState()
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val allGranted = results.values.all { it }
        if (!allGranted) {
            Toast.makeText(
                this,
                "Camera and microphone permissions are required to record.",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_setup)

        resolutionSpinner = findViewById(R.id.resolutionSpinner)
        stabilizationSwitch = findViewById(R.id.stabilizationSwitch)
        audioFileText = findViewById(R.id.audioFileText)
        startButton = findViewById(R.id.startButton)

        val adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_item,
            resolutionOptions.map { it.first }
        )
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        resolutionSpinner.adapter = adapter
        resolutionSpinner.setSelection(1) // default 1080p

        findViewById<MaterialButton>(R.id.chooseAudioButton).setOnClickListener {
            audioPickerLauncher.launch(arrayOf("audio/*"))
        }

        startButton.setOnClickListener { onStartClicked() }

        requestRuntimePermissions()
    }

    private fun requestRuntimePermissions() {
        val needed = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            needed.add(Manifest.permission.READ_MEDIA_AUDIO)
            needed.add(Manifest.permission.READ_MEDIA_VIDEO)
        } else {
            needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        val toRequest = needed.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (toRequest.isNotEmpty()) {
            permissionLauncher.launch(toRequest.toTypedArray())
        }
    }

    private fun queryFileName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && cursor.moveToFirst()) cursor.getString(nameIndex) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun updateStartButtonState() {
        startButton.isEnabled = selectedAudioUri != null
    }

    private fun onStartClicked() {
        val audioUri = selectedAudioUri ?: run {
            Toast.makeText(this, "Please choose an audio file first.", Toast.LENGTH_SHORT).show()
            return
        }
        val resolutionKey = resolutionOptions[resolutionSpinner.selectedItemPosition].second
        Prefs.save(
            this,
            resolutionKey,
            stabilizationSwitch.isChecked,
            audioUri.toString()
        )
        startActivity(Intent(this, RecordActivity::class.java))
        finish()
    }
}
