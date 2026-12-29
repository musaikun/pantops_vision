package app.pantops.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import android.util.Log
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.core.graphics.scale
import com.google.ar.core.Anchor
import com.google.ar.core.Camera
import com.google.ar.core.Coordinates2d
import com.google.ar.core.DepthPoint
import com.google.ar.core.Frame as ArFrame
import com.google.ar.core.Plane
import com.google.ar.core.Point
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingFailureReason
import com.google.ar.core.TrackingState
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.SessionPausedException
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** 1コマの様子。[lost] は、位置の基準を失って続けられないとき */
data class CountState(
    val items: List<Shown>, val totals: List<Pair<String, Int>>, val unknown: Int,
    val tracking: Boolean, val reason: TrackingFailureReason, val lost: Boolean, val map: MapState?,
)

/**
 * ARCore の映像を認識に渡し、見つけた物の位置を測って棚の地図に入れる。
 * 認識の結果は必ずこのコマの上で受け取るので（[Vision] を GL のスレッドで動かす）、枠と空間の位置がずれない。
 * [shelf] は GL のスレッドだけが触る
 */
class CountRenderer(
    private val rotation: () -> Int, private val vision: () -> Vision, private val outliner: Outliner, private val canTrace: () -> Boolean, private val names: () -> List<String>, private val onState: (CountState) -> Unit,
) : GLSurfaceView.Renderer {
    @Volatile var session: Session? = null
    val shelf = Shelf()
    private val parts = Parts(shelf)
    /** 裏側の地図も渡すか */
    @Volatile var withMap = true
    /** 模型を大きく開いている間は、映像の代わりに風景を描く */
    @Volatile var cloudView: CloudView? = null
    private var cloud: Cloud? = null
    private var things = emptyList<Thing>()
    private var surfaces = emptyList<Surface>()
    private var mappedMs = 0L
    private var covered = emptySet<Int>()
    private val mapper = Mapper()
    private var depthMs = 0L
    private var hasDepth: Boolean? = null
    private val tracer = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    @Volatile private var tracing = false
    private var tracedMs = 0L
    @Volatile private var traceBroken = false
    private val reader = Reader()
    private var readBroken = false   // tracer だけが触る
    private var path = emptyList<Vec3>()
    private var floor: Float? = null

    private var background: CameraBackground? = null
    private var width = 1
    private var height = 1
    private var anchor: Anchor? = null
    private var lastTimestamp = 0L
    private var items = listOf<Shown>()
    private var turn = 0
    private var lastPose: Pose? = null
    private var distance = 1.5f   // 最近測った物までの距離
    private val measured = HashMap<Int, Int>()   // 追っている物 → 何回目に見つけた時まで測ったか
    private var checked = 0
    private var tidied = 0
    private var lastFound = emptyMap<Int, Int>()
    private var missing = emptyList<Pair<Int, Box>>()   // 画面の中にあるはずなのに、今は見つかっていない物
    private var costMs = 0L
    private var skipped = false
    private var pixels = ByteArray(0)
    @Volatile private var later = ByteArray(0)   // 裏で変換した映像。認識のスレッドだけが触る
    private val shots = Shots()
    private var raw: Shots.Shot? = null   // このコマの元の映像。切り抜きにも使う
    private val photographer = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    @Volatile private var photographing = false
    private val photos = ConcurrentLinkedQueue<Pair<Spot, Photo>>()
    private var photographed = false

    /** 認識の結果。GL のスレッドで呼ばれる */
    fun onItems(items: List<Shown>) { this.items = items }

    /** 最初から数え直す。基準も置き直す。GL のスレッドで呼ぶ */
    fun startOver() { anchor?.detach(); clear() }

    /** AR を閉じる前に呼ぶ（基準は AR と一緒に消える）。描画が止まっている間だけ、画面のスレッドから呼べる */
    fun clear() { anchor = null; shelf.clear(); parts.clear(); things = emptyList(); surfaces = emptyList(); mappedMs = 0L; mapper.clear(); path = emptyList(); floor = null; measured.clear(); lastPose = null }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        background = CameraBackground()
        cloud = null
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w; height = h
        GLES20.glViewport(0, 0, w, h)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val s = session ?: return
        val bg = background ?: return
        try {
            s.setCameraTextureName(bg.textureId)
            s.setDisplayGeometry(rotation(), width, height)
            val frame = s.update()
            val c = cloudView
            if (c == null) bg.draw(frame) else (cloud ?: Cloud().also { cloud = it }).draw(c, width, height)
            if (frame.timestamp == lastTimestamp) return
            lastTimestamp = frame.timestamp
            // 遅い端末では1コマおきに見る。映像がかくつかないように
            if (costMs > SLOW_MS && !skipped) { skipped = true; return }
            skipped = false
            val t0 = SystemClock.elapsedRealtime()
            val seen = look(frame)
            if (seen) step(s, frame)
            costMs = SystemClock.elapsedRealtime() - t0
        } catch (_: SessionPausedException) {
            // 画面を閉じる途中
        } catch (e: CameraNotAvailableException) {
            Log.w("Vision", "カメラが使えない", e)
        }
    }

    private fun look(frame: ArFrame): Boolean {
        raw?.done()
        raw = null
        val v = vision(); val camera = frame.camera
        // カメラの動きが AR で分かるコマは、認識に使うときだけ映像を写し取り、変換は裏でする
        if (lastPose != null && camera.trackingState == TrackingState.TRACKING && !v.wantsPick) {
            if (!v.wantsImage()) { v.onFrame(null, motion(camera)); return true }
            val shot = (grab(frame) ?: return false).keep()
            var used = false
            v.onFrame(null, motion(camera)) {
                used = true
                val sent = lastPose
                Vision.Later({ sent?.let { from -> lastPose?.let { motion(camera, from, it) } } }, depths(frame)) { try { upright(shot.yuv, shot.corners, later, LOOK_SHORT).also { later = it.px } } finally { shot.done() } }
            }
            if (!used) shot.done()
            return true
        }
        val shot = grab(frame) ?: return false
        val f = upright(shot.yuv, shot.corners, pixels, LOOK_SHORT)
        pixels = f.px
        v.onFrame(f, motion(camera))
        return true
    }

    /** このコマの元の映像。取れなければ null */
    private fun grab(frame: ArFrame): Shots.Shot? {
        raw?.let { return it }
        val shot = (cameraImage(frame) ?: return null).use(shots::take)
        frame.transformCoordinates2d(Coordinates2d.VIEW_NORMALIZED, floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f), Coordinates2d.IMAGE_PIXELS, shot.corners)
        return shot.also { raw = it }
    }

    /** 前に認識へ渡したコマからの、カメラの動き */
    private fun motion(camera: Camera): Motion? {
        val now = if (camera.trackingState == TrackingState.TRACKING) camera.displayOrientedPose else null
        val old = lastPose
        lastPose = now
        if (now == null || old == null) return null
        return motion(camera, old, now)
    }

    /** このコマの、枠の真ん中あたりにある物までの奥行き */
    private fun depths(frame: ArFrame): (Box) -> Float? {
        if (hasDepth != true) return { null }
        return DepthGrid.of(frame) ?: { null }
    }

    private fun motion(camera: Camera, old: Pose, now: Pose): Motion {
        val turn = FloatArray(16); val proj = FloatArray(16)
        now.inverse().compose(old).toMatrix(turn, 0)
        camera.getProjectionMatrix(proj, 0, 0.05f, 20f)
        return CameraMotion(turn, proj, distance)
    }

    private fun step(s: Session, frame: ArFrame) {
        val camera = frame.camera
        val tracking = camera.trackingState == TrackingState.TRACKING
        val now = items
        shelf.visible(now.mapTo(HashSet()) { it.id })
        photographed = false
        collect()
        // 間取りは、物を数える前から測り始める
        if (tracking && withMap && anchor == null) anchor = s.createAnchor(Pose.makeTranslation(camera.pose.translation))
        measured.keys.retainAll(now.mapTo(HashSet()) { it.id })
        // 認識で実際に見つけた物だけを、1回につき1度測る。追っているだけの枠は、物からずれているかもしれない
        val fresh = now.filter { it.found > 0 && it.found != measured[it.id] }
        if (tracking && fresh.isNotEmpty()) {
            // 一度に測ると重いので、順番に少しずつ
            repeat(min(PER_FRAME, fresh.size)) { measure(s, frame, camera, fresh[turn++ % fresh.size]) }
        }
        if (vision().rounds != tidied) { tidied = vision().rounds; tidy(now) }
        trace(now)
        val a = anchor
        val placed = if (tracking && a?.trackingState == TrackingState.TRACKING) remembered(camera, a, now) else emptyList()
        missing = placed.filter { val b = it.box; b.left > 0.05f && b.top > 0.05f && b.right < 0.95f && b.bottom < 0.95f }.map { -it.id to it.box }
        shelf.missing = missing.mapTo(HashSet()) { it.first }
        if (tracking) check(frame, camera, placed, now)
        onState(CountState(single(now).map(::label) + placed, shelf.totals(), shelf.unknown, tracking,
            camera.trackingFailureReason, a?.trackingState == TrackingState.STOPPED, if (withMap && tracking && a?.trackingState == TrackingState.TRACKING) map(s, frame, camera, a, now) else null))
    }

    /** 認識が1回終わるたびに、重なって数えた物をまとめる */
    private fun tidy(now: List<Shown>) {
        val seen = now.filter { it.found > 0 }.mapNotNull { i -> shelf.spotOf(i.id)?.let { i.box to it } }
        for (i in seen.indices) for (j in 0 until i) if (seen[i].first.iou(seen[j].first) < 0.3f) shelf.apart(seen[i].second, seen[j].second)
        parts.unbundle(now.map { it.id to it.box })
        shelf.tidy()
        // 拡大して一部だけを見た回は、その範囲だけで比べる
        val view = vision().roundView
        val fresh = now.filter { it.found > 0 && it.found != lastFound[it.id] }.mapNotNullTo(HashSet()) { shelf.spotOf(it.id)?.id }
        lastFound = now.associate { it.id to it.found }
        shelf.round(fresh, missing.filter { (_, b) -> b.top >= view.top && b.bottom <= view.bottom && b.left >= view.left && b.right <= view.right }.mapTo(HashSet()) { it.first })
        parts.round(now.mapNotNull { i -> shelf.spotOf(i.id)?.let { it to i.box } }.distinctBy { it.first.id } + missing.mapNotNull { (id, b) -> shelf.spot(id)?.let { it to b } }, fresh)
    }

    /** 1つの物に付いた枠が2つあれば、よく見えている方だけを出す */
    private fun single(now: List<Shown>): List<Shown> {
        val best = now.filter { !shelf.hushed(it.id) }.sortedByDescending { it.found }.distinctBy { shelf.spotOf(it.id)?.id ?: -it.id }.mapTo(HashSet()) { it.id }
        return now.filter { it.id in best }
    }

    private fun label(i: Shown): Shown {
        val spot = shelf.spotOf(i.id) ?: return i.copy(state = State.MEASURING)
        return i.copy(name = spot.label, state = if (spot.ignored) State.IGNORED else State.COUNTED, outline = spot.photo?.outline)
    }

    private fun measure(s: Session, frame: ArFrame, camera: Camera, item: Shown) {
        val b = item.box
        // 画面の端で切れた物は、真ん中がずれるので測らない
        if (b.left < EDGE || b.top < EDGE || b.right > 1 - EDGE || b.bottom > 1 - EDGE) return
        val hits = frame.hitTest((b.left + b.right) / 2 * width, (b.top + b.bottom) / 2 * height)
        // 面は使わない。物の後ろの壁や棚板を拾う
        val hit = hits.firstOrNull { it.trackable is DepthPoint } ?: hits.firstOrNull { it.trackable is Point } ?: return
        val at = hit.hitPose.translation
        val depth = -camera.pose.inverse().transformPoint(at)[2]
        if (depth !in 0.1f..MAX_DISTANCE) return
        val proj = FloatArray(16)
        camera.getProjectionMatrix(proj, 0, 0.05f, 20f)
        val w = 2 * (b.right - b.left) * depth / abs(proj[0]); val h = 2 * (b.bottom - b.top) * depth / abs(proj[5])
        val size = min(w, h)
        if (size !in 0.015f..1f) return
        val eye = camera.pose.translation
        val d = hit.distance
        val ray = FloatArray(3) { (at[it] - eye[it]) / d }
        // 測れるのは手前の表面。見る向きで変わらないように、物の中心まで奥へ入れる
        val center = FloatArray(3) { at[it] + ray[it] * inset(size) }
        val a = anchor ?: s.createAnchor(Pose.makeTranslation(at)).also { anchor = it }
        if (a.trackingState != TrackingState.TRACKING) return
        measured[item.id] = item.found
        distance += (depth - distance) * 0.2f
        val toShelf = a.pose.inverse()
        shelf.add(Sighting(item.id, vec(toShelf.transformPoint(center)), vec(toShelf.rotateVector(ray)), w, h, item.name, vision().lookOf(item.id), d))
        shelf.spotOf(item.id)?.let { photograph(frame, it, b, level(vec(toShelf.rotateVector(ray)))) }
    }

    /** ラベルの文字を読む。品目の一覧と照らして1つに決まれば、名前を推す */
    private fun read(spot: Spot, full: Bitmap) {
        try {
            val text = reader.read(full)
            // 写真を取り直して読みにくくなったら、前に読めた文字を残す
            if (bare(text).length <= bare(spot.read.orEmpty()).length) return
            spot.read = text
            if (!spot.asked) nameFromText(text, names())?.let { spot.guess = it }
        } catch (e: Exception) {
            Log.w("Vision", "文字を読めない", e)
            Report.add("文字: ${e.javaClass.simpleName} ${e.message}")
            readBroken = true
        }
    }

    /** 認識が1回終わるたびに、見えるはずなのに見つからなかった物を確かめる */
    private fun check(frame: ArFrame, camera: Camera, placed: List<Shown>, now: List<Shown>) {
        val rounds = vision().rounds
        if (rounds == checked) return
        checked = rounds
        if (vision().roundView != Sweep.FULL) return
        for (i in placed) {
            val b = i.box; val spot = shelf.spot(-i.id) ?: continue
            // 今見つかっている大きな物の中に収まっている物は、その一部を囲んだだけかもしれない
            val part = now.any { it.found > 0 && it.box.area < 4 * b.area && b.area < it.box.area && it.box.shared(b) > 0.7f * b.area }
            if (b.left < 0.05f || b.top < 0.05f || b.right > 0.95f || b.bottom > 0.95f || min(b.right - b.left, b.bottom - b.top) < if (part) BIG / 2 else BIG) continue
            // 手前に別の物があって隠れているだけかもしれない。奥まで見通せた時だけ数える
            val hit = frame.hitTest((b.left + b.right) / 2 * width, (b.top + b.bottom) / 2 * height).firstOrNull { it.trackable is DepthPoint } ?: continue
            val at = anchor?.pose?.transformPoint(floatArrayOf(spot.at.x, spot.at.y, spot.at.z)) ?: return
            val eye = camera.pose.translation
            if (hit.distance > vec(at).distanceTo(vec(eye)) - max(0.1f, spot.size)) if (part) shelf.absentPart(spot) else shelf.absent(spot)
        }
    }

    /** 前よりきれいに写っていたら、写真を入れ替える。重いので1コマに1つだけ */
    private fun photograph(frame: ArFrame, spot: Spot, box: Box, facing: Vec3) {
        val now = SystemClock.elapsedRealtime()
        if (photographed || photographing || spot.ignored || now - spot.photoTriedMs < PHOTO_EVERY_MS) return
        val img = grab(frame) ?: return
        photographed = true
        photographing = true
        spot.photoTriedMs = now
        img.keep()
        // 前の写真が物の一部しか写していなければ、写りの良さに関わらず取り直す
        val shape = (box.right - box.left) * width / ((box.bottom - box.top) * height)
        val better = spot.photo.let { it == null || !alike(it.aspect, shape) && alike(spot.width / spot.height, shape) && !alike(spot.width / spot.height, it.aspect) }
        val old = if (better) 0f else spot.photo!!.quality
        photographer.execute {
            try {
                val f = upright(img.yuv, cornersOf(box, img.corners, ROOM), ByteArray(0), PHOTO_SHORT)
                val q = quality(f)
                if (q < old * 1.15f) return@execute
                val full = createBitmap(f.width, f.height)
                full.copyPixelsFromBuffer(ByteBuffer.wrap(f.px))
                val inner = boxInside(box, ROOM)
                val near = around(full, inner)
                val k = min(1f, THUMB / max(near.width, near.height))
                val thumb = near.scale(max(1, (near.width * k).toInt()), max(1, (near.height * k).toInt()))
                val jpeg = ByteArrayOutputStream().also { full.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
                photos += spot to Photo(jpeg, thumb, f.width, f.height, q, facing, thumb.scale(1, 1)[0, 0], inner)
            } catch (e: RuntimeException) {
                Log.w("Vision", "写真を残せない", e)
            } finally {
                img.done()
                photographing = false
            }
        }
    }

    /** 裏で作った写真を受け取る */
    private fun collect() {
        while (true) { val (spot, p) = photos.poll() ?: return; val old = spot.photo?.takeIf { alike(it.aspect, p.aspect) }; spot.photo = p.apply {
            outline = old?.outline; cut = old?.cut; tracedQuality = old?.tracedQuality ?: 0f
            // 輪郭と文字は重い。ずっときれいに写った時だけやり直す
            traced = outline != null && quality < tracedQuality * 1.6f
        } }
    }

    /** 形（横÷縦）がほぼ同じか */
    private fun alike(a: Float, b: Float) = a / b in 0.75f..1.33f

    /** 残した写真から、1つずつ輪郭を取り、文字を読む。今写っている物を先に */
    private fun trace(now: List<Shown>) {
        if (tracing || !canTrace()) return
        val t = SystemClock.elapsedRealtime()
        if (vision().hot && t - tracedMs < HOT_TRACE_MS) return
        val spot = (now.asSequence().mapNotNull { shelf.spotOf(it.id) } + shelf.spots.asSequence()).firstOrNull { it.photo?.traced == false && !it.ignored } ?: return
        val photo = spot.photo!!
        photo.traced = true
        photo.tracedQuality = photo.quality
        tracedMs = t
        tracing = true
        tracer.execute {
            try {
                val full = BitmapFactory.decodeByteArray(photo.jpeg, 0, photo.jpeg.size)
                // 隣の物の文字を読まないように、物のまわりだけにする
                if (!readBroken) read(spot, around(full, photo.box))
                val line = if (traceBroken) null else outliner.trace(full, photo.box)
                if (line != null) {
                    val b = photo.box
                    val inBox = FloatArray(line.size) { if (it % 2 == 0) (line[it] - b.left) / (b.right - b.left) else (line[it] - b.top) / (b.bottom - b.top) }
                    // 枠のほんの一部しか無ければ、ラベルなど別の物を取っている
                    if (areaOf(inBox) > 0.35f && raggedness(line, full.width.toFloat(), full.height.toFloat()) < RAGGED) { photo.cut = cutOut(full, b, inBox, THUMB); photo.outline = inBox }
                }
            } catch (e: Exception) {
                Log.w("Vision", "輪郭を取れない", e)
                Report.add("輪郭: ${e.javaClass.simpleName} ${e.message}")
                traceBroken = true
            } finally {
                tracing = false
            }
        }
    }

    /** 数えたけれど、今は認識が途切れている物。その場所に、覚えた大きさの枠を出す */
    private fun remembered(camera: Camera, a: Anchor, now: List<Shown>): List<Shown> {
        val drawn = now.mapNotNullTo(HashSet()) { shelf.spotOf(it.id)?.id }
        val view = FloatArray(16); val proj = FloatArray(16); val vp = FloatArray(16); val clip = FloatArray(4)
        camera.getViewMatrix(view, 0)
        camera.getProjectionMatrix(proj, 0, 0.05f, 20f)
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        return shelf.spots.filter { it.id !in drawn }.mapNotNull { spot ->
            val w = a.pose.transformPoint(floatArrayOf(spot.at.x, spot.at.y, spot.at.z))
            Matrix.multiplyMV(clip, 0, vp, 0, floatArrayOf(w[0], w[1], w[2], 1f), 0)
            if (clip[3] !in 0.1f..MAX_DISTANCE) return@mapNotNull null
            val x = (clip[0] / clip[3] + 1) / 2; val y = (1 - clip[1] / clip[3]) / 2
            // 大きさは手前の表面で測ったので、その距離で画面の大きさへ戻す
            val near = max(0.1f, clip[3] - inset(spot.size))
            val hw = spot.width * abs(proj[0]) / near / 4; val hh = spot.height * abs(proj[5]) / near / 4
            if (x + hw < 0 || x - hw > 1 || y + hh < 0 || y - hh > 1) return@mapNotNull null
            Shown(-spot.id, spot.label, Box(x - hw, y - hh, x + hw, y + hh), if (spot.ignored) State.IGNORED else State.REMEMBERED, spot.photo?.outline)
        }
    }

    private fun inset(size: Float) = min(size / 2, 0.05f)

    /** 物・水平な面・スマホの位置。測れたものだけを渡す */
    private fun map(s: Session, frame: ArFrame, camera: Camera, a: Anchor, now: List<Shown>): MapState {
        val toShelf = a.pose.inverse()
        val eye = vec(toShelf.transformPoint(camera.pose.translation))
        val forward = vec(toShelf.rotateVector(camera.pose.zAxis.let { z -> floatArrayOf(-z[0], -z[1], -z[2]) }))
        mapper.follow(eye, forward, frame.timestamp)
        if (path.lastOrNull().let { it == null || it.distanceTo(eye) > STEP } && path.size < MAX_STEPS) path = path + eye
        val t = SystemClock.elapsedRealtime()
        // 熱いときは、風景と間取りをゆっくり測る
        if (t - depthMs > DEPTH_EVERY_MS * (if (vision().hot) 4 else 1) && (hasDepth ?: s.hasDepth.also { hasDepth = it })) { depthMs = t; mapper.scan(frame, camera, toShelf, eye, t, cloudView != null) { grab(frame)?.keep() } }
        val plan = mapper.plan
        if (t - mappedMs > MAP_EVERY_MS) {
            mappedMs = t
            things = evened(shelf.spots.map {
                Thing(it.id, it.at, it.width, it.height, it.photo?.facing ?: it.facing, it.label, it.ignored, it.photo?.let { p -> p.cut ?: p.thumb }, it.photo?.tint ?: 0, it.photo?.outline)
            })
            covered = things.filter { mapper.covers(it.at, it.facing) }.mapTo(HashSet()) { it.id }
            val flat = s.getAllTrackables(Plane::class.java).filter { it.trackingState == TrackingState.TRACKING && it.subsumedBy == null && it.type == Plane.Type.HORIZONTAL_UPWARD_FACING }
                .map { p ->
                    val out = toShelf.compose(p.centerPose); val xz = p.polygon
                    Surface(out.ty(), List(xz.remaining() / 2) { vec(out.transformPoint(floatArrayOf(xz.get(2 * it), 0f, xz.get(2 * it + 1)))) })
                }.filter { it.edge.size >= 3 }
            // 床は、一番低い面。机を床と間違えないように、構えた高さから1m以上低い所だけ
            val hand = path.maxOf { it.y }
            floor = listOf(flat.minOfOrNull { it.y }, plan.floor).firstOrNull { it != null && hand - it in 1f..2.2f }
            // 小さな切れ端は、並んで見えるだけなので出さない
            surfaces = flat.filter { f -> areaOf(f.edge) > 0.12f && floor.let { it == null || f.y - it > 0.2f } }.map(::squared)
        }
        return MapState(things, surfaces, plan.walls, plan.open, floor, now.mapNotNullTo(HashSet()) { shelf.spotOf(it.id)?.id }, path, eye, forward, mapper.scenery, mapper.sight, mapper.real, covered)
    }

    /** 触れた物の場所。認識が続いている物は追跡の番号、途切れた物は負の番号で来る */
    fun spotFor(item: Shown): Spot? = if (item.id < 0) shelf.spot(-item.id) else shelf.spotOf(item.id)

    private fun vec(p: FloatArray) = Vec3(p[0], p[1], p[2])

    private companion object {
        const val PER_FRAME = 8
        const val EDGE = 0.01f
        /** これより大きく写っていれば、認識でほぼ見つかる（docs/design.md） */
        const val BIG = 1 / 8f
        const val MAX_DISTANCE = 3f
        const val SLOW_MS = 25L
        const val LOOK_SHORT = 720
        const val PHOTO_SHORT = 720
        /** 写真に入れる、枠のまわり。狭いと、枠が少しずれただけで輪郭が切れる（docs/design.md） */
        const val ROOM = 0.2f
        const val PHOTO_EVERY_MS = 400L
        /** 熱いときに、輪郭を取る間隔 */
        const val HOT_TRACE_MS = 2000L
        /** これよりがたついた輪郭は、手前の物に切られたか、隣の物と混ざっている。使わずに四角で囲む（docs/design.md） */
        const val RAGGED = 1.3f
        const val THUMB = 160f
        const val STEP = 0.15f
        const val MAX_STEPS = 2000
        const val MAP_EVERY_MS = 700L
        /** 認識と同じスレッドの時間を使うので、控えめに */
        const val DEPTH_EVERY_MS = 300L
    }
}
