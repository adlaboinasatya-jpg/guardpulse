package com.mobileguardian.user.security

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.util.Base64
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.util.concurrent.Executors

/**
 * Captures front and rear camera images sequentially using CameraX.
 * Strictly honors Android CAMERA permission and OS privacy indicator dot (Android 12+).
 */
object DualCameraCapturer {
    private val executor = Executors.newSingleThreadExecutor()

    fun captureFrontAndRear(
        context: Context,
        lifecycleOwner: LifecycleOwner,
        onDone: (frontBase64: String?, rearBase64: String?) -> Unit
    ) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA)
            != PackageManager.PERMISSION_GRANTED
        ) {
            onDone(null, null)
            return
        }
        captureSingle(context, lifecycleOwner, CameraSelector.DEFAULT_FRONT_CAMERA) { front ->
            captureSingle(context, lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA) { rear ->
                onDone(front, rear)
            }
        }
    }

    @SuppressLint("UnsafeOptInUsageError")
    private fun captureSingle(
        context: Context,
        lifecycleOwner: LifecycleOwner,
        selector: CameraSelector,
        callback: (String?) -> Unit
    ) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            runCatching {
                val provider = future.get()
                val capture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()
                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, selector, capture)

                capture.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        val b64 = runCatching {
                            val buf = image.planes[0].buffer
                            val bytes = ByteArray(buf.remaining())
                            buf.get(bytes)
                            "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
                        }.getOrNull()
                        image.close()
                        ContextCompat.getMainExecutor(context).execute {
                            provider.unbindAll()
                            callback(b64)
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        ContextCompat.getMainExecutor(context).execute {
                            provider.unbindAll()
                            callback(null)
                        }
                    }
                })
            }.onFailure { callback(null) }
        }, ContextCompat.getMainExecutor(context))
    }
}
