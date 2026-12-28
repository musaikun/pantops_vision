package app.pantops.vision

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.util.Log
import androidx.core.graphics.scale
import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/** モデル1つと、その入れ物 */
private class Model(file: File, options: CompiledModel.Options) : AutoCloseable {
    constructor(file: File, how: How) : this(file, how.options())

    private val open = ArrayList<AutoCloseable>()
    private val model: CompiledModel
    private val inputs: List<TensorBuffer>
    private val outputs: List<TensorBuffer>

    init {
        try {
            model = CompiledModel.create(file.path, options).also { open += it }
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

    /** 前半と後半にかかった時間 */
    @Volatile var split = ""
        private set

    fun detect(frame: Frame): List<Detection> {
        DFine.toInput(frame, input)
        val out = compute { e -> e.run(input).also { split = "（前半${e.firstMs}+後半${e.secondMs}）" } }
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
        var firstMs = 0L
            private set
        var secondMs = 0L
            private set

        /** 枠の後ろに、種類ごとの点数をつなげて返す */
        fun run(input: FloatArray): FloatArray {
            val t0 = SystemClock.elapsedRealtime()
            maps = first.run(input)
            val t1 = SystemClock.elapsedRealtime()
            firstMs = t1 - t0
            // 大きさで、どの入力に入れるかを決める
            val b = second.run(*DFine.MAPS.map { maps.sized(it) }.toTypedArray())
            secondMs = SystemClock.elapsedRealtime() - t1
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

/** 写真と枠から、物の輪郭を取る。1つに少し時間がかかるので、映像には使わず、残した写真に1回だけ使う。枠と映像の邪魔をしないように CPU の一部で動かす */
class Outliner(private val models: Models, private val memo: Memo) {
    private var model: Model? = null
    private val input = FloatArray(3 * SIZE * SIZE)

    /** [box] は写真の中の枠。返すのは写真に対する割合の x, y の並び。はっきりしないときは null */
    fun trace(photo: Bitmap, box: Box): FloatArray? {
        val first = model == null
        if (first) {
            // 初めての計算でアプリごと落ちたことが2回続いたら、この版では使わない
            val times = memo.get(TRYING) ?: 0
            check(times < 2) { "準備中に2回続けてアプリが終わったので使わない" }
            memo.set(TRYING, times + 1)
        }
        val t0 = SystemClock.elapsedRealtime()
        val m = model ?: Model(models.file(Models.TRACE), CompiledModel.Options(Accelerator.CPU).apply { cpuOptions = CompiledModel.CpuOptions(numThreads = 2) }).also { model = it }
        val k = SIZE / max(photo.width, photo.height).toFloat()
        val w = (photo.width * k).roundToInt().coerceIn(1, SIZE); val h = (photo.height * k).roundToInt().coerceIn(1, SIZE)
        val small = photo.scale(w, h)
        val px = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
        for (y in 0 until SIZE) for (x in 0 until SIZE) {
            val to = 3 * (y * SIZE + x)
            if (x < w && y < h) { val c = px[y * w + x]; input[to] = Color.red(c).toFloat(); input[to + 1] = Color.green(c).toFloat(); input[to + 2] = Color.blue(c).toFloat() }
            else MEAN.copyInto(input, to)
        }
        val out = m.run(input, floatArrayOf(box.left * w, box.top * h, box.right * w, box.bottom * h))
        if (first) {
            memo.set(TRYING, null)
            Report.add("輪郭: CPU で動いた。1つ ${SystemClock.elapsedRealtime() - t0} ミリ秒（初回）")
        }
        if (out.sized(1)[0] < SURE) return null
        return outlineOf(out.sized(SIDE * SIDE), SIDE, w * SIDE / SIZE.toFloat(), h * SIDE / SIZE.toFloat())
    }

    companion object {
        private const val TRYING = "輪郭.trying"
        const val SIZE = 512
        const val SIDE = 128
        /** 公開写真 90 枚で、これより上なら 9 割が正解とよく重なった（docs/design.md） */
        const val SURE = 0.88f
        /** 写真の無い所は、この色で埋めて学習されている */
        val MEAN = floatArrayOf(123.675f, 116.28f, 103.53f)
    }
}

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
