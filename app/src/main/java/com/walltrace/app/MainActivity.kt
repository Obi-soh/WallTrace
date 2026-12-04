package com.walltrace.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import android.view.TextureView
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.UnavailableException
import com.walltrace.app.ar.ArController
import com.walltrace.app.ar.Stage
import com.walltrace.app.ar.UiState
import com.walltrace.app.core.PictureState
import com.walltrace.app.core.parseNumber
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.max

class MainActivity : Activity() {
    private lateinit var glView: GLSurfaceView
    private lateinit var ar: ArController
    private var session: Session? = null
    private var installRequested = false
    private var permissionRequested = false
    private var state: UiState? = null
    private var fallbackEnabled = false
    private var fallbackLocked = false
    private var fallbackBitmap: Bitmap? = null
    private var fallbackPicture = PictureState()
    private lateinit var fallbackCamera: FallbackCamera
    private val projectPrefs by lazy { getSharedPreferences(PROJECT_PREFS, MODE_PRIVATE) }

    private fun <T : View> view(id: Int): T = findViewById(id)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_main)

        view<View>(R.id.overlay).setOnApplyWindowInsetsListener { v, insets ->
            @Suppress("DEPRECATION")
            v.setPadding(
                insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                insets.systemWindowInsetRight, insets.systemWindowInsetBottom,
            )
            insets
        }

        @Suppress("DEPRECATION")
        val rotation = { windowManager.defaultDisplay.rotation }
        ar = ArController(
            displayRotation = rotation,
            onState = { s -> runOnUiThread { render(s) } },
            onMessage = { m -> runOnUiThread { show(m) } },
        )

        glView = view(R.id.surface)
        glView.preserveEGLContextOnPause = true
        glView.setEGLContextClientVersion(2)
        glView.setRenderer(ar)
        glView.setOnTouchListener(
            TouchController(
                onTap = { x, y -> onGl { place(x, y) } },
                onDrag = { a, b, c, d -> onGl { drag(a, b, c, d) } },
                onPinchTwist = { scale, degrees -> edit { it.scaled(scale).rotated(degrees) } },
            ),
        )
        fallbackCamera = FallbackCamera(this, view(R.id.fallback_camera)) {
            runOnUiThread { toast(R.string.camera_unavailable) }
        }
        view<View>(R.id.fallback_touch).setOnTouchListener(
            TouchController(
                onTap = { _, _ -> if (fallbackBitmap != null) renderFallbackPicture() },
                onDrag = { a, b, c, d ->
                    if (!fallbackLocked) updateFallback { it.moved((c - a) / FALLBACK_PX_PER_METRE, -(d - b) / FALLBACK_PX_PER_METRE) }
                },
                onPinchTwist = { scale, degrees ->
                    if (!fallbackLocked) updateFallback { it.scaled(scale).rotated(degrees) }
                },
            ),
        )
        bindControls()
        updateProjectButtons()
    }

    private fun onGl(action: ArController.() -> Unit) = glView.queueEvent { ar.action() }

    private fun edit(allowedWhenLocked: Boolean = false, change: (PictureState) -> PictureState) {
        if (fallbackEnabled) {
            if (!fallbackLocked || allowedWhenLocked) updateFallback(change)
        } else onGl { edit(allowedWhenLocked, change) }
    }

    private fun updateFallback(change: (PictureState) -> PictureState) {
        fallbackPicture = change(fallbackPicture)
        renderFallbackPicture()
        state = fallbackUiState()
        updateProjectButtons()
    }

    private fun click(id: Int, action: () -> Unit) = view<View>(id).setOnClickListener { action() }

    private fun bindControls() {
        click(R.id.pick) {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*")
            startActivityForResult(intent, REQUEST_IMAGE)
        }
        click(R.id.place) {
            if (fallbackEnabled) {
                if (fallbackBitmap != null) toast(R.string.manual_mode_ready)
            } else onGl { placeAtCenter() }
        }
        click(R.id.lock) {
            if (fallbackEnabled) {
                fallbackLocked = !fallbackLocked
                state = fallbackUiState()
                renderFallbackPicture()
                renderFallbackControls()
            } else if (state?.locked == true) onGl { unlock() } else onGl { lock() }
        }
        click(R.id.tools) {
            val panel = view<View>(R.id.panel)
            panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        view<SeekBar>(R.id.opacity).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, value: Int, fromUser: Boolean) {
                if (fromUser) edit(allowedWhenLocked = true) { it.copy(opacity = value / 100f) }
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })

        click(R.id.apply_size) { applySize() }
        // Arrows are physical directions on the wall, independent of the UI language.
        click(R.id.move_left) { edit { it.moved(-STEP, 0f) } }
        click(R.id.move_right) { edit { it.moved(STEP, 0f) } }
        click(R.id.move_up) { edit { it.moved(0f, STEP) } }
        click(R.id.move_down) { edit { it.moved(0f, -STEP) } }
        click(R.id.rotate_ccw) { edit { it.rotated(1f) } }
        click(R.id.rotate_cw) { edit { it.rotated(-1f) } }
        click(R.id.orientation) { edit { it.rotated(90f) } }
        click(R.id.flip_h) { edit { it.copy(flipH = !it.flipH) } }
        click(R.id.flip_v) { edit { it.copy(flipV = !it.flipV) } }
        click(R.id.grid) { edit(allowedWhenLocked = true) { it.copy(gridVisible = !it.gridVisible) } }
        click(R.id.grid_cell) {
            edit(allowedWhenLocked = true) { p ->
                val next = GRID_CELLS.firstOrNull { it > p.gridCell + 0.001f } ?: GRID_CELLS.first()
                p.copy(gridCell = next, gridVisible = true)
            }
        }
        click(R.id.reset) {
            if (fallbackEnabled) {
                fallbackBitmap?.let { fallbackPicture = PictureState.forImage(it.width, it.height) }
                renderFallbackPicture()
                renderFallbackControls()
            } else onGl { reset() }
        }
        click(R.id.remove) {
            if (fallbackEnabled) {
                fallbackPicture = fallbackPicture.copy(offsetX = 0f, offsetY = 0f, rollDegrees = 0f)
                renderFallbackPicture()
            } else onGl { removeFromWall() }
        }
        click(R.id.save_project) { saveProject() }
        click(R.id.load_project) { loadProject() }
    }

    private fun applySize() {
        val current = if (fallbackEnabled) fallbackPicture else state?.picture ?: return
        val widthField = view<EditText>(R.id.width_cm)
        val heightField = view<EditText>(R.id.height_cm)
        val w = parseNumber(widthField.text.toString())?.div(100f)
        val h = parseNumber(heightField.text.toString())?.div(100f)
        val next = if (view<CheckBox>(R.id.keep_aspect).isChecked) {
            // The field the user changed drives the other one.
            val widthChanged = widthField.text.toString() != cm(current.width)
            if (widthChanged) w?.let { current.sized(it, it * current.height / current.width) }
            else h?.let { current.sized(it * current.width / current.height, it) }
        } else if (w != null && h != null) {
            current.sized(w, h)
        } else {
            null
        }
        if (next == null) {
            toast(R.string.invalid_size)
            return
        }
        widthField.clearFocus()
        heightField.clearFocus()
        widthField.setText(cm(next.width))
        heightField.setText(cm(next.height))
        edit { it.copy(width = next.width, height = next.height) }
    }

    private fun cm(metres: Float) = String.format(Locale.US, "%.1f", metres * 100f)

    private fun render(s: UiState) {
        state = s

        val message = when (s.stage) {
            Stage.TRACKING_LOST -> getString(
                when (s.failure) {
                    TrackingFailureReason.INSUFFICIENT_LIGHT -> R.string.fail_light
                    TrackingFailureReason.EXCESSIVE_MOTION -> R.string.fail_motion
                    TrackingFailureReason.INSUFFICIENT_FEATURES -> R.string.fail_features
                    TrackingFailureReason.CAMERA_UNAVAILABLE -> R.string.camera_unavailable
                    else -> R.string.initializing
                },
            )
            Stage.NEED_IMAGE -> getString(R.string.need_image)
            Stage.SEARCHING_WALL -> getString(R.string.searching_wall)
            Stage.READY_TO_PLACE -> getString(R.string.ready_to_place)
            Stage.ADJUSTING -> getString(R.string.adjusting)
            Stage.LOCKED -> getString(R.string.locked)
            Stage.ANCHOR_PAUSED -> getString(R.string.anchor_paused)
            Stage.ANCHOR_LOST -> getString(R.string.anchor_lost)
        }
        val details = if (s.placed && s.distanceDm >= 0) {
            "\n" + getString(R.string.details, cm(s.picture.width), cm(s.picture.height), s.distanceDm / 10f)
        } else ""
        view<TextView>(R.id.status).text = message + details

        view<Button>(R.id.place).isEnabled = s.stage == Stage.READY_TO_PLACE
        view<Button>(R.id.lock).apply {
            isEnabled = s.locked || s.stage == Stage.ADJUSTING
            setText(if (s.locked) R.string.unlock else R.string.lock)
        }
        val canEdit = s.hasImage && !s.locked
        for (id in GEOMETRY_CONTROLS) view<View>(id).isEnabled = canEdit
        for (id in listOf(R.id.opacity, R.id.grid, R.id.grid_cell)) view<View>(id).isEnabled = s.hasImage
        view<View>(R.id.remove).isEnabled = s.placed && !s.locked
        updateProjectButtons()

        view<SeekBar>(R.id.opacity).progress = (s.picture.opacity * 100).toInt()
        view<Button>(R.id.grid_cell).text = getString(R.string.grid_cell, (s.picture.gridCell * 100).toInt())
        for ((id, metres) in listOf(R.id.width_cm to s.picture.width, R.id.height_cm to s.picture.height)) {
            val field = view<EditText>(id)
            if (!field.hasFocus() && field.text.toString() != cm(metres)) field.setText(cm(metres))
        }
    }

    private fun show(message: ArController.Message) = toast(
        when (message) {
            ArController.Message.NO_WALL_HERE -> R.string.no_wall_here
            ArController.Message.LOCK_FAILED -> R.string.lock_failed
            ArController.Message.CAMERA_UNAVAILABLE -> R.string.camera_unavailable
        },
    )

    private fun toast(text: Int) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == REQUEST_IMAGE && resultCode == RESULT_OK && uri != null) loadImage(uri)
    }

    private fun loadImage(uri: Uri) {
        Thread {
            try {
                // ImageDecoder applies the photo's EXIF orientation.
                val source = ImageDecoder.createSource(contentResolver, uri)
                val bitmap: Bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val longest = max(info.size.width, info.size.height)
                    if (longest > 2048) {
                        decoder.setTargetSize(
                            max(1, info.size.width * 2048 / longest),
                            max(1, info.size.height * 2048 / longest),
                        )
                    }
                }
                // GL upload needs an 8-bit bitmap; wide-gamut photos can decode as 16-bit.
                val rgba = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap
                else bitmap.copy(Bitmap.Config.ARGB_8888, false)
                FileOutputStream(File(filesDir, PROJECT_IMAGE)).use { out ->
                    rgba.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                if (fallbackEnabled) {
                    fallbackBitmap = rgba
                    fallbackPicture = PictureState.forImage(rgba.width, rgba.height)
                    runOnUiThread {
                        renderFallbackPicture()
                        renderFallbackControls()
                        updateProjectButtons()
                    }
                } else {
                    onGl { setImage(rgba) }
                    runOnUiThread { updateProjectButtons() }
                }
            } catch (e: Exception) {
                Log.e("WallTrace", "image load failed", e)
                runOnUiThread { toast(R.string.image_failed) }
            }
        }.start()
    }

    private fun saveProject() {
        val current = if (fallbackEnabled) fallbackUiState() else state ?: return
        if (!current.hasImage) {
            toast(R.string.need_image)
            return
        }
        Thread {
            try {
                val image = File(filesDir, PROJECT_IMAGE)
                if (!image.exists()) {
                    runOnUiThread { toast(R.string.save_failed) }
                    return@Thread
                }
                val p = current.picture
                projectPrefs.edit()
                    .putFloat("width", p.width)
                    .putFloat("height", p.height)
                    .putFloat("offsetX", p.offsetX)
                    .putFloat("offsetY", p.offsetY)
                    .putFloat("roll", p.rollDegrees)
                    .putBoolean("flipH", p.flipH)
                    .putBoolean("flipV", p.flipV)
                    .putFloat("opacity", p.opacity)
                    .putBoolean("gridVisible", p.gridVisible)
                    .putFloat("gridCell", p.gridCell)
                    .putBoolean("hasProject", true)
                    .apply()
                runOnUiThread { toast(R.string.project_saved); updateProjectButtons() }
            } catch (e: Exception) {
                Log.e("WallTrace", "project save failed", e)
                runOnUiThread { toast(R.string.save_failed) }
            }
        }.start()
    }

    private fun loadProject() {
        if (!projectPrefs.getBoolean("hasProject", false)) {
            toast(R.string.no_saved_project)
            return
        }
        val image = File(filesDir, PROJECT_IMAGE)
        val bitmap = loadBitmap(image)
        if (bitmap == null) {
            toast(R.string.load_failed)
            return
        }
        val restored = PictureState(
            width = projectPrefs.getFloat("width", 1f),
            height = projectPrefs.getFloat("height", 1f),
            offsetX = projectPrefs.getFloat("offsetX", 0f),
            offsetY = projectPrefs.getFloat("offsetY", 0f),
            rollDegrees = projectPrefs.getFloat("roll", 0f),
            flipH = projectPrefs.getBoolean("flipH", false),
            flipV = projectPrefs.getBoolean("flipV", false),
            opacity = projectPrefs.getFloat("opacity", 0.6f),
            gridVisible = projectPrefs.getBoolean("gridVisible", false),
            gridCell = projectPrefs.getFloat("gridCell", 0.1f),
        )
        if (fallbackEnabled) {
            fallbackBitmap = bitmap
            fallbackPicture = restored
            renderFallbackPicture()
            renderFallbackControls()
        } else {
            onGl {
                setImage(bitmap)
                applyPictureState(restored)
            }
        }
        toast(R.string.project_loaded)
    }

    private fun loadBitmap(file: File): Bitmap? = if (!file.exists()) null
    else ImageDecoder.decodeBitmap(ImageDecoder.createSource(file))

    private fun updateProjectButtons() {
        if (!::glView.isInitialized) return
        view<View>(R.id.save_project).isEnabled = state?.hasImage == true || File(filesDir, PROJECT_IMAGE).exists()
        view<View>(R.id.load_project).isEnabled = projectPrefs.getBoolean("hasProject", false) && File(filesDir, PROJECT_IMAGE).exists()
    }

    private fun fallbackUiState() = UiState(
        if (fallbackLocked) Stage.LOCKED else if (fallbackBitmap == null) Stage.NEED_IMAGE else Stage.ADJUSTING,
        fallbackPicture,
        fallbackBitmap != null,
        fallbackBitmap != null,
        fallbackLocked,
        -1,
        null,
    )

    private fun renderFallbackPicture() {
        if (!::glView.isInitialized) return
        val image = view<ImageView>(R.id.fallback_picture)
        val bitmap = fallbackBitmap
        if (bitmap == null) {
            image.visibility = View.GONE
            return
        }
        val width = (fallbackPicture.width * FALLBACK_PX_PER_METRE).toInt().coerceAtLeast(40)
        val height = (fallbackPicture.height * FALLBACK_PX_PER_METRE).toInt().coerceAtLeast(40)
        image.layoutParams = android.widget.FrameLayout.LayoutParams(width, height).apply {
            gravity = android.view.Gravity.CENTER
        }
        image.setImageBitmap(bitmap)
        image.scaleType = ImageView.ScaleType.FIT_CENTER
        image.alpha = fallbackPicture.opacity.coerceIn(0f, 1f)
        image.rotation = fallbackPicture.rollDegrees
        image.scaleX = if (fallbackPicture.flipH) -1f else 1f
        image.scaleY = if (fallbackPicture.flipV) -1f else 1f
        image.translationX = fallbackPicture.offsetX * FALLBACK_PX_PER_METRE
        image.translationY = -fallbackPicture.offsetY * FALLBACK_PX_PER_METRE
        image.visibility = View.VISIBLE
    }

    private fun renderFallbackControls() {
        state = fallbackUiState()
        view<TextView>(R.id.status).setText(
            if (fallbackLocked) R.string.manual_mode_locked else R.string.manual_mode_ready,
        )
        view<Button>(R.id.place).isEnabled = fallbackBitmap != null
        view<Button>(R.id.lock).isEnabled = fallbackBitmap != null
        view<Button>(R.id.lock).setText(if (fallbackLocked) R.string.unlock else R.string.lock)
        val canEdit = fallbackBitmap != null && !fallbackLocked
        for (id in GEOMETRY_CONTROLS) view<View>(id).isEnabled = canEdit
        for (id in listOf(R.id.opacity, R.id.grid, R.id.grid_cell)) view<View>(id).isEnabled = fallbackBitmap != null
        view<View>(R.id.remove).isEnabled = fallbackBitmap != null && !fallbackLocked
        view<SeekBar>(R.id.opacity).progress = (fallbackPicture.opacity * 100).toInt()
        view<Button>(R.id.grid_cell).text = getString(R.string.grid_cell, (fallbackPicture.gridCell * 100).toInt())
        view<EditText>(R.id.width_cm).setText(cm(fallbackPicture.width))
        view<EditText>(R.id.height_cm).setText(cm(fallbackPicture.height))
    }

    private fun activateFallback() {
        if (fallbackEnabled) return
        fallbackEnabled = true
        glView.visibility = View.GONE
        view<View>(R.id.fallback_camera).visibility = View.VISIBLE
        view<View>(R.id.fallback_touch).visibility = View.VISIBLE
        fallbackCamera.start()
        renderFallbackControls()
    }

    override fun onResume() {
        super.onResume()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            if (!permissionRequested) {
                permissionRequested = true
                requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
            } else {
                view<TextView>(R.id.status).setText(R.string.need_camera)
            }
            return
        }
        if (fallbackEnabled) {
            fallbackCamera.start()
            return
        }
        try {
            if (session == null) {
                val availability = ArCoreApk.getInstance().checkAvailability(this)
                if (availability == ArCoreApk.Availability.UNSUPPORTED_DEVICE_NOT_CAPABLE) {
                    activateFallback()
                    return
                }
                if (ArCoreApk.getInstance().requestInstall(this, !installRequested) ==
                    ArCoreApk.InstallStatus.INSTALL_REQUESTED
                ) {
                    installRequested = true
                    return
                }
                session = Session(this).also { s ->
                    val config = Config(s)
                    config.planeFindingMode = Config.PlaneFindingMode.VERTICAL
                    config.focusMode = Config.FocusMode.AUTO
                    config.lightEstimationMode = Config.LightEstimationMode.DISABLED
                    s.configure(config)
                }
            }
            session?.resume()
        } catch (e: UnavailableException) {
            Log.e("WallTrace", "ARCore unavailable", e)
            activateFallback()
            return
        } catch (e: CameraNotAvailableException) {
            Log.e("WallTrace", "camera unavailable", e)
            view<TextView>(R.id.status).setText(R.string.camera_unavailable)
            return
        }
        ar.session = session
        glView.onResume()
    }

    override fun onPause() {
        super.onPause()
        if (fallbackEnabled) {
            fallbackCamera.stop()
            return
        }
        // Stop rendering before pausing the session so update() is never called on a paused session.
        glView.onPause()
        ar.session = null
        session?.pause()
    }

    override fun onDestroy() {
        fallbackCamera.stop()
        session?.close()
        session = null
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        // onResume runs again after the dialog closes and continues from there.
    }

    private companion object {
        const val REQUEST_IMAGE = 1
        const val REQUEST_CAMERA = 2
        const val STEP = 0.01f
        const val PROJECT_PREFS = "walltrace_project"
        const val PROJECT_IMAGE = "walltrace_project.png"
        const val FALLBACK_PX_PER_METRE = 300f
        val GRID_CELLS = listOf(0.05f, 0.1f, 0.2f, 0.5f)
        val GEOMETRY_CONTROLS = listOf(
            R.id.width_cm, R.id.height_cm, R.id.keep_aspect, R.id.apply_size,
            R.id.move_left, R.id.move_right, R.id.move_up, R.id.move_down,
            R.id.rotate_ccw, R.id.rotate_cw, R.id.orientation, R.id.flip_h, R.id.flip_v, R.id.reset,
        )
    }
}
