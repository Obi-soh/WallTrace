package com.walltrace.app.ar

import android.graphics.Bitmap
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.util.Log
import com.google.ar.core.Anchor
import com.google.ar.core.Camera
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.NotTrackingException
import com.google.ar.core.exceptions.ResourceExhaustedException
import com.walltrace.app.core.Geometry
import com.walltrace.app.core.PictureState
import com.walltrace.app.core.Vec3
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.roundToInt

enum class Stage { TRACKING_LOST, SEARCHING_WALL, NEED_IMAGE, READY_TO_PLACE, ADJUSTING, LOCKED, ANCHOR_PAUSED, ANCHOR_LOST }

data class UiState(
    val stage: Stage,
    val picture: PictureState,
    val hasImage: Boolean,
    val placed: Boolean,
    val locked: Boolean,
    /** Camera to picture centre in decimetres, or -1. */
    val distanceDm: Int,
    val failure: TrackingFailureReason?,
)

/**
 * Owns all AR state. Every method must be called on the GL thread
 * (the activity uses GLSurfaceView.queueEvent).
 */
class ArController(
    private val displayRotation: () -> Int,
    private val onState: (UiState) -> Unit,
    private val onMessage: (Message) -> Unit,
) : GLSurfaceView.Renderer {

    enum class Message { NO_WALL_HERE, LOCK_FAILED, CAMERA_UNAVAILABLE }

    /** Non-null only while the session is resumed. */
    @Volatile var session: Session? = null

    private val background = CameraBackground()
    private val quad = PictureQuad()
    private val lines = LineRenderer()

    private var viewWidth = 1
    private var viewHeight = 1

    private var bitmap: Bitmap? = null
    private var textureDirty = false
    private var picture = PictureState()
    private var anchor: Anchor? = null
    private var anchorPlane: Plane? = null
    private var locked = false
    private var restoreOffsetOnPlacement = false
    private var pendingPlacement: Pair<Float, Float>? = null

    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private var cameraPose: Pose? = null
    private var lastState: UiState? = null

    // ---- commands ----

    fun setImage(image: Bitmap) {
        val longSide = if (bitmap == null) 1f else maxOf(picture.width, picture.height)
        val fresh = PictureState.forImage(image.width, image.height, longSide)
        picture = picture.copy(width = fresh.width, height = fresh.height)
        bitmap = image
        textureDirty = true
        locked = false
    }

    /** Restores editable image settings after the bitmap has been loaded. */
    fun applyPictureState(restored: PictureState) {
        if (bitmap == null) return
        picture = restored
        locked = false
        restoreOffsetOnPlacement = true
    }

    /** Applies an edit to the picture. Geometry edits are ignored while locked. */
    fun edit(allowedWhenLocked: Boolean = false, change: (PictureState) -> PictureState) {
        if (!locked || allowedWhenLocked) picture = change(picture)
    }

    fun reset() {
        val image = bitmap ?: return
        if (locked) return
        val fresh = PictureState.forImage(image.width, image.height)
        picture = fresh.copy(gridVisible = picture.gridVisible, gridCell = picture.gridCell)
    }

    /** Places the picture where the ray through the given view pixel meets a detected wall. */
    fun place(x: Float, y: Float) {
        if (bitmap != null && anchor == null) pendingPlacement = x to y
    }

    fun placeAtCenter() = place(viewWidth / 2f, viewHeight / 2f)

    fun drag(fromX: Float, fromY: Float, toX: Float, toY: Float) {
        if (locked) return
        val a = anchor ?: return
        if (a.trackingState != TrackingState.TRACKING) return
        val from = wallPoint(a, fromX, fromY) ?: return
        val to = wallPoint(a, toX, toY) ?: return
        val delta = to - from
        // At grazing angles a tiny finger movement maps to a huge jump; ignore those.
        if (delta.length() < 1f) picture = picture.moved(delta.x, delta.y)
    }

    fun lock() {
        val s = session ?: return
        val old = anchor ?: return
        if (locked) return
        if (old.trackingState != TrackingState.TRACKING) {
            onMessage(Message.LOCK_FAILED)
            return
        }
        // Move the anchor to the picture's final centre: an anchor close to the content is the most stable.
        val target = old.pose.compose(Pose.makeTranslation(picture.offsetX, picture.offsetY, 0f))
        try {
            var plane = anchorPlane
            while (plane?.subsumedBy != null) plane = plane.subsumedBy
            anchor = if (plane != null && plane.trackingState == TrackingState.TRACKING) {
                anchorPlane = plane
                plane.createAnchor(target)
            } else {
                s.createAnchor(target)
            }
            old.detach()
            picture = picture.copy(offsetX = 0f, offsetY = 0f)
            locked = true
        } catch (e: NotTrackingException) {
            Log.w(TAG, "lock failed", e)
            onMessage(Message.LOCK_FAILED)
        } catch (e: ResourceExhaustedException) {
            Log.w(TAG, "lock failed", e)
            onMessage(Message.LOCK_FAILED)
        }
    }

    fun unlock() {
        locked = false
    }

    fun removeFromWall() {
        anchor?.detach()
        anchor = null
        anchorPlane = null
        locked = false
        pendingPlacement = null
        picture = picture.copy(offsetX = 0f, offsetY = 0f, rollDegrees = 0f)
    }

    // ---- rendering ----

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        background.create()
        quad.create()
        lines.create()
        textureDirty = bitmap != null
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewWidth = width
        viewHeight = height
        GLES20.glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        val s = session ?: return
        if (textureDirty) {
            bitmap?.let { quad.upload(it) }
            textureDirty = false
        }
        s.setCameraTextureName(background.textureId)
        s.setDisplayGeometry(displayRotation(), viewWidth, viewHeight)
        val frame = try {
            s.update()
        } catch (e: CameraNotAvailableException) {
            Log.e(TAG, "camera lost", e)
            session = null
            onMessage(Message.CAMERA_UNAVAILABLE)
            return
        }
        drawCamera(frame)

        val camera = frame.camera
        val tracking = camera.trackingState == TrackingState.TRACKING
        var distanceDm = -1
        var wallFound = false
        if (tracking) {
            camera.getProjectionMatrix(projection, 0, 0.05f, 100f)
            camera.getViewMatrix(view, 0)
            cameraPose = camera.displayOrientedPose
            val walls = s.getAllTrackables(Plane::class.java).filter {
                it.type == Plane.Type.VERTICAL && it.trackingState == TrackingState.TRACKING && it.subsumedBy == null
            }
            wallFound = walls.isNotEmpty()
            if (!locked) walls.forEach { drawWallOutline(it) }

            pendingPlacement?.let { (x, y) -> tryPlace(frame, camera, x, y) }

            val a = anchor
            if (a != null && a.trackingState == TrackingState.TRACKING && quad.hasTexture) {
                drawPicture(a)
                val c = a.pose.transformPoint(floatArrayOf(picture.offsetX, picture.offsetY, 0f))
                val p = camera.pose
                distanceDm = (Vec3(c[0] - p.tx(), c[1] - p.ty(), c[2] - p.tz()).length() * 10).roundToInt()
            }
        } else {
            cameraPose = null
        }
        pendingPlacement = null
        publish(camera, tracking, wallFound, distanceDm)
    }

    private fun drawCamera(frame: Frame) {
        if (frame.timestamp == 0L) return
        background.ndcCorners.position(0)
        background.texCoords.position(0)
        frame.transformCoordinates2d(
            Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, background.ndcCorners,
            Coordinates2d.TEXTURE_NORMALIZED, background.texCoords,
        )
        background.draw()
    }

    private fun tryPlace(frame: Frame, camera: Camera, x: Float, y: Float) {
        for (hit in frame.hitTest(x, y)) {
            val plane = hit.trackable as? Plane ?: continue
            if (plane.type != Plane.Type.VERTICAL || !plane.isPoseInPolygon(hit.hitPose)) continue
            val axis = plane.centerPose.getTransformedAxis(1, 1f)
            val normal = Vec3(axis[0], axis[1], axis[2])
            val point = hit.hitPose
            val toCamera = Vec3(
                camera.pose.tx() - point.tx(), camera.pose.ty() - point.ty(), camera.pose.tz() - point.tz(),
            )
            if (toCamera.dot(normal) <= 0f) continue
            val rotation = Geometry.wallRotation(normal) ?: continue
            try {
                anchor = plane.createAnchor(Pose(floatArrayOf(point.tx(), point.ty(), point.tz()), rotation))
                anchorPlane = plane
                if (!restoreOffsetOnPlacement) picture = picture.copy(offsetX = 0f, offsetY = 0f)
                restoreOffsetOnPlacement = false
                return
            } catch (e: NotTrackingException) {
                Log.w(TAG, "placement failed", e)
            } catch (e: ResourceExhaustedException) {
                Log.w(TAG, "placement failed", e)
            }
        }
        onMessage(Message.NO_WALL_HERE)
    }

    /** Where the ray through a view pixel meets the anchor's wall plane, in anchor coordinates. */
    private fun wallPoint(a: Anchor, x: Float, y: Float): Vec3? {
        val pose = cameraPose ?: return null
        val ray = Geometry.cameraRay(x / viewWidth * 2f - 1f, 1f - y / viewHeight * 2f, projection)
        val worldDirection = pose.rotateVector(floatArrayOf(ray.x, ray.y, ray.z))
        val toAnchor = a.pose.inverse()
        val origin = toAnchor.transformPoint(pose.translation)
        val direction = toAnchor.rotateVector(worldDirection)
        return Geometry.intersectZ0(
            Vec3(origin[0], origin[1], origin[2]), Vec3(direction[0], direction[1], direction[2]),
        )
    }

    private fun mvp(model: FloatArray): FloatArray {
        val viewModel = FloatArray(16)
        val result = FloatArray(16)
        Matrix.multiplyMM(viewModel, 0, view, 0, model, 0)
        Matrix.multiplyMM(result, 0, projection, 0, viewModel, 0)
        return result
    }

    private fun drawPicture(a: Anchor) {
        val anchorMatrix = FloatArray(16)
        a.pose.toMatrix(anchorMatrix, 0)
        val model = FloatArray(16)
        Matrix.multiplyMM(model, 0, anchorMatrix, 0, picture.modelMatrix(), 0)
        val matrix = mvp(model)
        quad.draw(matrix, picture.textureCoords(), picture.opacity)
        val border = floatBuffer(floatArrayOf(-0.5f, -0.5f, 0.5f, -0.5f, 0.5f, 0.5f, -0.5f, 0.5f))
        if (!locked) lines.draw(matrix, border, 2, 4, GLES20.GL_LINE_LOOP, BORDER_COLOR)
        if (picture.gridVisible) {
            val grid = picture.gridLines()
            lines.draw(matrix, floatBuffer(grid), 2, grid.size / 2, GLES20.GL_LINES, GRID_COLOR)
        }
    }

    private fun drawWallOutline(plane: Plane) {
        val polygon = plane.polygon ?: return
        polygon.rewind()
        val count = polygon.limit() / 2
        val vertices = floatBuffer(count * 3)
        repeat(count) {
            vertices.put(polygon.get())
            vertices.put(0f)
            vertices.put(polygon.get())
        }
        val model = FloatArray(16)
        plane.centerPose.toMatrix(model, 0)
        lines.draw(mvp(model), vertices, 3, count, GLES20.GL_LINE_LOOP, WALL_COLOR)
    }

    private fun publish(camera: Camera, tracking: Boolean, wallFound: Boolean, distanceDm: Int) {
        val a = anchor
        val stage = when {
            a != null && a.trackingState == TrackingState.STOPPED -> Stage.ANCHOR_LOST
            !tracking -> Stage.TRACKING_LOST
            a != null && a.trackingState != TrackingState.TRACKING -> Stage.ANCHOR_PAUSED
            a != null && locked -> Stage.LOCKED
            a != null -> Stage.ADJUSTING
            bitmap == null -> Stage.NEED_IMAGE
            wallFound -> Stage.READY_TO_PLACE
            else -> Stage.SEARCHING_WALL
        }
        val state = UiState(
            stage, picture, bitmap != null, a != null, locked, distanceDm,
            if (tracking) null else camera.trackingFailureReason,
        )
        if (state != lastState) {
            lastState = state
            onState(state)
        }
    }

    private companion object {
        const val TAG = "WallTrace"
        val BORDER_COLOR = floatArrayOf(1f, 0.78f, 0.34f, 1f)
        val GRID_COLOR = floatArrayOf(0f, 0.9f, 1f, 1f)
        val WALL_COLOR = floatArrayOf(0.4f, 1f, 0.5f, 1f)
    }
}
