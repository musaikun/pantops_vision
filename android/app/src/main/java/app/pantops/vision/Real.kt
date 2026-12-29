package app.pantops.vision

import android.opengl.GLES20
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer

/** 形の決まった所を、実写で描く（GL のスレッドで使う）。煙のように描いた風景の上に重ねる */
class Real {
    private class Sheet(val texture: Int, val points: Int, val marks: Int, val corners: Int) { var count = 0; var patch: Patch? = null }

    private val program = link(VERTEX, FRAGMENT)
    private val sheets = HashMap<Page, Sheet>()
    private var patches = emptyList<Patch>()
    private var sight: Sight? = null
    private var marks = ByteBuffer.allocateDirect(0)

    fun draw(view: CloudView, width: Int, height: Int) {
        if (view.real !== patches || view.sight !== sight) load(view)
        if (patches.isEmpty()) return
        GLES20.glUseProgram(program)
        aimAt(program, view.orbit, width, height)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program, "u_Tex"), 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        val p = GLES20.glGetAttribLocation(program, "a_At"); val t = GLES20.glGetAttribLocation(program, "a_Uv"); val s = GLES20.glGetAttribLocation(program, "a_Solid")
        val gain = GLES20.glGetUniformLocation(program, "u_Gain")
        for (k in intArrayOf(p, t, s)) GLES20.glEnableVertexAttribArray(k)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST); GLES20.glDepthFunc(GLES20.GL_LEQUAL); GLES20.glDepthMask(true)
        // 裏から見た壁は描かない。外から見ても、部屋の中が見える
        GLES20.glEnable(GLES20.GL_CULL_FACE)
        GLES20.glEnable(GLES20.GL_BLEND); GLES20.glBlendFuncSeparate(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA, GLES20.GL_ZERO, GLES20.GL_ONE)
        for (patch in patches) {
            val sheet = sheets[patch.page] ?: continue
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sheet.texture)
            GLES20.glUniform3fv(gain, 1, patch.gain, 0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, sheet.points)
            GLES20.glVertexAttribPointer(p, 3, GLES20.GL_FLOAT, false, STRIDE, 0)
            GLES20.glVertexAttribPointer(t, 2, GLES20.GL_FLOAT, false, STRIDE, 12)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, sheet.marks)
            GLES20.glVertexAttribPointer(s, 2, GLES20.GL_UNSIGNED_BYTE, true, 0, 0)
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, sheet.corners)
            GLES20.glDrawElements(GLES20.GL_TRIANGLES, sheet.count, GLES20.GL_UNSIGNED_SHORT, 0)
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0); GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
        for (k in intArrayOf(p, t, s)) GLES20.glDisableVertexAttribArray(k)
        // カメラの映像を描く側は、何も設定されていない前提でいる
        GLES20.glDisable(GLES20.GL_BLEND); GLES20.glDisable(GLES20.GL_CULL_FACE); GLES20.glDisable(GLES20.GL_DEPTH_TEST)
    }

    private fun load(view: CloudView) {
        patches = view.real; sight = view.sight
        val used = patches.mapTo(HashSet()) { it.page }
        for (old in sheets.keys.filter { it !in used }) sheets.remove(old)!!.let { GLES20.glDeleteTextures(1, intArrayOf(it.texture), 0); GLES20.glDeleteBuffers(3, intArrayOf(it.points, it.marks, it.corners), 0) }
        for (patch in patches) {
            val page = patch.page
            val sheet = sheets.getOrPut(page) { sheet(page) }
            val n = page.columns * page.rows
            if (marks.capacity() < 2 * n) marks = ByteBuffer.allocateDirect(2 * n)
            marks.clear()
            for (i in 0 until n) {
                val shown = patch.solid[i] > 0
                marks.put(if (shown) -1 else 0).put(if (shown && sight?.sees(page.at[3 * i], page.at[3 * i + 1], page.at[3 * i + 2]) == true) -1 else 0)
            }
            marks.flip()
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, sheet.marks)
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, 2 * n, marks, GLES20.GL_DYNAMIC_DRAW)
            if (sheet.patch === patch) continue
            sheet.patch = patch; sheet.count = patch.corners.size
            val c = ByteBuffer.allocateDirect(sheet.count * 2).order(ByteOrder.nativeOrder()).asShortBuffer().apply { put(patch.corners); rewind() }
            GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, sheet.corners)
            GLES20.glBufferData(GLES20.GL_ELEMENT_ARRAY_BUFFER, sheet.count * 2, c, GLES20.GL_DYNAMIC_DRAW)
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0); GLES20.glBindBuffer(GLES20.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    private fun sheet(page: Page): Sheet {
        val texture = IntArray(1); val buffers = IntArray(3)
        GLES20.glGenTextures(1, texture, 0); GLES20.glGenBuffers(3, buffers, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture[0])
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 2)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGB, page.width, page.height, 0, GLES20.GL_RGB, GLES20.GL_UNSIGNED_SHORT_5_6_5, ShortBuffer.wrap(page.pixels))
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
        for (k in listOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, k, GLES20.GL_LINEAR)
        for (k in listOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, k, GLES20.GL_CLAMP_TO_EDGE)
        val n = page.columns * page.rows
        val b = ByteBuffer.allocateDirect(n * STRIDE).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (i in 0 until n) {
            for (k in 0..2) b.put(page.at[3 * i + k].let { if (it.isNaN()) 0f else it })
            b.put(page.uv[2 * i]).put(page.uv[2 * i + 1])
        }
        b.rewind()
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, buffers[0])
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, n * STRIDE, b, GLES20.GL_STATIC_DRAW)
        return Sheet(texture[0], buffers[0], buffers[1], buffers[2])
    }

    private companion object {
        const val STRIDE = 20
        const val VERTEX = """
            attribute vec3 a_At; attribute vec2 a_Uv; attribute vec2 a_Solid;
            uniform vec3 u_Eye; uniform vec3 u_Right; uniform vec3 u_Up; uniform vec3 u_Into; uniform vec2 u_Scale;
            varying vec2 v_Uv; varying vec2 v_Solid;
            void main() {
                vec3 d = a_At - u_Eye;
                float depth = dot(d, u_Into);
                float z = 40.1 / 39.9 - (8.0 / 39.9) / max(depth, 0.01);
                gl_Position = vec4(dot(d, u_Right) * u_Scale.x, dot(d, u_Up) * u_Scale.y, z * depth, depth);
                v_Uv = a_Uv; v_Solid = a_Solid;
            }"""
        const val FRAGMENT = """
            precision mediump float;
            varying highp vec2 v_Uv; varying vec2 v_Solid; uniform sampler2D u_Tex; uniform vec3 u_Gain;
            void main() {
                if (v_Solid.x < 0.05) discard;
                vec3 c = texture2D(u_Tex, v_Uv).rgb * u_Gain;
                // 今見ている所は、うっすら青くする。実写なので、色は濃く変えない
                gl_FragColor = vec4(mix(c, vec3(0.09, 0.61, 1.0), 0.22 * v_Solid.y), v_Solid.x);
            }"""
    }
}

/** GL のプログラムを作る */
fun link(vertex: String, fragment: String): Int {
    val p = GLES20.glCreateProgram(); val ok = IntArray(1)
    for ((type, src) in listOf(GLES20.GL_VERTEX_SHADER to vertex, GLES20.GL_FRAGMENT_SHADER to fragment)) {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { GLES20.glGetShaderInfoLog(s) }
        GLES20.glAttachShader(p, s)
    }
    GLES20.glLinkProgram(p)
    GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
    check(ok[0] != 0) { GLES20.glGetProgramInfoLog(p) }
    return p
}

/** 模型を見る向きを、プログラムに渡す。[MapPanel] の画面の置き方と同じ */
fun aimAt(program: Int, o: Orbit, width: Int, height: Int) {
    fun put(name: String, v: Vec3) = GLES20.glUniform3f(GLES20.glGetUniformLocation(program, name), v.x, v.y, v.z)
    put("u_Eye", o.eye); put("u_Right", o.right); put("u_Up", o.up); put("u_Into", o.forward)
    val scale = minOf(width, height) / 2f * Orbit.FOCUS
    GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "u_Scale"), scale / (width / 2f), scale / (height / 2f))
}
