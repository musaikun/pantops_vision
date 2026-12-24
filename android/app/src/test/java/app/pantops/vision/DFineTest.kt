package app.pantops.vision

import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DFineTest {
    private val logits = FloatArray(DFine.QUERIES * DFine.CLASSES) { -9f }
    private val boxes = FloatArray(DFine.QUERIES * 4) { 0.1f }
    private fun put(q: Int, cls: Int, logit: Float, vararg box: Float) {
        logits[q * DFine.CLASSES + cls] = logit
        box.copyInto(boxes, q * 4)
    }

    @Test fun 棚の物だけを残し_重なりは1つにする() {
        put(0, 65, 2f, 0.5f, 0.5f, 0.2f, 0.4f)
        put(1, 11, 1f, 0.5f, 0.5f, 0.2f, 0.4f)   // 同じ場所のカップ
        put(2, 1, 3f, 0.2f, 0.5f, 0.2f, 0.4f)    // 人
        put(3, 65, -3f, 0.8f, 0.5f, 0.2f, 0.4f)  // 点数が低い
        val d = DFine.decode(boxes, logits).single()
        assertEquals("缶", d.label)
        assertEquals(0.4f, d.box.left, 1e-4f)
        assertEquals(0.7f, d.box.bottom, 1e-4f)
    }

    @Test fun ほかの種類と迷っても_数える物の中でいちばん近い種類で出す() {
        put(0, 344, 1f, 0.5f, 0.5f, 0.2f, 0.4f)   // 筆箱（数える物ではない）
        put(0, 21, 0f, 0.5f, 0.5f, 0.2f, 0.4f)
        val d = DFine.decode(boxes, logits).single()
        assertEquals("箱", d.label)
        assertEquals(0.5f, d.score, 1e-4f)
    }

    @Test fun 答えの一致は_同じなら1_違えば小さい() {
        assertEquals(1f, DFine.alike(floatArrayOf(1f, 2f), floatArrayOf(1f, 2f)), 1e-5f)
        assertEquals(0f, DFine.alike(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 1e-5f)
        assertEquals(0f, DFine.alike(floatArrayOf(1f), floatArrayOf(0f)), 1e-5f)
    }

    @Test fun 行の余白を画素として読まない() {
        val stride = 4 * 4 + 8
        val px = ByteArray(stride * 2) { i -> if (i % stride < 16) (-1).toByte() else 0 }
        val out = FloatArray(3 * DFine.SIZE * DFine.SIZE)
        DFine.toInput(Frame(px, stride, 0, 0, 4, 2), out)
        assertEquals(1f, out[0], 1e-4f)
        assertEquals(out[0], out[DFine.SIZE * DFine.SIZE - 1], 1e-4f)
    }

    /** 本物のモデルの出力で確かめる（tools/check_model.py から使う。ふだんは飛ばす） */
    @Test fun realModel() {
        val dir = System.getenv("VISION_FIXTURE")?.let(::File)
        assumeTrue(dir != null)
        dir!!.listFiles { f -> f.name.endsWith(".rgba") }!!.forEach { f ->
            val name = f.nameWithoutExtension
            val (w, h) = File(dir, "$name.size").readText().trim().split(" ").map { it.toInt() }
            val input = FloatArray(3 * DFine.SIZE * DFine.SIZE)
            DFine.toInput(Frame(f.readBytes(), w * 4, 0, 0, w, h), input)
            write(File(dir, "$name.input"), input)
            val lg = File(dir, "$name.logits")
            if (lg.exists()) File(dir, "$name.txt").writeText(
                DFine.decode(read(File(dir, "$name.boxes")), read(lg)).filter { it.score >= 0.4f }.groupingBy { it.label }.eachCount().toString(),
            )
        }
    }

    private fun read(f: File): FloatArray {
        val b = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(b.remaining()).also { b.get(it) }
    }

    private fun write(f: File, a: FloatArray) {
        val b = ByteBuffer.allocate(a.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        b.asFloatBuffer().put(a)
        f.writeBytes(b.array())
    }
}
