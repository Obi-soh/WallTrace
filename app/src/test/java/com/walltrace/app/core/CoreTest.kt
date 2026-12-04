package com.walltrace.app.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class CoreTest {
    private val e = 1e-4f

    private fun rotate(q: FloatArray, v: Vec3): Vec3 {
        val u = Vec3(q[0], q[1], q[2])
        val t = u.cross(v) * 2f
        return v + t * q[3] + u.cross(t)
    }

    private fun assertVec(expected: Vec3, actual: Vec3) {
        assertEquals(expected.x, actual.x, e)
        assertEquals(expected.y, actual.y, e)
        assertEquals(expected.z, actual.z, e)
    }

    @Test fun wallRotationKeepsPictureUprightOnEveryWallDirection() {
        for (deg in 0 until 360 step 15) {
            val a = Math.toRadians(deg.toDouble())
            val n = Vec3(sin(a).toFloat(), 0f, cos(a).toFloat())
            val q = Geometry.wallRotation(n)!!
            assertVec(n, rotate(q, Vec3(0f, 0f, 1f)))
            assertVec(Vec3(0f, 1f, 0f), rotate(q, Vec3(0f, 1f, 0f)))
            assertVec(Vec3(0f, 1f, 0f).cross(n), rotate(q, Vec3(1f, 0f, 0f)))
        }
    }

    @Test fun floorIsRejectedAsWall() {
        assertNull(Geometry.wallRotation(Vec3(0f, 1f, 0f)))
    }

    @Test fun slightlyTiltedWallKeepsNormal() {
        val n = Vec3(0f, 0.1f, 1f).normalized()
        val q = Geometry.wallRotation(n)!!
        assertVec(n, rotate(q, Vec3(0f, 0f, 1f)))
    }

    @Test fun cameraRayInvertsProjection() {
        val p = FloatArray(16)
        p[0] = 2f; p[5] = 1.5f; p[8] = 0.1f; p[9] = -0.05f; p[11] = -1f
        val point = Vec3(0.3f, -0.4f, -2f)
        val w = -point.z
        val ndcX = (p[0] * point.x + p[8] * point.z) / w
        val ndcY = (p[5] * point.y + p[9] * point.z) / w
        assertVec(point, Geometry.cameraRay(ndcX, ndcY, p) * 2f)
    }

    @Test fun rayHitsWallPlane() {
        val hit = Geometry.intersectZ0(Vec3(0f, 0f, 2f), Vec3(0.5f, 0f, -1f))
        assertNotNull(hit)
        assertVec(Vec3(1f, 0f, 0f), hit!!)
        assertNull(Geometry.intersectZ0(Vec3(0f, 0f, 2f), Vec3(1f, 0f, 0f)))
        assertNull(Geometry.intersectZ0(Vec3(0f, 0f, 2f), Vec3(0f, 0f, 1f)))
    }

    @Test fun imageAspectIsKept() {
        val s = PictureState.forImage(4000, 3000)
        assertEquals(1f, s.width, e)
        assertEquals(0.75f, s.height, e)
    }

    @Test fun scalingKeepsAspectAtLimits() {
        val s = PictureState(width = 2f, height = 1f)
        val big = s.scaled(1000f)
        assertEquals(20f, big.width, e)
        assertEquals(10f, big.height, e)
        val small = s.scaled(0.000001f)
        assertEquals(0.02f, small.width, e)
        assertEquals(0.01f, small.height, e)
        assertEquals(s, s.scaled(Float.NaN))
    }

    @Test fun exactSizeIsPreservedByRotationAndMove() {
        val s = PictureState().sized(1.5f, 0.8f)!!.rotated(37f).moved(0.3f, -0.2f)
        val a = s.toWall(-0.5f, -0.5f)
        val b = s.toWall(0.5f, -0.5f)
        val c = s.toWall(-0.5f, 0.5f)
        fun d(p: Pair<Float, Float>, q: Pair<Float, Float>) =
            Vec3(p.first - q.first, p.second - q.second, 0f).length()
        assertEquals(1.5f, d(a, b), e)
        assertEquals(0.8f, d(a, c), e)
        assertNull(s.sized(0f, 1f))
        assertNull(s.sized(Float.NaN, 1f))
    }

    @Test fun modelMatrixAgreesWithToWall() {
        val s = PictureState(width = 2f, height = 1f, offsetX = 0.4f, offsetY = 0.1f, rollDegrees = 90f)
        val m = s.modelMatrix()
        val u = 0.5f
        val v = 0.5f
        assertEquals(s.toWall(u, v).first, m[0] * u + m[4] * v + m[12], e)
        assertEquals(s.toWall(u, v).second, m[1] * u + m[5] * v + m[13], e)
    }

    @Test fun flipsMirrorTextureCoordinates() {
        assertArrayEquals(floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f), PictureState().textureCoords(), e)
        assertArrayEquals(floatArrayOf(1f, 1f, 0f, 1f, 1f, 0f, 0f, 0f), PictureState(flipH = true).textureCoords(), e)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f), PictureState(flipV = true).textureCoords(), e)
    }

    @Test fun gridCellsAreRealSize() {
        // 0.25 x 0.20 m with 0.10 m cells: x at 0, .1, .2, .25 and y at 0, .1, .2
        val lines = PictureState(width = 0.25f, height = 0.2f).gridLines()
        assertEquals((4 + 3) * 4, lines.size)
        assertEquals(0.1f / 0.25f - 0.5f, lines[4], e)
    }

    @Test fun rollStaysNormalized() {
        assertEquals(-170f, PictureState(rollDegrees = 100f).rotated(90f).rollDegrees, e)
        assertEquals(180f, PictureState.normalizeDegrees(-180f), e)
    }

    @Test fun numbersInArabicDigitsAreAccepted() {
        assertEquals(125.5f, parseNumber("\u0661\u0662\u0665\u066B\u0665")!!, e)
        assertEquals(80.5f, parseNumber(" 80,5 ")!!, e)
        assertNull(parseNumber("abc"))
        assertNull(parseNumber("-3"))
        assertNull(parseNumber("NaN"))
    }
}
