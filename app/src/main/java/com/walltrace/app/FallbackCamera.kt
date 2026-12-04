package com.walltrace.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.view.Surface
import android.view.TextureView
import android.os.Handler
import android.os.HandlerThread

/** Minimal rear-camera preview used on devices that cannot run ARCore. */
class FallbackCamera(
    private val context: Context,
    private val textureView: TextureView,
    private val onError: () -> Unit,
) : TextureView.SurfaceTextureListener {
    private val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var cameraId: String? = null

    fun start() {
        textureView.surfaceTextureListener = this
        if (textureView.isAvailable) open(textureView.surfaceTexture!!, textureView.width, textureView.height)
    }

    fun stop() {
        session?.close()
        session = null
        camera?.close()
        camera = null
        thread?.quitSafely()
        thread = null
        handler = null
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) = open(surface, width, height)
    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        stop()
        return true
    }
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    private fun open(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
        if (camera != null) return
        if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            onError()
            return
        }
        try {
            cameraId = manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            } ?: manager.cameraIdList.firstOrNull()
            val id = cameraId ?: run { onError(); return }
            thread = HandlerThread("WallTraceCamera").also { it.start() }
            handler = Handler(thread!!.looper)
            surfaceTexture.setDefaultBufferSize(width.coerceAtLeast(1), height.coerceAtLeast(1))
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    camera = device
                    createPreview(device, Surface(surfaceTexture))
                }
                override fun onDisconnected(device: CameraDevice) { device.close(); camera = null }
                override fun onError(device: CameraDevice, error: Int) {
                    device.close(); camera = null; onError()
                }
            }, handler)
        } catch (_: Exception) {
            onError()
        }
    }

    private fun createPreview(device: CameraDevice, surface: Surface) {
        try {
            device.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(created: CameraCaptureSession) {
                    session = created
                    val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(surface)
                    }.build()
                    created.setRepeatingRequest(request, null, handler)
                }
                override fun onConfigureFailed(created: CameraCaptureSession) = onError()
            }, handler)
        } catch (_: Exception) {
            onError()
        }
    }
}
