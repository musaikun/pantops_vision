package app.pantops.vision

import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import java.io.File

/** モデル1つと、その入れ物 */
private class Model(file: File, accelerator: Accelerator) : AutoCloseable {
    private val open = ArrayList<AutoCloseable>()
    private val model: CompiledModel
    private val inputs: List<TensorBuffer>
    private val outputs: List<TensorBuffer>

    init {
        try {
            model = CompiledModel.create(file.path, CompiledModel.Options(accelerator)).also { open += it }
            inputs = model.createInputBuffers().also { open += it }
            outputs = model.createOutputBuffers().also { open += it }
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    fun run(vararg input: FloatArray): List<FloatArray> {
        input.forEachIndexed { i, v -> inputs[i].writeFloat(v) }
        model.run(inputs, outputs)
        return outputs.map { it.readFloat() }
    }

    override fun close() {
        open.asReversed().forEach { runCatching { it.close() } }
        open.clear()
    }
}

/** GPU で動かし、使えない・計算が壊れる機種では CPU に替える。作るのも使うのも同じスレッドで行う */
abstract class OnDevice<T : AutoCloseable> : AutoCloseable {
    protected abstract fun load(accelerator: Accelerator): T
    private var engine: T? = null
    var onGpu = true
        private set

    protected fun compute(body: (T) -> FloatArray): FloatArray {
        if (onGpu) {
            try {
                val out = body(engine ?: load(Accelerator.GPU).also { engine = it })
                if (out.all { it.isFinite() }) return out
                Log.w(TAG, "GPU の計算が壊れたので CPU に替える")
            } catch (e: Exception) {
                Log.w(TAG, "GPU を使えないので CPU に替える", e)
            }
            close()
            onGpu = false
        }
        return body(engine ?: load(Accelerator.CPU).also { engine = it })
    }

    override fun close() {
        engine?.close()
        engine = null
    }

    private companion object { const val TAG = "OnDevice" }
}

/** 物の場所と大まかな種類を見つける */
class Detector(private val models: Models) : OnDevice<Detector.Engine>() {
    private val input = FloatArray(3 * RfDetr.SIZE * RfDetr.SIZE)

    fun detect(frame: Frame): List<Detection> {
        RfDetr.toInput(frame, input)
        val out = compute { it.run(input) }
        val n = RfDetr.QUERIES * 4
        return RfDetr.decode(out.copyOfRange(0, n), out.copyOfRange(n, out.size))
    }

    override fun load(accelerator: Accelerator) = Engine(models, accelerator)

    class Engine(models: Models, accelerator: Accelerator) : AutoCloseable {
        private val first = Model(models.file(Models.FIND_1), accelerator)
        private val second = try {
            Model(models.file(Models.FIND_2), accelerator)
        } catch (e: Exception) {
            first.close()
            throw e
        }

        /** 枠の後ろに、種類ごとの点数をつなげて返す */
        fun run(input: FloatArray): FloatArray {
            val a = first.run(input)
            val b = second.run(
                a.sized(RfDetr.PROPOSALS * RfDetr.MEMORY),
                RfDetr.topBoxes(a.sized(RfDetr.PROPOSALS * RfDetr.CLASSES), a.sized(RfDetr.PROPOSALS * 4)),
            )
            return b.sized(RfDetr.QUERIES * 4) + b.sized(RfDetr.QUERIES * RfDetr.CLASSES)
        }

        /** 出力の順番は変換で変わりうるので、大きさで見分ける */
        private fun List<FloatArray>.sized(n: Int) =
            firstOrNull { it.size == n } ?: error("大きさ $n の出力が無い: ${map { it.size }}")

        override fun close() {
            second.close()
            first.close()
        }
    }
}

/** 物の見た目を数字の並びにする。同じ品目どうしは近い並びになる */
class Embedder(private val models: Models) : OnDevice<AutoCloseable>() {
    private val input = FloatArray(3 * SIZE * SIZE)

    fun look(frame: Frame): FloatArray {
        toModelInput(frame, SIZE, HALF, HALF, input)
        return unit(compute { (it as Model).run(input)[0] })
    }

    override fun load(accelerator: Accelerator): AutoCloseable = Model(models.file(Models.TELL), accelerator)

    companion object {
        const val SIZE = 224
        val HALF = floatArrayOf(0.5f, 0.5f, 0.5f)
    }
}
