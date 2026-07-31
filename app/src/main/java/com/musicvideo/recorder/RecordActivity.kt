package com.musicvideo.recorder

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.app.ProgressDialog
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.util.Log
import android.util.Range
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class RecordActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "RecordActivity"
    }

    private lateinit var previewView: PreviewView
    private lateinit var recordButton: MaterialButton
    private lateinit var finishButton: MaterialButton
    private lateinit var clipsCountText: TextView
    private lateinit var recordingIndicator: View

    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var mediaPlayer: MediaPlayer? = null
    private val segmentFiles = mutableListOf<File>()
    private var isRecording = false
    private var isFinishing2 = false

    private lateinit var outputDir: File
    private lateinit var audioUri: Uri
    private var quality: Quality = Quality.FHD
    private var stabilizationEnabled = true

    private lateinit var cameraExecutor: ExecutorService

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Keep the screen on and edge-to-edge fullscreen while recording.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            )

        setContentView(R.layout.activity_record)

        previewView = findViewById(R.id.previewView)
        recordButton = findViewById(R.id.recordButton)
        finishButton = findViewById(R.id.finishButton)
        clipsCountText = findViewById(R.id.clipsCountText)
        recordingIndicator = findViewById(R.id.recordingIndicator)

        val resKey = Prefs.getResolution(this)
        quality = when (resKey) {
            Prefs.RES_4K -> Quality.UHD
            Prefs.RES_720P -> Quality.HD
            else -> Quality.FHD
        }
        stabilizationEnabled = Prefs.getStabilization(this)

        val audioUriString = Prefs.getAudioUri(this)
        if (audioUriString == null) {
            Toast.makeText(this, "No audio file configured.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        audioUri = Uri.parse(audioUriString)

        outputDir = File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), "session_${System.currentTimeMillis()}")
        outputDir.mkdirs()

        cameraExecutor = Executors.newSingleThreadExecutor()

        setupMediaPlayer()
        startCamera()
        updateClipsCountText()

        recordButton.setOnClickListener { toggleRecording() }
        finishButton.setOnClickListener { finishAndStitch() }
    }

    private fun setupMediaPlayer() {
        try {
            mediaPlayer = MediaPlayer().apply {
                setDataSource(applicationContext, audioUri)
                prepare()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to prepare audio track", e)
            Toast.makeText(this, "Could not load audio file.", Toast.LENGTH_LONG).show()
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            val cameraProvider = providerFuture.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(previewView.surfaceProvider)
            }

            val qualitySelector = QualitySelector.from(
                quality,
                FallbackStrategy.higherQualityOrLowerThan(quality)
            )
            val recorder = Recorder.Builder()
                .setQualitySelector(qualitySelector)
                .setExecutor(cameraExecutor)
                .build()

            val videoCaptureBuilder = VideoCapture.Builder(recorder)

            if (stabilizationEnabled) {
                val ext = Camera2Interop.Extender(videoCaptureBuilder)
                // Standard video stabilization (widely supported).
                ext.setCaptureRequestOption(
                    android.hardware.camera2.CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
                    android.hardware.camera2.CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
                )
                // Force a steady 30fps target for smooth, consistent motion.
                ext.setCaptureRequestOption(
                    android.hardware.camera2.CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    Range(30, 30)
                )
            } else {
                val ext = Camera2Interop.Extender(videoCaptureBuilder)
                ext.setCaptureRequestOption(
                    android.hardware.camera2.CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    Range(30, 30)
                )
            }

            videoCapture = videoCaptureBuilder.build()

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    videoCapture
                )
            } catch (e: Exception) {
                Log.e(TAG, "Camera bind failed", e)
                Toast.makeText(this, "Failed to start camera: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @SuppressLint("MissingPermission")
    private fun toggleRecording() {
        if (!isRecording) startSegment() else stopSegment()
    }

    @SuppressLint("MissingPermission")
    private fun startSegment() {
        val vc = videoCapture ?: return
        val file = File(outputDir, "segment_${String.format("%03d", segmentFiles.size + 1)}.mp4")
        val outputOptions = FileOutputOptions.Builder(file).build()

        activeRecording = vc.output.prepareRecording(this, outputOptions)
            .start(ContextCompat.getMainExecutor(this)) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> {
                        Log.d(TAG, "Recording started: ${file.name}")
                    }
                    is VideoRecordEvent.Finalize -> {
                        if (!event.hasError()) {
                            segmentFiles.add(file)
                            updateClipsCountText()
                        } else {
                            Log.e(TAG, "Recording error: ${event.error}")
                            Toast.makeText(
                                this,
                                "Clip recording error (code ${event.error})",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    else -> {}
                }
            }

        // Resume (or start) the music from wherever it left off.
        try {
            mediaPlayer?.start()
        } catch (e: Exception) {
            Log.e(TAG, "Audio start failed", e)
        }

        isRecording = true
        recordButton.text = getString(R.string.btn_stop)
        recordingIndicator.visibility = View.VISIBLE
        finishButton.isEnabled = false
    }

    private fun stopSegment() {
        activeRecording?.stop()
        activeRecording = null

        try {
            mediaPlayer?.pause()
        } catch (e: Exception) {
            Log.e(TAG, "Audio pause failed", e)
        }

        isRecording = false
        recordButton.text = getString(R.string.btn_record)
        recordingIndicator.visibility = View.INVISIBLE
        finishButton.isEnabled = true
    }

    private fun updateClipsCountText() {
        clipsCountText.text = getString(R.string.clips_recorded, segmentFiles.size)
    }

    private fun finishAndStitch() {
        if (isFinishing2) return
        if (isRecording) stopSegment()

        if (segmentFiles.isEmpty()) {
            Toast.makeText(this, "Record at least one clip first.", Toast.LENGTH_SHORT).show()
            return
        }

        isFinishing2 = true
        recordButton.isEnabled = false
        finishButton.isEnabled = false

        val progressDialog = ProgressDialog(this).apply {
            setTitle(getString(R.string.stitching_title))
            setMessage(getString(R.string.stitching_message))
            setCancelable(false)
            show()
        }

        mediaPlayer?.release()
        mediaPlayer = null

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val concatVideo = File(outputDir, "concat_video.mp4")
                VideoStitcher.concatenateVideos(segmentFiles, concatVideo)

                val moviesDir = getExternalFilesDir(Environment.DIRECTORY_MOVIES)
                val finalFile = File(moviesDir, "music_video_${System.currentTimeMillis()}.mp4")

                VideoStitcher.muxAudioOntoVideo(
                    applicationContext,
                    concatVideo,
                    audioUri,
                    finalFile
                )

                val publicUri = MediaStoreHelper.publishToMovies(applicationContext, finalFile)

                withContext(Dispatchers.Main) {
                    progressDialog.dismiss()
                    showDoneDialog(publicUri?.toString() ?: finalFile.absolutePath)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Stitching failed", e)
                withContext(Dispatchers.Main) {
                    progressDialog.dismiss()
                    AlertDialog.Builder(this@RecordActivity)
                        .setTitle("Stitching failed")
                        .setMessage(e.message ?: "Unknown error")
                        .setPositiveButton("OK") { _, _ -> finish() }
                        .setCancelable(false)
                        .show()
                }
            }
        }
    }

    private fun showDoneDialog(location: String) {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.done_title))
            .setMessage(getString(R.string.done_message, location))
            .setPositiveButton("OK") { _, _ -> finish() }
            .setCancelable(false)
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        mediaPlayer?.release()
        mediaPlayer = null
        if (::cameraExecutor.isInitialized) cameraExecutor.shutdown()
    }
}
