package app.pantops.vision

import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 大きく開いた模型の風景に要る物。[phone] より見る人の側は、中が見えるように薄くする */
class CloudView(val scenery: Scenery, val sight: Sight?, val orbit: Orbit, val phone: Vec3)

/**
 * 風景の点を、縁の透けた丸にして重ね、煙のように柔らかくつなげて描く（GL のスレッドで使う）。
 * 点を足したり、間を埋めたりはしない。1つの点は、升から少しはみ出す大きさまで
 */
class Cloud {
    private val program = GLES20.glCreateProgram()
    private val buffer = IntArray(1).also { GLES20.glGenBuffers(1, it, 0) }[0]
    private var scenery: Scenery? = null
    private var sight: Sight? = null
    private var count = 0

    init {
        for ((type, src) in listOf(GLES20.GL_VERTEX_SHADER to VERTEX, GLES20.GL_FRAGMENT_SHADER to FRAGMENT)) {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { GLES20.glGetShaderInfoLog(s) }
            GLES20.glAttachShader(program, s)
        }
        GLES20.glLinkProgram(program)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { GLES20.glGetProgramInfoLog(program) }
    }

    fun draw(view: CloudView, width: Int, height: Int) {
        GLES20.glClearColor(BACK, BACK, BACK, 1f)
        GLES20.glDepthMask(true)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buffer)
        if (view.scenery !== scenery || view.sight !== sight) load(view)
        GLES20.glUseProgram(program)
        val o = view.orbit
        val scale = minOf(width, height) / 2f * Orbit.FOCUS
        val near = level(Vec3(o.eye.x - view.phone.x, 0f, o.eye.z - view.phone.z))
        put("u_Eye", o.eye); put("u_Right", o.right); put("u_Up", o.up); put("u_Into", o.forward); put("u_Phone", view.phone); put("u_Near", near)
        GLES20.glUniform2f(at("u_Scale"), scale / (width / 2f), scale / (height / 2f))
        GLES20.glUniform1f(at("u_Dot"), Scene.CELL * SPREAD * scale)
        val p = GLES20.glGetAttribLocation(program, "a_At"); val c = GLES20.glGetAttribLocation(program, "a_Color")
        GLES20.glVertexAttribPointer(p, 3, GLES20.GL_FLOAT, false, STRIDE, 0)
        GLES20.glVertexAttribPointer(c, 4, GLES20.GL_UNSIGNED_BYTE, true, STRIDE, 12)
        GLES20.glEnableVertexAttribArray(p); GLES20.glEnableVertexAttribArray(c)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        // 1回目は奥行きだけ。少し奥に書いておき、同じ面の点どうしは混ざり、裏の点は透けないようにする
        GLES20.glUniform1f(at("u_Behind"), Scene.CELL * 2)
        GLES20.glColorMask(false, false, false, false)
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, count)
        GLES20.glColorMask(true, true, true, true)
        // 2回目に、透ける丸を重ねる
        GLES20.glUniform1f(at("u_Behind"), 0f)
        GLES20.glDepthMask(false)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFuncSeparate(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA, GLES20.GL_ZERO, GLES20.GL_ONE)
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, count)
        // カメラの映像を描く側は、何も設定されていない前提でいる
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDepthMask(true)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisableVertexAttribArray(p); GLES20.glDisableVertexAttribArray(c)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
    }

    private fun load(view: CloudView) {
        val s = view.scenery
        scenery = s; sight = view.sight; count = s.size
        val b = ByteBuffer.allocateDirect(count * STRIDE).order(ByteOrder.nativeOrder())
        for (i in 0 until count) {
            val x = s.at[3 * i]; val y = s.at[3 * i + 1]; val z = s.at[3 * i + 2]
            val c = if (view.sight?.sees(x, y, z) == true) Sight.lit(s.colors[i]) else s.colors[i]
            b.putFloat(x).putFloat(y).putFloat(z)
            b.put((c shr 16).toByte()).put((c shr 8).toByte()).put(c.toByte()).put(-1)
        }
        b.rewind()
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, count * STRIDE, b, GLES20.GL_DYNAMIC_DRAW)
    }

    private fun at(name: String) = GLES20.glGetUniformLocation(program, name)
    private fun put(name: String, v: Vec3) = GLES20.glUniform3f(at(name), v.x, v.y, v.z)

    private companion object {
        const val STRIDE = 16
        /** 丸の直径が、升の何倍か。大きいほど滑らかだが、見ていない所まで埋まって見える */
        const val SPREAD = 2.6f
        const val BACK = 0.77f
        const val VERTEX = """
            attribute vec3 a_At; attribute vec4 a_Color;
            uniform vec3 u_Eye; uniform vec3 u_Right; uniform vec3 u_Up; uniform vec3 u_Into; uniform vec3 u_Phone; uniform vec3 u_Near;
            uniform vec2 u_Scale; uniform float u_Dot; uniform highp float u_Behind;
            varying vec4 v_Color;
            void main() {
                vec3 d = a_At - u_Eye;
                float depth = dot(d, u_Into);
                bool front = dot(a_At - u_Phone, u_Near) > 0.3;
                v_Color = vec4(a_Color.rgb, front ? 0.10 : 0.92);
                if (depth < 0.1 || (front && u_Behind > 0.0)) { gl_Position = vec4(2.0, 2.0, 2.0, 1.0); gl_PointSize = 1.0; return; }
                // 0.1m から 40m までを、画面の奥行きにする
                float z = 40.1 / 39.9 - (8.0 / 39.9) / (depth + u_Behind);
                gl_Position = vec4(dot(d, u_Right) * u_Scale.x, dot(d, u_Up) * u_Scale.y, z * depth, depth);
                gl_PointSize = clamp(u_Dot / depth, 2.0, 96.0);
            }"""
        const val FRAGMENT = """
            precision mediump float;
            varying vec4 v_Color; uniform highp float u_Behind;
            void main() {
                vec2 p = gl_PointCoord * 2.0 - 1.0;
                float r = dot(p, p);
                if (r > (u_Behind > 0.0 ? 0.35 : 1.0)) discard;
                gl_FragColor = vec4(v_Color.rgb, v_Color.a * exp(-2.5 * r) * (1.0 - r));
            }"""
    }
}
