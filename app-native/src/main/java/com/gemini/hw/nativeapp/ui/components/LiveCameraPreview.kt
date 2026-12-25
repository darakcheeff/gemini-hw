package com.gemini.hw.nativeapp.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.hardware.camera2.*
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.max

/**
 * Lightweight Camera2 controller backed by a TextureView.
 * Provides instant center-cropped preview and fast JPEG frame capture for Gemini Live.
 */
class LiveCameraController {
    internal var textureView: TextureView? = null

    fun captureFrameFile(context: Context, maxDim: Int = 1024): File? {
        val tv = textureView ?: return null
        if (!tv.isAvailable || tv.width <= 0 || tv.height <= 0) return null
        return try {
            val raw = tv.bitmap ?: return null
            val scale = if (max(raw.width, raw.height) > maxDim) {
                maxDim.toFloat() / max(raw.width, raw.height).toFloat()
            } else 1f
            val scaled = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    raw,
                    (raw.width * scale).toInt().coerceAtLeast(1),
                    (raw.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else raw

            val outFile = File(context.cacheDir, "live_cam_${System.currentTimeMillis()}.jpg")
            FileOutputStream(outFile).use { fos ->
                scaled.compress(Bitmap.CompressFormat.JPEG, 82, fos)
            }
            if (scaled !== raw) scaled.recycle()
            raw.recycle()
            Log.d("LiveCamera", "Captured frame: ${outFile.length()} bytes")
            outFile
        } catch (e: Exception) {
            Log.e("LiveCamera", "captureFrameFile failed: ${e.message}", e)
            null
        }
    }
}

@SuppressLint("MissingPermission")
@Composable
fun LiveCameraPreview(
    controller: LiveCameraController,
    useFrontCamera: Boolean,
    modifier: Modifier = Modifier
) {
    var textureViewRef by remember { mutableStateOf<TextureView?>(null) }

    AndroidView(
        factory = { ctx ->
            TextureView(ctx).also { tv ->
                controller.textureView = tv
                textureViewRef = tv
            }
        },
        modifier = modifier,
        update = { tv ->
            controller.textureView = tv
            textureViewRef = tv
        }
    )

    DisposableEffect(textureViewRef, useFrontCamera) {
        val tv = textureViewRef ?: return@DisposableEffect onDispose {}
        val ctx = tv.context
        val cameraManager = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val bgThread = HandlerThread("GeminiLiveCamera").apply { start() }
        val bgHandler = Handler(bgThread.looper)

        var cameraDevice: CameraDevice? = null
        var captureSession: CameraCaptureSession? = null
        var previewSize: Size? = null
        var isClosed = false

        fun applyCenterCropTransform(viewWidth: Int, viewHeight: Int) {
            val size = previewSize ?: return
            if (viewWidth <= 0 || viewHeight <= 0) return

            val windowManager = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            val rotation = windowManager?.defaultDisplay?.rotation ?: Surface.ROTATION_0
            val matrix = Matrix()
            val viewCenterX = viewWidth / 2f
            val viewCenterY = viewHeight / 2f

            val bufferW: Float
            val bufferH: Float
            if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
                bufferW = size.width.toFloat()
                bufferH = size.height.toFloat()
            } else {
                bufferW = size.height.toFloat()
                bufferH = size.width.toFloat()
            }

            val scaleX = viewWidth / bufferW
            val scaleY = viewHeight / bufferH
            val scale = max(scaleX, scaleY)
            // Undo default TextureView distortion and apply centerCrop scale
            matrix.postScale(
                (bufferW * scale) / viewWidth,
                (bufferH * scale) / viewHeight,
                viewCenterX,
                viewCenterY
            )
            if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) {
                matrix.postRotate((90 * (rotation - 2)).toFloat(), viewCenterX, viewCenterY)
            } else if (rotation == Surface.ROTATION_180) {
                matrix.postRotate(180f, viewCenterX, viewCenterY)
            }
            tv.post { tv.setTransform(matrix) }
        }

