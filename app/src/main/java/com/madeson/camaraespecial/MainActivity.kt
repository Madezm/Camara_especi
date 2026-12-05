package com.madeson.camaraespecial

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.core.content.PermissionChecker
import com.madeson.camaraespecial.databinding.ActivityMainBinding
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK

    private var flashOn = false
    private var gridOn = false
    private var timerSeconds = 0
    private var qualityIndex = 0
    private val qualityNames = listOf("4K", "1080p", "720p")
    private val qualities = listOf(Quality.UHD, Quality.FHD, Quality.HD)

    private val handler = Handler(Looper.getMainLooper())
    private var seconds = 0
    private val timerRunnable = object : Runnable {
        override fun run() {
            seconds++
            binding.timerText.text =
                String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60)
            handler.postDelayed(this, 1000)
        }
    }

    private val permissions = arrayOf(
        Manifest.permission.CAMERA,
        Manifest.permission.RECORD_AUDIO
    )

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
            if (result.values.all { it }) {
                startCamera()
            } else {
                Toast.makeText(this, "Se necesitan los permisos de cámara y micrófono", Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            permissionLauncher.launch(permissions)
        }

        binding.photoButton.setOnClickListener { photoWithTimer() }
        binding.recordButton.setOnClickListener { toggleRecording() }

        binding.flipButton.setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK) {
                CameraSelector.LENS_FACING_FRONT
            } else {
                CameraSelector.LENS_FACING_BACK
            }
            startCamera()
        }

        binding.flashButton.setOnClickListener {
            flashOn = !flashOn
            binding.flashButton.text = if (flashOn) "Flash: sí" else "Flash: no"
            applyFlash()
        }

        binding.gridButton.setOnClickListener {
            gridOn = !gridOn
            binding.gridOverlay.visibility = if (gridOn) View.VISIBLE else View.GONE
            binding.gridButton.text = if (gridOn) "Cuadrícula: sí" else "Cuadrícula: no"
        }

        binding.timerButton.setOnClickListener {
            timerSeconds = if (timerSeconds >= 10) 0 else timerSeconds + 1
            binding.timerButton.text =
                if (timerSeconds == 0) "Temporizador: no" else "Temporizador: ${timerSeconds}s"
        }

        binding.qualityButton.setOnClickListener {
            if (recording != null) return@setOnClickListener
            qualityIndex = (qualityIndex + 1) % qualities.size
            binding.qualityButton.text = "Video: ${qualityNames[qualityIndex]}"
            startCamera()
        }

        binding.zoomSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) camera?.cameraControl?.setLinearZoom(progress / 100f)
            }
            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) {}
        })

        setupTapToFocus()
    }

    private fun allPermissionsGranted() = permissions.all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupTapToFocus() {
        binding.viewFinder.setOnTouchListener { view, event ->
            if (event.action == MotionEvent.ACTION_UP) {
                val cam = camera
                if (cam != null) {
                    val point = binding.viewFinder.meteringPointFactory.createPoint(event.x, event.y)
                    val action = FocusMeteringAction.Builder(point)
                        .setAutoCancelDuration(3, TimeUnit.SECONDS)
                        .build()
                    cam.cameraControl.startFocusAndMetering(action)
                }
                view.performClick()
            }
            true
        }
    }

    private fun applyFlash() {
        val cam = camera ?: return
        imageCapture?.flashMode =
            if (flashOn) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
        if (recording != null || !flashOn) {
            cam.cameraControl.enableTorch(flashOn && recording != null)
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = cameraProviderFuture.get()

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(binding.viewFinder.surfaceProvider)
            }

            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
                .setFlashMode(
                    if (flashOn) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
                )
                .build()

            val selected = qualities[qualityIndex]
            val recorder = Recorder.Builder()
                .setQualitySelector(
                    QualitySelector.from(
                        selected,
                        FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
                    )
                )
                .build()
            videoCapture = VideoCapture.withOutput(recorder)

            val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()

            try {
                cameraProvider.unbindAll()
                camera = cameraProvider.bindToLifecycle(
                    this, selector, preview, imageCapture, videoCapture
                )
                binding.zoomSeekBar.progress = 0
            } catch (e: Exception) {
                Toast.makeText(this, "No se pudo iniciar la cámara", Toast.LENGTH_LONG).show()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun photoWithTimer() {
        if (timerSeconds == 0) {
            takePhoto()
            return
        }
        binding.photoButton.isEnabled = false
        var remaining = timerSeconds
        binding.countdownText.visibility = View.VISIBLE
        val countdown = object : Runnable {
            override fun run() {
                if (remaining > 0) {
                    binding.countdownText.text = remaining.toString()
                    remaining--
                    handler.postDelayed(this, 1000)
                } else {
                    binding.countdownText.visibility = View.GONE
                    binding.photoButton.isEnabled = true
                    takePhoto()
                }
            }
        }
        handler.post(countdown)
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT > Build.VERSION_CODES.P) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/CamaraEspecial")
            }
        }
        val options = ImageCapture.OutputFileOptions.Builder(
            contentResolver, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
        ).build()

        capture.takePicture(options, ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    Toast.makeText(baseContext, "Foto guardada", Toast.LENGTH_SHORT).show()
                }
                override fun onError(exc: ImageCaptureException) {
                    Toast.makeText(baseContext, "Error al guardar la foto", Toast.LENGTH_SHORT).show()
                }
            })
    }

    private fun toggleRecording() {
        val capture = videoCapture ?: return

        val current = recording
        if (current != null) {
            current.stop()
            recording = null
            return
        }

        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT > Build.VERSION_CODES.P) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/CamaraEspecial")
            }
        }
        val options = MediaStoreOutputOptions.Builder(
            contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        ).setContentValues(values).build()

        var pending = capture.output.prepareRecording(this, options)
        if (PermissionChecker.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            == PermissionChecker.PERMISSION_GRANTED
        ) {
            pending = pending.withAudioEnabled()
        }

        recording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    binding.recordButton.text = "Detener"
                    seconds = 0
                    binding.timerText.text = "00:00"
                    binding.timerText.visibility = View.VISIBLE
                    handler.postDelayed(timerRunnable, 1000)
                    if (flashOn) camera?.cameraControl?.enableTorch(true)
                }
                is VideoRecordEvent.Finalize -> {
                    binding.recordButton.text = "Grabar"
                    binding.timerText.visibility = View.GONE
                    handler.removeCallbacks(timerRunnable)
                    camera?.cameraControl?.enableTorch(false)
                    val msg = if (!event.hasError()) "Video guardado" else "Error al guardar el video"
                    Toast.makeText(baseContext, msg, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
