package com.walltrace.app.core

import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Everything about the picture relative to its anchor on the wall. Units are metres and degrees.
 * Immutable so the UI thread and the GL thread can share it safely.
 */
data class PictureState(
    val width: Float = 1f,
    val height: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    /** Counter-clockwise as seen by a viewer facing the wall. */
    val rollDegrees: Float = 0f,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val opacity: Float = 0.6f,
    val gridVisible: Boolean = false,
    val gridCell: Float = 0.1f,
) {
    fun moved(dx: Float, dy: Float) = copy(offsetX = offsetX + dx, offsetY = offsetY + dy)

    /** Uniform scale; the factor is limited so that both sides stay within the allowed range. */
    fun scaled(factor: Float): PictureState {
        if (!factor.isFinite() || factor <= 0f) return this
        val low = maxOf(MIN_SIZE / width, MIN_SIZE / height)
        val high = minOf(MAX_SIZE / width, MAX_SIZE / height)
        if (low > high) return this
        val f = factor.coerceIn(low, high)
        return copy(width = width * f, height = height * f)
    }

    fun rotated(degrees: Float) = copy(rollDegrees = normalizeDegrees(rollDegrees + degrees))

    fun sized(newWidth: Float, newHeight: Float): PictureState? =
        if (newWidth in MIN_SIZE..MAX_SIZE && newHeight in MIN_SIZE..MAX_SIZE) {
            copy(width = newWidth, height = newHeight)
        } else null

    /** A point of the picture (u, v in -0.5..0.5) expressed in the anchor's wall plane. */
    fun toWall(u: Float, v: Float): Pair<Float, Float> {
        val r = Math.toRadians(rollDegrees.toDouble())
        val c = cos(r).toFloat()
        val s = sin(r).toFloat()
        val x = u * width
        val y = v * height
        return Pair(offsetX + c * x - s * y, offsetY + s * x + c * y)
    }

    /** Column-major model matrix mapping the unit quad (-0.5..0.5) into anchor space. */
    fun modelMatrix(): FloatArray {
        val r = Math.toRadians(rollDegrees.toDouble())
        val c = cos(r).toFloat()
        val s = sin(r).toFloat()
        return floatArrayOf(
            c * width, s * width, 0f, 0f,
            -s * height, c * height, 0f, 0f,
            0f, 0f, 1f, 0f,
            offsetX, offsetY, 0f, 1f,
        )
    }

    /** Texture coordinates for the strip BL, BR, TL, TR (bitmap row 0 is at t = 0). */
    fun textureCoords(): FloatArray {
        val left = if (flipH) 1f else 0f
        val right = 1f - left
        val top = if (flipV) 1f else 0f
        val bottom = 1f - top
        return floatArrayOf(left, bottom, right, bottom, left, top, right, top)
    }

    /**
     * Grid line segments (x1, y1, x2, y2 ...) in unit-quad coordinates. Cells are real squares of
     * [gridCell] metres, counted from the picture's top-left corner; the border is always included.
     */
    fun gridLines(): FloatArray {
        val out = ArrayList<Float>()
        for (x in positions(width)) {
            val u = x / width - 0.5f
            out.add(u); out.add(-0.5f); out.add(u); out.add(0.5f)
        }
        for (y in positions(height)) {
            val v = 0.5f - y / height
            out.add(-0.5f); out.add(v); out.add(0.5f); out.add(v)
        }
        return out.toFloatArray()
    }

    private fun positions(length: Float): List<Float> {
        val count = floor((length - 0.001f) / gridCell).toInt().coerceIn(0, 400)
        return (0..count).map { it * gridCell } + length
    }

    companion object {
        const val MIN_SIZE = 0.01f
        const val MAX_SIZE = 20f

        fun normalizeDegrees(d: Float): Float {
            var r = d % 360f
            if (r > 180f) r -= 360f
            if (r <= -180f) r += 360f
            return r
        }

        /** Initial size: the longer side is [longSide] metres, keeping the image's aspect ratio. */
        fun forImage(pixelWidth: Int, pixelHeight: Int, longSide: Float = 1f): PictureState {
            val aspect = pixelWidth.toFloat() / pixelHeight
            return if (aspect >= 1f) PictureState(width = longSide, height = longSide / aspect)
            else PictureState(width = longSide * aspect, height = longSide)
        }
    }
}
