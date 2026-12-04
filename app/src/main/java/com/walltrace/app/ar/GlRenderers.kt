package com.walltrace.app.ar

import android.graphics.Bitmap
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

internal fun floatBuffer(size: Int): FloatBuffer =
    ByteBuffer.allocateDirect(size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

internal fun floatBuffer(values: FloatArray): FloatBuffer =
    floatBuffer(values.size).apply { put(values); position(0) }

private fun buildProgram(vertex: String, fragment: String): Int {
    fun shader(type: Int, source: String): Int {
        val id = GLES20.glCreateShader(type)
        GLES20.glShaderSource(id, source)
        GLES20.glCompileShader(id)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(id, GLES20.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { "Shader error: " + GLES20.glGetShaderInfoLog(id) }
        return id
    }
    val p = GLES20.glCreateProgram()
    GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vertex))
    GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
    GLES20.glLinkProgram(p)
    val ok = IntArray(1)
    GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
    check(ok[0] != 0) { "Link error: " + GLES20.glGetProgramInfoLog(p) }
    return p
}

private const val TEXTURED_VERTEX = """
uniform mat4 uMvp;
attribute vec4 aPosition;
attribute vec2 aTexCoord;
varying vec2 vTexCoord;
void main() { gl_Position = uMvp * aPosition; vTexCoord = aTexCoord; }
"""

private val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

private fun drawStrip(program: Int, mvp: FloatArray, positions: FloatBuffer, texCoords: FloatBuffer) {
    val position = GLES20.glGetAttribLocation(program, "aPosition")
    val texCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
    GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uMvp"), 1, false, mvp, 0)
    positions.position(0)
    texCoords.position(0)
    GLES20.glVertexAttribPointer(position, 2, GLES20.GL_FLOAT, false, 0, positions)
    GLES20.glVertexAttribPointer(texCoord, 2, GLES20.GL_FLOAT, false, 0, texCoords)
    GLES20.glEnableVertexAttribArray(position)
    GLES20.glEnableVertexAttribArray(texCoord)
    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    GLES20.glDisableVertexAttribArray(position)
    GLES20.glDisableVertexAttribArray(texCoord)
}

/** Draws the ARCore camera image behind everything else. */
internal class CameraBackground {
    var textureId = 0
        private set
    private var program = 0
    val ndcCorners = floatBuffer(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    val texCoords = floatBuffer(8)

    fun create() {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        textureId = ids[0]
        val target = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        GLES20.glBindTexture(target, textureId)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        program = buildProgram(
            TEXTURED_VERTEX,
            """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES uTexture;
            varying vec2 vTexCoord;
            void main() { gl_FragColor = texture2D(uTexture, vTexCoord); }
            """.trimIndent(),
        )
    }

    fun draw() {
        GLES20.glUseProgram(program)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, textureId)
        drawStrip(program, IDENTITY, ndcCorners, texCoords)
    }
}

/** The user's picture: a textured quad of side 1, sized by the model matrix. */
internal class PictureQuad {
    private var program = 0
    private var textureId = 0
    private val corners = floatBuffer(floatArrayOf(-0.5f, -0.5f, 0.5f, -0.5f, -0.5f, 0.5f, 0.5f, 0.5f))
    private val texCoords = floatBuffer(8)
    var hasTexture = false
        private set

    fun create() {
        hasTexture = false
        textureId = 0
        program = buildProgram(
            TEXTURED_VERTEX,
            """
            precision mediump float;
            uniform sampler2D uTexture;
            uniform float uOpacity;
            varying vec2 vTexCoord;
            void main() { gl_FragColor = texture2D(uTexture, vTexCoord) * uOpacity; }
            """.trimIndent(),
        )
    }

    fun upload(bitmap: Bitmap) {
        if (textureId == 0) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            textureId = ids[0]
        }
        // Power-of-two size allows mipmaps, which stops the picture shimmering from a distance.
        // The quad's own dimensions restore the aspect ratio.
        fun pot(v: Int) = (Integer.highestOneBit(v - 1) shl 1).coerceIn(2, 2048)
        val scaled = Bitmap.createScaledBitmap(bitmap, pot(bitmap.width), pot(bitmap.height), true)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, scaled, 0)
        GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        if (scaled !== bitmap) scaled.recycle()
        hasTexture = true
    }

    fun draw(mvp: FloatArray, uv: FloatArray, opacity: Float) {
        texCoords.position(0)
        texCoords.put(uv)
        GLES20.glUseProgram(program)
        GLES20.glEnable(GLES20.GL_BLEND)
        // Android bitmaps are premultiplied.
        GLES20.glBlendFunc(GLES20.GL_ONE, GLES20.GL_ONE_MINUS_SRC_ALPHA)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textureId)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "uOpacity"), opacity)
        drawStrip(program, mvp, corners, texCoords)
    }
}

/** Solid colour lines, used for the grid and for outlining detected walls. */
internal class LineRenderer {
    private var program = 0

    fun create() {
        program = buildProgram(
            """
            uniform mat4 uMvp;
            attribute vec4 aPosition;
            void main() { gl_Position = uMvp * aPosition; }
            """.trimIndent(),
            """
            precision mediump float;
            uniform vec4 uColor;
            void main() { gl_FragColor = uColor; }
            """.trimIndent(),
        )
    }

    /** [components] is the number of floats per vertex (2 or 3). */
    fun draw(mvp: FloatArray, vertices: FloatBuffer, components: Int, count: Int, mode: Int, color: FloatArray) {
        GLES20.glUseProgram(program)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glLineWidth(3f)
        val position = GLES20.glGetAttribLocation(program, "aPosition")
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "uMvp"), 1, false, mvp, 0)
        GLES20.glUniform4fv(GLES20.glGetUniformLocation(program, "uColor"), 1, color, 0)
        vertices.position(0)
        GLES20.glVertexAttribPointer(position, components, GLES20.GL_FLOAT, false, 0, vertices)
        GLES20.glEnableVertexAttribArray(position)
        GLES20.glDrawArrays(mode, 0, count)
        GLES20.glDisableVertexAttribArray(position)
    }
}
