package app.pantops.vision

import android.content.res.AssetManager
import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer

/** 端末の中で物を見つける。作るのも使うのも同じスレッドで行う */
class Detector(private val assets: AssetManager) : AutoCloseable {
    private var engine: Engine = try {
        Engine(assets, Accelerator.GPU)
    } catch (e: Exception) {
        Log.w(TAG, "GPU を使えないので CPU で動かす", e)
        Engine(assets, Accelerator.CPU)
    }
    val onGpu get() = engine.accelerator == Accelerator.GPU

    private val input = FloatArray(3 * RfDetr.SIZE * RfDetr.SIZE)

    fun detect(rgba: ByteArray, width: Int, height: Int, rowStride: Int): List<Detection> {
        RfDetr.toInput(rgba, width, height, rowStride, input)
        val out = try {
            engine.run(input)
        } catch (e: Exception) {
            if (!onGpu) throw e
            Log.w(TAG, "GPU での実行に失敗したので CPU に替える", e)
            null
        }
        // 機種によって GPU の計算が壊れることがある。そのときは CPU に替えてやり直す
        if (out == null || (onGpu && out.second.any { !it.isFinite() })) {
            engine.close()
            engine = Engine(assets, Accelerator.CPU)
            val (boxes, logits) = engine.run(input)
            return RfDetr.decode(boxes, logits)
        }
        return RfDetr.decode(out.first, out.second)
    }

    override fun close() = engine.close()

    private class Engine(assets: AssetManager, val accelerator: Accelerator) : AutoCloseable {
        private val open = ArrayList<AutoCloseable>()
        private val first: CompiledModel
        private val second: CompiledModel
        private val firstIn: List<TensorBuffer>
        private val firstOut: List<TensorBuffer>
        private val secondIn: List<TensorBuffer>
        private val secondOut: List<TensorBuffer>

        init {
            try {
                val options = CompiledModel.Options(accelerator)
                first = CompiledModel.create(assets, "rfdetr_graphA_fp16.tflite", options).also { open += it }
                second = CompiledModel.create(assets, "rfdetr_graphB_fp16.tflite", options).also { open += it }
                firstIn = first.createInputBuffers().also { open += it }
                firstOut = first.createOutputBuffers().also { open += it }
                secondIn = second.createInputBuffers().also { open += it }
                secondOut = second.createOutputBuffers().also { open += it }
            } catch (e: Exception) {
                close()
                throw e
            }
        }

        /** 枠と、種類ごとの点数 */
        fun run(input: FloatArray): Pair<FloatArray, FloatArray> {
            firstIn[0].writeFloat(input)
            first.run(firstIn, firstOut)
            val a = firstOut.map { it.readFloat() }
            secondIn[0].writeFloat(a.sized(RfDetr.PROPOSALS * RfDetr.MEMORY))
            secondIn[1].writeFloat(
                RfDetr.topBoxes(a.sized(RfDetr.PROPOSALS * RfDetr.CLASSES), a.sized(RfDetr.PROPOSALS * 4)),
            )
            second.run(secondIn, secondOut)
            val b = secondOut.map { it.readFloat() }
            return b.sized(RfDetr.QUERIES * 4) to b.sized(RfDetr.QUERIES * RfDetr.CLASSES)
        }

        /** 出力の順番は変換で変わりうるので、大きさで見分ける */
        private fun List<FloatArray>.sized(n: Int) =
            firstOrNull { it.size == n } ?: error("大きさ $n の出力が無い: ${map { it.size }}")

        override fun close() {
            open.asReversed().forEach { runCatching { it.close() } }
            open.clear()
        }
    }

    private companion object { const val TAG = "Detector" }
}
