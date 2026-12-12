package com.obscurecam

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.MeteringRectangle
import android.media.ImageReader
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.MediaStore
import android.util.Range
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.io.FileDescriptor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** A small Camera2 lifecycle/controller. All camera callbacks run on a dedicated handler. */
class Camera2Engine(
    private val context: Context,
    private val onStatus: (String) -> Unit,
    private val onPhotoSaved: (Uri) -> Unit,
    private val onRecordingChanged: (Boolean) -> Unit,
    private val onError: (String) -> Unit
) {
    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val thread = HandlerThread("ObscureCAM-Camera2").apply { start() }
    private val cameraHandler = Handler(thread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var textureView: TextureView? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewBuilder: CaptureRequest.Builder? = null
    private var cameraId: String? = null
    private var lensFacing = CameraCharacteristics.LENS_FACING_BACK
    private var flashMode = FLASH_OFF
    private var effect = EFFECT_ORIGINAL
    private var portrait = false
    private var zoom = 1f
    private var exposure = 0
    private var recording = false
    private var recorder: MediaRecorder? = null
    private var recordingUri: Uri? = null
    private var recordingDescriptor: android.os.ParcelFileDescriptor? = null
    private var slowMotion = false
    private var paused = false
    private var closing = false

    fun attach(view: TextureView) {
        if (textureView === view) return
        textureView = view
        view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                openCamera()
            }
            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                surface.setDefaultBufferSize(width.coerceAtLeast(1), height.coerceAtLeast(1))
            }
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                closeCurrentDevice()
                return true
            }
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }
        if (view.isAvailable) openCamera()
    }

    private fun openCamera() {
        if (closing || paused || camera != null || ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return
        try {
            val ids = manager.cameraIdList
            val selected = ids.firstOrNull { id -> manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == lensFacing }
                ?: ids.firstOrNull()
            if (selected == null) { postError("Kamera tidak ditemukan di perangkat ini."); return }
            cameraId = selected
            val characteristics = manager.getCameraCharacteristics(selected)
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val previewSize = map?.getOutputSizes(SurfaceTexture::class.java)?.filter { it.width <= 1920 && it.height <= 1920 }
                ?.maxByOrNull { it.width.toLong() * it.height } ?: Size(1280, 720)
            textureView?.surfaceTexture?.setDefaultBufferSize(previewSize.width, previewSize.height)
            val photoSize = map?.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height } ?: Size(1920, 1080)
            imageReader?.close()
            imageReader = ImageReader.newInstance(photoSize.width, photoSize.height, ImageFormat.JPEG, 2).also { reader ->
                reader.setOnImageAvailableListener({ source -> saveLatestImage(source) }, cameraHandler)
            }
            manager.openCamera(selected, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    camera = device
                    postStatus("CAMERA READY")
                    createPreviewSession()
                }
                override fun onDisconnected(device: CameraDevice) { device.close(); if (camera === device) camera = null; postStatus("CAMERA DISCONNECTED") }
                override fun onError(device: CameraDevice, error: Int) {
                    device.close(); if (camera === device) camera = null
                    postError("Camera2 gagal membuka kamera ($error). Coba kamera lain atau mulai ulang aplikasi.")
                }
            }, cameraHandler)
        } catch (security: SecurityException) {
            postError("Izin kamera diperlukan untuk membuka viewfinder.")
        } catch (error: Exception) {
            postError(error.message ?: "Tidak dapat membuka kamera.")
        }
    }

    private fun createPreviewSession() {
        val device = camera ?: return
        val texture = textureView?.surfaceTexture ?: return
        val readerSurface = imageReader?.surface ?: return
        try {
            val characteristics = manager.getCameraCharacteristics(cameraId!!)
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val previewSize = map?.getOutputSizes(SurfaceTexture::class.java)?.filter { it.width <= 1920 && it.height <= 1920 }
                ?.maxByOrNull { it.width.toLong() * it.height } ?: Size(1280, 720)
            texture.setDefaultBufferSize(previewSize.width, previewSize.height)
            val previewSurface = Surface(texture)
            val builder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(previewSurface)
                applyCameraOptions(this)
            }
            previewBuilder = builder
            @Suppress("DEPRECATION")
            device.createCaptureSession(listOf(previewSurface, readerSurface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(newSession: CameraCaptureSession) {
                    if (camera !== device) { newSession.close(); return }
                    session?.close(); session = newSession
                    try { newSession.setRepeatingRequest(builder.build(), null, cameraHandler) }
                    catch (error: Exception) { postError("Preview gagal dimulai: ${error.localizedMessage ?: "unknown"}") }
                }
                override fun onConfigureFailed(failedSession: CameraCaptureSession) { postError("Perangkat tidak dapat menyiapkan sesi kamera.") }
            }, cameraHandler)
        } catch (error: Exception) { postError(error.message ?: "Gagal menyiapkan kamera.") }
    }

    private fun applyCameraOptions(builder: CaptureRequest.Builder) {
        val characteristics = cameraId?.let { runCatching { manager.getCameraCharacteristics(it) }.getOrNull() } ?: return
        builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
        val flashAvailable = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        if (flashAvailable) {
            when (flashMode) {
                FLASH_AUTO -> { builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH); builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF) }
                FLASH_ON -> { builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH); builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF) }
                else -> { builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON); builder.set(CaptureRequest.FLASH_MODE, CaptureRequest.FLASH_MODE_OFF) }
            }
        } else builder.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        val availableEffects = characteristics.get(CameraCharacteristics.CONTROL_AVAILABLE_EFFECTS)?.toSet().orEmpty()
        val requestedEffect = when (effect) {
            EFFECT_MONO -> CameraMetadata.CONTROL_EFFECT_MODE_MONO
            EFFECT_WARM -> CameraMetadata.CONTROL_EFFECT_MODE_SEPIA
            EFFECT_AQUA -> CameraMetadata.CONTROL_EFFECT_MODE_AQUA
            else -> CameraMetadata.CONTROL_EFFECT_MODE_OFF
        }
        builder.set(CaptureRequest.CONTROL_EFFECT_MODE, if (requestedEffect in availableEffects) requestedEffect else CameraMetadata.CONTROL_EFFECT_MODE_OFF)
        val scenes = characteristics.get(CameraCharacteristics.CONTROL_AVAILABLE_SCENE_MODES)?.toSet().orEmpty()
        if (portrait && CameraMetadata.CONTROL_SCENE_MODE_PORTRAIT in scenes) {
            builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_USE_SCENE_MODE)
            builder.set(CaptureRequest.CONTROL_SCENE_MODE, CameraMetadata.CONTROL_SCENE_MODE_PORTRAIT)
        } else {
            builder.set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
        }
        val range = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        if (range != null && zoom > 1f) {
            val cropWidth = (range.width() / zoom).toInt().coerceAtLeast(1)
            val cropHeight = (range.height() / zoom).toInt().coerceAtLeast(1)
            val left = (range.width() - cropWidth) / 2
            val top = (range.height() - cropHeight) / 2
            builder.set(CaptureRequest.SCALER_CROP_REGION, Rect(left, top, left + cropWidth, top + cropHeight))
        }
        val evRange = characteristics.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        if (evRange != null) builder.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposure.coerceIn(evRange.lower, evRange.upper))
        val fpsRanges = characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
        val desiredFps = if (slowMotion) 60 else 30
        val fps = fpsRanges.filter { it.upper >= desiredFps }.minByOrNull { it.upper - desiredFps }
            ?: fpsRanges.firstOrNull { it.lower <= 30 && it.upper >= 30 }
        if (fps != null) builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fps)
    }

    fun takePhoto() {
        val device = camera ?: return
        val activeSession = session ?: return
        val reader = imageReader ?: return
        try {
            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                addTarget(reader.surface)
                applyCameraOptions(this)
                set(CaptureRequest.JPEG_ORIENTATION, jpegOrientation())
            }
            activeSession.capture(request.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, result: android.hardware.camera2.TotalCaptureResult) {
                    try { previewBuilder?.let { s.setRepeatingRequest(it.build(), null, cameraHandler) } } catch (_: Exception) { }
                }
            }, cameraHandler)
        } catch (error: Exception) { postError("Foto gagal diambil: ${error.localizedMessage ?: "unknown"}") }
    }

    private fun saveLatestImage(reader: ImageReader) {
        val image = reader.acquireLatestImage() ?: return
        try {
            val buffer = image.planes[0].buffer
            val bytes = ByteArray(buffer.remaining()).also(buffer::get)
            val name = "ObscureCAM_${timestamp()}.jpg"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ObscureCAM")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Tidak bisa membuat file foto")
            context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                ?: throw IllegalStateException("Tidak bisa menyimpan file foto")
            if (Build.VERSION.SDK_INT >= 29) context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            mainHandler.post { onPhotoSaved(uri); postStatus("FOTO TERSIMPAN") }
        } catch (error: Exception) { postError("Gagal menyimpan foto: ${error.localizedMessage ?: "unknown"}") }
        finally { image.close() }
    }

    fun setFlash(mode: Int) { flashMode = mode; updatePreview() }
    fun setEffect(value: Int) { effect = value; updatePreview() }
    fun setPortrait(enabled: Boolean) { portrait = enabled; updatePreview() }
    fun setZoom(value: Float) { zoom = value.coerceIn(1f, 8f); updatePreview() }
    fun setExposure(value: Int) { exposure = value.coerceIn(-6, 6); updatePreview() }

    private fun updatePreview() {
        val active = session ?: return
        val builder = previewBuilder ?: return
        try { applyCameraOptions(builder); active.setRepeatingRequest(builder.build(), null, cameraHandler) }
        catch (_: Exception) { }
    }

    fun switchCamera() {
        if (recording) return
        lensFacing = if (lensFacing == CameraCharacteristics.LENS_FACING_BACK) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        closeCurrentDevice()
        openCamera()
    }

    fun startVideo(slow: Boolean) {
        if (recording || camera == null) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            postError("Izin mikrofon diperlukan untuk merekam video.")
            return
        }
        slowMotion = slow
        try {
            val device = camera ?: return
            val texture = textureView?.surfaceTexture ?: return
            val characteristics = manager.getCameraCharacteristics(cameraId!!)
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val regularSize = map?.getOutputSizes(MediaRecorder::class.java)
                ?.filter { it.width <= 1920 && it.height <= 1080 }
                ?.minByOrNull { kotlin.math.abs(it.width * it.height - 1280 * 720) } ?: Size(1280, 720)
            val highSpeedSize = if (slow) map?.highSpeedVideoSizes?.filter { it.width <= 1920 && it.height <= 1080 }
                ?.maxByOrNull { it.width.toLong() * it.height } else null
            val highSpeedRange = highSpeedSize?.let { selected ->
                map?.getHighSpeedVideoFpsRangesFor(selected)?.filter { it.upper in 60..120 }?.maxByOrNull { it.upper }
            }
            val useHighSpeed = highSpeedSize != null && highSpeedRange != null
            val size = if (useHighSpeed) highSpeedSize!! else regularSize
            val fps = if (useHighSpeed) highSpeedRange!!.upper else 30
            val name = "ObscureCAM_${timestamp()}.mp4"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= 29) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/ObscureCAM")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            val uri = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Tidak bisa membuat file video")
            val descriptor = context.contentResolver.openFileDescriptor(uri, "rw")
                ?: throw IllegalStateException("Tidak bisa membuka file video")
            val mediaRecorder = MediaRecorder().apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setVideoSource(MediaRecorder.VideoSource.SURFACE)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setOutputFile(descriptor.fileDescriptor)
                setVideoEncodingBitRate(8_000_000)
                setVideoFrameRate(fps)
                setVideoSize(size.width, size.height)
                setVideoEncoder(MediaRecorder.VideoEncoder.H264)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioEncodingBitRate(128_000)
                setAudioSamplingRate(44_100)
                setOrientationHint(jpegOrientation())
                prepare()
            }
            recordingUri = uri
            recordingDescriptor = descriptor
            recorder = mediaRecorder
            texture.setDefaultBufferSize(size.width, size.height)
            val previewSurface = Surface(texture)
            session?.close(); session = null
            val recordBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                addTarget(previewSurface)
                addTarget(mediaRecorder.surface)
                if (useHighSpeed) {
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                    set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, highSpeedRange!!)
                } else {
                    applyCameraOptions(this)
                }
            }
            val callback = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(newSession: CameraCaptureSession) {
                    if (camera !== device) { newSession.close(); return }
                    session = newSession
                    try {
                        if (useHighSpeed) {
                            val highSpeedSession = newSession as android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
                            highSpeedSession.setRepeatingBurst(highSpeedSession.createHighSpeedRequestList(recordBuilder.build()), null, cameraHandler)
                        } else {
                            newSession.setRepeatingRequest(recordBuilder.build(), null, cameraHandler)
                        }
                        mediaRecorder.start()
                        recording = true
                        mainHandler.post {
                            onRecordingChanged(true)
                            postStatus(if (useHighSpeed) "SLOW MOTION · ${fps} FPS" else if (slow) "SLOW-MO UNSUPPORTED · 30 FPS" else "RECORDING")
                        }
                    } catch (error: Exception) { postError("Video tidak dapat dimulai: ${error.localizedMessage ?: "unknown"}"); finishVideo(false) }
                }
                override fun onConfigureFailed(failedSession: CameraCaptureSession) {
                    postError("Sesi video tidak didukung; coba resolusi lebih rendah.")
                    finishVideo(false)
                }
            }
            if (useHighSpeed) {
                device.createConstrainedHighSpeedCaptureSession(listOf(previewSurface, mediaRecorder.surface), callback, cameraHandler)
            } else {
                @Suppress("DEPRECATION")
                device.createCaptureSession(listOf(previewSurface, mediaRecorder.surface), callback, cameraHandler)
            }
        } catch (error: Exception) {
            postError("Gagal menyiapkan video: ${error.localizedMessage ?: "unknown"}")
            finishVideo(false)
        }
    }

    fun stopVideo() = finishVideo(true)

    private fun finishVideo(save: Boolean) {
        val wasRecording = recording
        recording = false
        try { if (wasRecording) recorder?.stop() } catch (_: RuntimeException) { }
        try { recorder?.reset(); recorder?.release() } catch (_: Exception) { }
        recorder = null
        try { recordingDescriptor?.close() } catch (_: Exception) { }
        recordingDescriptor = null
        val uri = recordingUri
        recordingUri = null
        if (uri != null) {
            if (save && Build.VERSION.SDK_INT >= 29) {
                context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            } else if (!save) context.contentResolver.delete(uri, null, null)
        }
        mainHandler.post { onRecordingChanged(false); if (save) postStatus("VIDEO TERSIMPAN") }
        session?.close(); session = null
        if (!closing && camera != null) createPreviewSession()
    }

    fun focusAt(x: Float, y: Float, width: Int, height: Int) {
        val device = camera ?: return
        val active = session ?: return
        val builder = previewBuilder ?: return
        val sensor = runCatching { manager.getCameraCharacteristics(cameraId!!).get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) }.getOrNull() ?: return
        val centerX = (x / width.coerceAtLeast(1) * sensor.width()).toInt().coerceIn(0, sensor.width())
        val centerY = (y / height.coerceAtLeast(1) * sensor.height()).toInt().coerceIn(0, sensor.height())
        val area = MeteringRectangle(Rect((centerX - 120).coerceAtLeast(0), (centerY - 120).coerceAtLeast(0), (centerX + 120).coerceAtMost(sensor.width()), (centerY + 120).coerceAtMost(sensor.height())), MeteringRectangle.METERING_WEIGHT_MAX)
        try {
            builder.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(area))
            builder.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(area))
            builder.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            active.capture(builder.build(), null, cameraHandler)
            builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
            active.setRepeatingRequest(builder.build(), null, cameraHandler)
        } catch (_: Exception) { }
    }

    private fun jpegOrientation(): Int {
        val rotation = (context as? android.app.Activity)?.windowManager?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        val degrees = when (rotation) { Surface.ROTATION_90 -> 90; Surface.ROTATION_180 -> 180; Surface.ROTATION_270 -> 270; else -> 0 }
        val orientation = cameraId?.let { runCatching { manager.getCameraCharacteristics(it).get(CameraCharacteristics.SENSOR_ORIENTATION) }.getOrNull() } ?: 90
        return (orientation + degrees + 270) % 360
    }

    private fun closeCurrentDevice() {
        try { session?.close() } catch (_: Exception) { }
        session = null
        try { camera?.close() } catch (_: Exception) { }
        camera = null
        previewBuilder = null
        try { imageReader?.close() } catch (_: Exception) { }
        imageReader = null
    }

    fun pause() {
        paused = true
        if (recording) finishVideo(false)
        closeCurrentDevice()
        postStatus("CAMERA PAUSED")
    }

    fun resume() {
        if (closing) return
        paused = false
        if (textureView?.isAvailable == true) openCamera()
    }

    fun close() {
        closing = true
        if (recording) finishVideo(false)
        closeCurrentDevice()
        try { thread.quitSafely() } catch (_: Exception) { }
    }

    private fun timestamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
    private fun postStatus(value: String) = mainHandler.post { onStatus(value) }
    private fun postError(value: String) = mainHandler.post { onError(value); Toast.makeText(context, value, Toast.LENGTH_SHORT).show() }

    companion object {
        const val FLASH_OFF = 0
        const val FLASH_AUTO = 1
        const val FLASH_ON = 2
        const val EFFECT_ORIGINAL = 0
        const val EFFECT_MONO = 1
        const val EFFECT_WARM = 2
        const val EFFECT_AQUA = 3
    }
}