        fun pickCameraId(): String? {
            val desiredLens = if (useFrontCamera) {
                CameraCharacteristics.LENS_FACING_FRONT
            } else {
                CameraCharacteristics.LENS_FACING_BACK
            }
            return try {
                val ids = cameraManager.cameraIdList
                ids.firstOrNull { id ->
                    cameraManager.getCameraCharacteristics(id)
                        .get(CameraCharacteristics.LENS_FACING) == desiredLens
                } ?: ids.firstOrNull()
            } catch (e: Exception) {
                Log.e("LiveCamera", "pickCameraId failed: ${e.message}")
                null
            }
        }

        fun choosePreviewSize(characteristics: CameraCharacteristics, viewW: Int, viewH: Int): Size {
            val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(SurfaceTexture::class.java) ?: return Size(1280, 720)
            val targetRatio = if (viewW > 0 && viewH > 0) {
                max(viewW, viewH).toFloat() / max(1, minOf(viewW, viewH)).toFloat()
            } else 16f / 9f
            return sizes
                .filter { it.width in 640..1920 && it.height in 480..1920 }
                .minByOrNull { s ->
                    val ratio = max(s.width, s.height).toFloat() / max(1, minOf(s.width, s.height)).toFloat()
                    abs(ratio - targetRatio) * 1000f + abs(max(s.width, s.height) - 1280) * 0.1f
                } ?: sizes.first()
        }

        fun startPreview(device: CameraDevice, surfaceTexture: SurfaceTexture) {
            if (isClosed) return
            val size = previewSize ?: Size(1280, 720)
            surfaceTexture.setDefaultBufferSize(size.width, size.height)
            val surface = Surface(surfaceTexture)
            try {
                val reqBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                    addTarget(surface)
                    set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                }
                @Suppress("DEPRECATION")
                device.createCaptureSession(
                    listOf(surface),
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            if (isClosed) {
                                try { session.close() } catch (_: Exception) {}
                                return
                            }
                            captureSession = session
                            try {
                                session.setRepeatingRequest(reqBuilder.build(), null, bgHandler)
                            } catch (e: Exception) {
                                Log.e("LiveCamera", "setRepeatingRequest failed: ${e.message}")
                            }
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            Log.e("LiveCamera", "CameraCaptureSession configure failed")
                        }
                    },
                    bgHandler
                )
            } catch (e: Exception) {
                Log.e("LiveCamera", "startPreview failed: ${e.message}", e)
            }
        }

        fun openCamera(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
            if (isClosed) return
            val cameraId = pickCameraId() ?: return
            try {
                val characteristics = cameraManager.getCameraCharacteristics(cameraId)
                previewSize = choosePreviewSize(characteristics, width, height)
                applyCenterCropTransform(width, height)

                cameraManager.openCamera(
                    cameraId,
                    object : CameraDevice.StateCallback() {
                        override fun onOpened(device: CameraDevice) {
                            if (isClosed) {
                                device.close()
                                return
                            }
                            cameraDevice = device
                            startPreview(device, surfaceTexture)
                        }

                        override fun onDisconnected(device: CameraDevice) {
                            device.close()
                            cameraDevice = null
                        }

                        override fun onError(device: CameraDevice, error: Int) {
                            Log.e("LiveCamera", "CameraDevice error=$error")
                            device.close()
                            cameraDevice = null
                        }
                    },
                    bgHandler
                )
            } catch (e: Exception) {
                Log.e("LiveCamera", "openCamera failed: ${e.message}", e)
            }
        }

        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                openCamera(st, width, height)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                applyCenterCropTransform(width, height)
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }

        if (tv.isAvailable && tv.surfaceTexture != null) {
            openCamera(tv.surfaceTexture!!, tv.width, tv.height)
        }

        onDispose {
            isClosed = true
            tv.surfaceTextureListener = null
            if (controller.textureView === tv) {
                controller.textureView = null
            }
            try { captureSession?.close() } catch (_: Exception) {}
            captureSession = null
            try { cameraDevice?.close() } catch (_: Exception) {}
            cameraDevice = null
            try { bgThread.quitSafely() } catch (_: Exception) {}
        }
    }
}
