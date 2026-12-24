package app.pantops.vision

import android.util.Log
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import java.io.File

/** モデル1つと、その入れ物 */
private class Model(file: File, how: How) : AutoCloseable {
    private val open = ArrayList<AutoCloseable>()
    private val model: CompiledModel
    private val inputs: List<TensorBuffer>
    private val outputs: List<TensorBuffer>

    init {
        try {
            model = CompiledModel.create(file.path, how.options()).also { open += it }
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

/** モデルの動かし方。速い順 */
enum class How(val label: String) {
    GPU("GPU"), GPU_FP32("GPU(FP32)"), GPU_GL("GPU(GL)"), CPU("CPU");

    fun options(): CompiledModel.Options = when (this) {
        CPU -> CompiledModel.Options(Accelerator.CPU).apply { cpuOptions = CompiledModel.CpuOptions(numThreads = 4) }
        GPU -> CompiledModel.Options(Accelerator.GPU)
        // 半分の精度だと桁があふれて計算が壊れる機種がある
        GPU_FP32 -> gpu(CompiledModel.GpuOptions(precision = CompiledModel.GpuOptions.Precision.FP32))
        // OpenCL を使えない機種がある
        GPU_GL -> gpu(CompiledModel.GpuOptions(backend = CompiledModel.GpuOptions.Backend.OPENGL))
    }

    private fun gpu(o: CompiledModel.GpuOptions) = CompiledModel.Options(Accelerator.GPU).apply { gpuOptions = o }
}

/** 動く方法が見つかるまで順に試す。作るのも使うのも同じスレッドで行う */
abstract class OnDevice<T : AutoCloseable>(private val name: String, memo: Memo) : AutoCloseable {
    protected abstract fun load(how: How): T
    /** 初めて動いた方法の答えが正しいかを確かめる。違えば例外を投げる */
    protected open fun check(engine: T) {}
    private val ladder = Ladder(name, How.entries.size, memo)
    private var engine: T? = null
    val how get() = How.entries[ladder.step]

    protected fun compute(body: (T) -> FloatArray): FloatArray {
        while (true) {
            val first = engine == null
            try {
                if (first) ladder.trying()
                val out = body(engine ?: load(how).also { engine = it })
                check(out.all { it.isFinite() }) { "計算が壊れた（NaN）" }
                if (first) {
                    if (how != How.CPU && !ladder.proven) check(engine!!)
                    ladder.worked()
                    Report.add("$name: ${how.label} で動いた")
                }
                return out
            } catch (e: Exception) {
                Log.w("OnDevice", "$name: ${how.label} を使えない", e)
                Report.add("$name: ${how.label} を使えない: ${e.javaClass.simpleName} ${e.message}")
                close()
                if (ladder.isLast) { ladder.worked(); throw e }
                ladder.failed()
            }
        }
    }

    override fun close() {
        engine?.close()
        engine = null
    }
}

/** 物の場所と大まかな種類を見つける。前半は GPU、後半は細かく場所を拾う計算なので CPU で動かす */
class Detector(private val models: Models, memo: Memo) : OnDevice<Detector.Engine>("認識", memo) {
    private val input = FloatArray(3 * DFine.SIZE * DFine.SIZE)

    fun detect(frame: Frame): List<Detection> {
        DFine.toInput(frame, input)
        val out = compute { it.run(input) }
        val n = DFine.QUERIES * 4
        return DFine.decode(out.copyOfRange(0, n), out.copyOfRange(n, out.size))
    }

    override fun load(how: How) = Engine(models, how)

    /** GPU で動いても、答えだけが違う機種がある。初めての方法は、同じ映像を CPU でも計算して見比べる */
    override fun check(engine: Engine) {
        val right = Model(models.file(Models.FIND_1), How.CPU).use { it.run(input) }
        val alike = DFine.MAPS.minOf { DFine.alike(engine.maps.sized(it), right.sized(it)) }
        Report.add("認識: CPU の答えとの一致 %.4f".format(alike))
        check(alike > 0.98f) { "計算の答えが違う" }
    }

    class Engine(models: Models, how: How) : AutoCloseable {
        private val first = Model(models.file(Models.FIND_1), how)
        private val second = try {
            Model(models.file(Models.FIND_2), How.CPU)
        } catch (e: Exception) {
            first.close()
            throw e
        }
        var maps = emptyList<FloatArray>()
            private set

        /** 枠の後ろに、種類ごとの点数をつなげて返す */
        fun run(input: FloatArray): FloatArray {
            maps = first.run(input)
            // 大きさで、どの入力に入れるかを決める
            val b = second.run(*DFine.MAPS.map { maps.sized(it) }.toTypedArray())
            return b.sized(DFine.QUERIES * 4) + b.sized(DFine.QUERIES * DFine.CLASSES)
        }

        override fun close() {
            second.close()
            first.close()
        }
    }
}

/** 出力の順番は変換で変わりうるので、大きさで見分ける */
private fun List<FloatArray>.sized(n: Int) =
    firstOrNull { it.size == n } ?: error("大きさ $n の出力が無い: ${map { it.size }}")

/** 物の見た目を数字の並びにする。同じ品目どうしは近い並びになる */
class Embedder(private val models: Models, memo: Memo) : OnDevice<AutoCloseable>("見分け", memo) {
    private val input = FloatArray(3 * SIZE * SIZE)

    fun look(frame: Frame): FloatArray {
        toModelInput(frame, SIZE, HALF, HALF, input)
        return unit(compute { (it as Model).run(input)[0] })
    }

    override fun load(how: How): AutoCloseable = Model(models.file(Models.TELL), how)

    companion object {
        const val SIZE = 224
        val HALF = floatArrayOf(0.5f, 0.5f, 0.5f)
    }
}
