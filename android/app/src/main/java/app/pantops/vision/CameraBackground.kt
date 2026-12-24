package app.pantops.vision

import android.opengl.GLES11Ext
import android.opengl.GLES20
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/** カメラの映像を画面いっぱいに描く（GL のスレッドで使う） */
class CameraBackground {
    val textureId: Int
    private val program: Int
    private val quad = buffer(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
    private val uv = buffer(FloatArray(8))
    private var uvReady = false

    init {
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        textureId = ids[0]
        GLES20.glBindTexture(TARGET, textureId)
        GLES20.glTexParameteri(TARGET, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(TARGET, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(TARGET, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(TARGET, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER, VERTEX))
        GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER, FRAGMENT))
        GLES20.glLinkProgram(program)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { GLES20.glGetProgramInfoLog(program) }
    }

    fun draw(frame: Frame) {
        if (frame.hasDisplayGeometryChanged() || !uvReady) {
            quad.rewind(); uv.rewind()
            frame.transformCoordinates2d(Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES, quad, Coordinates2d.TEXTURE_NORMALIZED, uv)
            uvReady = true
        }
        if (frame.timestamp == 0L) return   // まだ映像が来ていない
        quad.rewind(); uv.rewind()
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(TARGET, textureId)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "u_Tex"), 0)
        val p = GLES20.glGetAttribLocation(program, "a_Pos")
        val t = GLES20.glGetAttribLocation(program, "a_Uv")
        GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glVertexAttribPointer(t, 2, GLES20.GL_FLOAT, false, 0, uv)
        GLES20.glEnableVertexAttribArray(p)
        GLES20.glEnableVertexAttribArray(t)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(p)
        GLES20.glDisableVertexAttribArray(t)
    }

    private fun shader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        val ok = IntArray(1)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { GLES20.glGetShaderInfoLog(s) }
        return s
    }

    private fun buffer(a: FloatArray): FloatBuffer =
        ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); rewind() }

    private companion object {
        const val TARGET = GLES11Ext.GL_TEXTURE_EXTERNAL_OES
        const val VERTEX = "attribute vec4 a_Pos; attribute vec2 a_Uv; varying vec2 v_Uv; void main() { gl_Position = a_Pos; v_Uv = a_Uv; }"
        const val FRAGMENT = "#extension GL_OES_EGL_image_external : require\n" +
            "precision mediump float; varying vec2 v_Uv; uniform samplerExternalOES u_Tex; void main() { gl_FragColor = texture2D(u_Tex, v_Uv); }"
    }
}
