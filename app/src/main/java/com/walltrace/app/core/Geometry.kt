package com.walltrace.app.core

import kotlin.math.abs
import kotlin.math.sqrt

data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Float) = Vec3(x * s, y * s, z * s)
    fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun length() = sqrt(dot(this))
    fun normalized(): Vec3 = length().let { if (it < 1e-6f) this else this * (1f / it) }
}

object Geometry {
    /**
     * Orientation of a picture on a wall as a quaternion [x, y, z, w].
     * Local X = right (for a viewer facing the wall), Y = world up projected on the wall,
     * Z = wall normal (towards the viewer). Returns null if the surface is not wall-like.
     */
    fun wallRotation(normal: Vec3): FloatArray? {
        val n = normal.normalized()
        val worldUp = Vec3(0f, 1f, 0f)
        val projected = worldUp - n * n.dot(worldUp)
        if (projected.length() < 0.2f) return null
        val up = projected.normalized()
        val right = up.cross(n).normalized()
        return quaternionFromBasis(right, up, n)
    }

    /** Rotation matrix with columns x, y, z converted to a unit quaternion [x, y, z, w]. */
    fun quaternionFromBasis(x: Vec3, y: Vec3, z: Vec3): FloatArray {
        val m00 = x.x; val m01 = y.x; val m02 = z.x
        val m10 = x.y; val m11 = y.y; val m12 = z.y
        val m20 = x.z; val m21 = y.z; val m22 = z.z
        val trace = m00 + m11 + m22
        val q = FloatArray(4)
        if (trace > 0f) {
            val s = sqrt(trace + 1f) * 2f
            q[3] = s / 4f; q[0] = (m21 - m12) / s; q[1] = (m02 - m20) / s; q[2] = (m10 - m01) / s
        } else if (m00 > m11 && m00 > m22) {
            val s = sqrt(1f + m00 - m11 - m22) * 2f
            q[3] = (m21 - m12) / s; q[0] = s / 4f; q[1] = (m01 + m10) / s; q[2] = (m02 + m20) / s
        } else if (m11 > m22) {
            val s = sqrt(1f + m11 - m00 - m22) * 2f
            q[3] = (m02 - m20) / s; q[0] = (m01 + m10) / s; q[1] = s / 4f; q[2] = (m12 + m21) / s
        } else {
            val s = sqrt(1f + m22 - m00 - m11) * 2f
            q[3] = (m10 - m01) / s; q[0] = (m02 + m20) / s; q[1] = (m12 + m21) / s; q[2] = s / 4f
        }
        return q
    }

    /**
     * Camera-space direction of the ray through a point given in normalized device coordinates,
     * using a column-major OpenGL perspective projection matrix.
     */
    fun cameraRay(ndcX: Float, ndcY: Float, projection: FloatArray) = Vec3(
        (ndcX + projection[8]) / projection[0],
        (ndcY + projection[9]) / projection[5],
        -1f,
    )

    /** Intersection of a ray with the plane z = 0, or null if parallel or behind the origin. */
    fun intersectZ0(origin: Vec3, direction: Vec3): Vec3? {
        if (abs(direction.z) < 1e-5f) return null
        val t = -origin.z / direction.z
        if (t <= 0f) return null
        return origin + direction * t
    }
}

/** Parses a positive number typed with Western or Arabic digits and either decimal separator. */
fun parseNumber(text: String): Float? {
    val normalized = text.trim().map { c ->
        when (c) {
            in '٠'..'٩' -> '0' + (c - '٠')
            in '۰'..'۹' -> '0' + (c - '۰')
            '٫', ',' -> '.'
            else -> c
        }
    }.joinToString("")
    return normalized.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f }
}
