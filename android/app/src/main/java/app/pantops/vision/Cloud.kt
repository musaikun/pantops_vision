package app.pantops.vision

import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/** 大きく開いた模型の風景に要る物。[real] は、形が決まって実写で見せる所。[phone] より見る人の側は、中が見えるように薄くする */
class CloudView(val scenery: Scenery, val sight: Sight?, val orbit: Orbit, val phone: Vec3, val real: List<Patch> = emptyList())

/**
 * 風景の点を、大きくて薄い丸にして何重にも重ね、煙のように柔らかくつなげて描く（GL のスレッドで使う）。
 * 丸の縁や重なりの順が見えないように、1つずつは薄くする。ぼけた絵なので、小さく描いて引き伸ばす。
 * 点は足さないが、測った所から10cmほどはにじむ
 */
class Cloud {
    private val program = link(VERTEX, FRAGMENT)
    private val spread = link(SCREEN, COPY)
    private val buffer = IntArray(1).also { GLES20.glGenBuffers(1, it, 0) }[0]
    private val square = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); rewind() }
    private var real: Real? = null
    private var realBroken = false
    private var scenery: Scenery? = null
    private var sight: Sight? = null
    private var count = 0
    // 小さく描くための絵
    private val target = IntArray(1); private val picture = IntArray(1); private val depths = IntArray(1)
    private var w = 0
    private var h = 0

    /** 描く先を、画面の [SMALL] 分の1の絵にする */
    private fun aim(width: Int, height: Int) {
        val nw = max(1, width / SMALL); val nh = max(1, height / SMALL)
        if (target[0] == 0) { GLES20.glGenFramebuffers(1, target, 0); GLES20.glGenTextures(1, picture, 0); GLES20.glGenRenderbuffers(1, depths, 0) }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, picture[0])
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target[0])
        if (nw != w || nh != h) {
            w = nw; h = nh
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            for (k in listOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, k, GLES20.GL_LINEAR)
            for (k in listOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, k, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, depths[0])
            GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, GLES20.GL_DEPTH_COMPONENT16, w, h)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, picture[0], 0)
            GLES20.glFramebufferRenderbuffer(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT, GLES20.GL_RENDERBUFFER, depths[0])
        }
        GLES20.glViewport(0, 0, w, h)
    }

    fun draw(view: CloudView, width: Int, height: Int) {
        aim(width, height)
        GLES20.glClearColor(BACK, BACK, BACK, 1f)
        GLES20.glDepthMask(true)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buffer)
        if (view.scenery !== scenery || view.sight !== sight) load(view)
        depths(view, w, h)
        val scale = minOf(w, h) / 2f * Orbit.FOCUS
        // 2回目に、透ける丸を重ねる
        GLES20.glUniform1f(at("u_Behind"), 0f)
        GLES20.glUniform1f(at("u_Dot"), Scene.CELL * SPREAD * scale)
        GLES20.glDepthMask(false)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFuncSeparate(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA, GLES20.GL_ZERO, GLES20.GL_ONE)
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, count)
        // カメラの映像を描く側は、何も設定されていない前提でいる
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDepthMask(true)
        done()
        // 画面いっぱいに引き伸ばす
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glUseProgram(spread)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(spread, "u_Tex"), 0)
        val q = GLES20.glGetAttribLocation(spread, "a_Pos")
        GLES20.glVertexAttribPointer(q, 2, GLES20.GL_FLOAT, false, 0, square)
        GLES20.glEnableVertexAttribArray(q)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(q)
        // 形の決まった所は、その上に実写で描く。手前に煙がある所は隠れるように、先に奥行きだけを書く
        GLES20.glDepthMask(true)
        GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT)
        if (view.real.isNotEmpty()) { GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buffer); depths(view, width, height); done() }
        if (realBroken || view.real.isEmpty()) return
        try {
            (real ?: Real().also { real = it }).draw(view, width, height)
        } catch (e: RuntimeException) {
            // 実写で描けない端末でも、煙の風景は見られるようにする
            realBroken = true
            Report.add("実写: ${e.javaClass.simpleName} ${e.message}")
        }
    }

    /** 点の奥行きだけを書く。少し奥に書いておき、同じ面の点どうしは混ざり、裏の点は透けないようにする。点の設定は、そのまま次に使える */
    private fun depths(view: CloudView, width: Int, height: Int) {
        val o = view.orbit
        GLES20.glUseProgram(program)
        aimAt(program, o, width, height)
        put("u_Phone", view.phone); put("u_Near", level(Vec3(o.eye.x - view.phone.x, 0f, o.eye.z - view.phone.z)))
        val p = at("a_At", true); val c = at("a_Color", true)
        GLES20.glVertexAttribPointer(p, 3, GLES20.GL_FLOAT, false, STRIDE, 0)
        GLES20.glVertexAttribPointer(c, 4, GLES20.GL_UNSIGNED_BYTE, true, STRIDE, 12)
        GLES20.glEnableVertexAttribArray(p); GLES20.glEnableVertexAttribArray(c)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthFunc(GLES20.GL_LEQUAL)
        GLES20.glUniform1f(at("u_Behind"), Scene.CELL * 7)
        GLES20.glUniform1f(at("u_Dot"), Scene.CELL * CORE * minOf(width, height) / 2f * Orbit.FOCUS)
        GLES20.glColorMask(false, false, false, false)
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, count)
        GLES20.glColorMask(true, true, true, true)
    }

    private fun done() {
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDisableVertexAttribArray(at("a_At", true)); GLES20.glDisableVertexAttribArray(at("a_Color", true))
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

    private fun at(name: String, point: Boolean = false) = if (point) GLES20.glGetAttribLocation(program, name) else GLES20.glGetUniformLocation(program, name)
    private fun put(name: String, v: Vec3) = GLES20.glUniform3f(at(name), v.x, v.y, v.z)

    private companion object {
        const val STRIDE = 16
        /** 丸の直径が、升の何倍か。大きいほど滑らかだが、見ていない所まで埋まって見える */
        const val SPREAD = 5.4f
        /** 後ろを隠す芯の直径が、升の何倍か */
        const val CORE = 1.6f
        const val SMALL = 3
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
                v_Color = vec4(a_Color.rgb, front ? 0.03 : 0.34);
                if (depth < 0.1 || (front && u_Behind > 0.0)) { gl_Position = vec4(2.0, 2.0, 2.0, 1.0); gl_PointSize = 1.0; return; }
                // 0.1m から 40m までを、画面の奥行きにする
                float z = 40.1 / 39.9 - (8.0 / 39.9) / (depth + u_Behind);
                gl_Position = vec4(dot(d, u_Right) * u_Scale.x, dot(d, u_Up) * u_Scale.y, z * depth, depth);
                gl_PointSize = clamp(u_Dot / depth, 2.0, 128.0);
            }"""
        const val FRAGMENT = """
            precision mediump float;
            varying vec4 v_Color; uniform highp float u_Behind;
            void main() {
                vec2 p = gl_PointCoord * 2.0 - 1.0;
                float r = dot(p, p);
                if (r > 1.0) discard;
                gl_FragColor = vec4(v_Color.rgb, v_Color.a * exp(-2.5 * r) * (1.0 - r));
            }"""
        const val SCREEN = """
            attribute vec2 a_Pos; varying vec2 v_Uv;
            void main() { gl_Position = vec4(a_Pos, 0.0, 1.0); v_Uv = a_Pos * 0.5 + 0.5; }"""
        const val COPY = """
            precision mediump float; varying vec2 v_Uv; uniform sampler2D u_Tex;
            void main() { gl_FragColor = vec4(texture2D(u_Tex, v_Uv).rgb, 1.0); }"""
    }
}
