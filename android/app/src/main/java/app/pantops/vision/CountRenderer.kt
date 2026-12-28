package app.pantops.vision

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.Image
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
import com.google.ar.core.exceptions.NotYetAvailableException
import com.google.ar.core.exceptions.ResourceExhaustedException
import com.google.ar.core.exceptions.DeadlineExceededException
import com.google.ar.core.exceptions.SessionPausedException
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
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
    /** 裏側の地図も渡すか */
    @Volatile var withMap = true
    /** 模型を大きく開いている間は、映像の代わりに風景を描く */
    @Volatile var cloudView: CloudView? = null
    private var cloud: Cloud? = null
    private var sight: Sight? = null
    private var things = emptyList<Thing>()
    private var surfaces = emptyList<Surface>()
    private var mappedMs = 0L
    private val room = RoomGrid()
    private val scene = Scene()
    private var scenery = Scenery.EMPTY
    private var sceneMs = 0L
    private var depthMs = 0L
    private var hasDepth: Boolean? = null
    @Volatile private var plan = EMPTY
    @Volatile private var planned = 0   // 数え直す前に始めた計算を捨てるため
    private val planner = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }
    @Volatile private var planning = false
    private var plannedMs = 0L
    private val tracer = Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    @Volatile private var tracing = false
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
    private var costMs = 0L
    private var skipped = false
    private var pixels = ByteArray(0)
    private var y = ByteArray(0)
    private var u = ByteArray(0)
    private var v = ByteArray(0)
    private val corners = FloatArray(6)
    private var raw: Yuv? = null   // このコマの元の映像。切り抜きに使う
    private var photographed = false

    /** 認識の結果。GL のスレッドで呼ばれる */
    fun onItems(items: List<Shown>) { this.items = items }

    /** 最初から数え直す。基準も置き直す。GL のスレッドで呼ぶ */
    fun startOver() { anchor?.detach(); clear() }

    /** AR を閉じる前に呼ぶ（基準は AR と一緒に消える）。描画が止まっている間だけ、画面のスレッドから呼べる */
    fun clear() { anchor = null; shelf.clear(); things = emptyList(); surfaces = emptyList(); mappedMs = 0L; plannedMs = 0L; room.clear(); scene.clear(); scenery = Scenery.EMPTY; sight = null; plan = EMPTY; planned++; path = emptyList(); floor = null; measured.clear(); lastPose = null }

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
        raw = null
        // カメラの動きが AR で分かるコマは、認識に使うときだけ映像を変換する
        val follows = lastPose != null && frame.camera.trackingState == TrackingState.TRACKING
        if (follows && !vision().wantsImage()) { vision().onFrame(null, motion(frame.camera)); return true }
        val f = upright(grab(frame) ?: return false, corners, pixels, LOOK_SHORT)
        pixels = f.px
        vision().onFrame(f, motion(frame.camera))
        return true
    }

    /** このコマの元の映像。[corners] も合わせる。取れなければ null */
    private fun grab(frame: ArFrame): Yuv? {
        raw?.let { return it }
        val image = cameraImage(frame) ?: return null
        frame.transformCoordinates2d(Coordinates2d.VIEW_NORMALIZED, floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f), Coordinates2d.IMAGE_PIXELS, corners)
        return image.use(::read).also { raw = it }
    }

    private fun cameraImage(frame: ArFrame): Image? = try {
        frame.acquireCameraImage()
    } catch (_: NotYetAvailableException) { null
    } catch (_: ResourceExhaustedException) { null
    } catch (_: DeadlineExceededException) { null }

    /** 前に認識へ渡したコマからの、カメラの動き */
    private fun motion(camera: Camera): Motion? {
        val now = if (camera.trackingState == TrackingState.TRACKING) camera.displayOrientedPose else null
        val old = lastPose
        lastPose = now
        if (now == null || old == null) return null
        val turn = FloatArray(16); val proj = FloatArray(16)
        now.inverse().compose(old).toMatrix(turn, 0)
        camera.getProjectionMatrix(proj, 0, 0.05f, 20f)
        return CameraMotion(turn, proj, distance)
    }

    private fun read(image: Image): Yuv {
        val (py, pu, pv) = image.planes
        fun copy(p: Image.Plane, old: ByteArray): ByteArray {
            val n = p.buffer.remaining()
            return (if (old.size == n) old else ByteArray(n)).also { p.buffer.get(it) }
        }
        y = copy(py, y); u = copy(pu, u); v = copy(pv, v)
        return Yuv(image.width, image.height, y, u, v, py.rowStride, pu.rowStride, pu.pixelStride)
    }

    private fun step(s: Session, frame: ArFrame) {
        val camera = frame.camera
        val tracking = camera.trackingState == TrackingState.TRACKING
        val now = items
        shelf.visible(now.mapTo(HashSet()) { it.id })
        photographed = false
        // 間取りは、物を数える前から測り始める
        if (tracking && withMap && anchor == null) anchor = s.createAnchor(Pose.makeTranslation(camera.pose.translation))
        measured.keys.retainAll(now.mapTo(HashSet()) { it.id })
        // 認識で実際に見つけた物だけを、1回につき1度測る。追っているだけの枠は、物からずれているかもしれない
        val fresh = now.filter { it.found > 0 && it.found != measured[it.id] }
        if (tracking && fresh.isNotEmpty()) {
            // 一度に測ると重いので、順番に少しずつ
            repeat(min(PER_FRAME, fresh.size)) { measure(s, frame, camera, fresh[turn++ % fresh.size]) }
        }
        trace(now)
        val a = anchor
        val placed = if (tracking && a?.trackingState == TrackingState.TRACKING) remembered(camera, a, now) else emptyList()
        if (tracking) check(frame, camera, placed)
        onState(CountState(now.map(::label) + placed, shelf.totals(), shelf.unknown, tracking,
            camera.trackingFailureReason, a?.trackingState == TrackingState.STOPPED, if (withMap && tracking && a?.trackingState == TrackingState.TRACKING) map(s, frame, camera, a, now) else null))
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
        shelf.add(Sighting(item.id, vec(toShelf.transformPoint(center)), vec(toShelf.rotateVector(ray)), w, h, item.name, vision().lookOf(item.id)))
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
    private fun check(frame: ArFrame, camera: Camera, placed: List<Shown>) {
        val rounds = vision().rounds
        if (rounds == checked) return
        checked = rounds
        if (vision().roundView != Sweep.FULL) return
        for (i in placed) {
            val b = i.box; val spot = shelf.spot(-i.id) ?: continue
            if (b.left < 0.05f || b.top < 0.05f || b.right > 0.95f || b.bottom > 0.95f || min(b.right - b.left, b.bottom - b.top) < BIG) continue
            // 手前に別の物があって隠れているだけかもしれない。奥まで見通せた時だけ数える
            val hit = frame.hitTest((b.left + b.right) / 2 * width, (b.top + b.bottom) / 2 * height).firstOrNull { it.trackable is DepthPoint } ?: continue
            val at = anchor?.pose?.transformPoint(floatArrayOf(spot.at.x, spot.at.y, spot.at.z)) ?: return
            val eye = camera.pose.translation
            if (hit.distance > vec(at).distanceTo(vec(eye)) - max(0.1f, spot.size)) shelf.absent(spot)
        }
    }

    /** 前よりきれいに写っていたら、写真を入れ替える。重いので1コマに1つだけ */
    private fun photograph(frame: ArFrame, spot: Spot, box: Box, facing: Vec3) {
        val now = SystemClock.elapsedRealtime()
        if (photographed || spot.ignored || now - spot.photoTriedMs < PHOTO_EVERY_MS) return
        val img = grab(frame) ?: return
        photographed = true
        spot.photoTriedMs = now
        val f = upright(img, cornersOf(box, corners), ByteArray(0), PHOTO_SHORT)
        val q = quality(f)
        if (q < (spot.photo?.quality ?: 0f) * 1.15f) return
        val full = createBitmap(f.width, f.height)
        full.copyPixelsFromBuffer(ByteBuffer.wrap(f.px))
        val k = min(1f, THUMB / max(f.width, f.height))
        val thumb = full.scale(max(1, (f.width * k).toInt()), max(1, (f.height * k).toInt()))
        val jpeg = ByteArrayOutputStream().also { full.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
        val old = spot.photo
        spot.photo = Photo(jpeg, thumb, f.width, f.height, q, facing, thumb.scale(1, 1)[0, 0], boxInside(box)).apply { outline = old?.outline; cut = old?.cut }
    }

    /** 残した写真から、1つずつ輪郭を取り、文字を読む。今写っている物を先に */
    private fun trace(now: List<Shown>) {
        if (tracing || !canTrace()) return
        val spot = (now.asSequence().mapNotNull { shelf.spotOf(it.id) } + shelf.spots.asSequence()).firstOrNull { it.photo?.traced == false && !it.ignored } ?: return
        val photo = spot.photo!!
        photo.traced = true
        tracing = true
        tracer.execute {
            try {
                val full = BitmapFactory.decodeByteArray(photo.jpeg, 0, photo.jpeg.size)
                if (!readBroken) read(spot, full)
                val line = if (traceBroken) null else outliner.trace(full, photo.box)
                if (line != null) {
                    val b = photo.box
                    val inBox = FloatArray(line.size) { if (it % 2 == 0) (line[it] - b.left) / (b.right - b.left) else (line[it] - b.top) / (b.bottom - b.top) }
                    // 枠のほんの一部しか無ければ、ラベルなど別の物を取っている
                    if (areaOf(inBox) > 0.35f) { photo.cut = cutOut(full, b, inBox, THUMB); photo.outline = inBox }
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
        if (path.lastOrNull().let { it == null || it.distanceTo(eye) > STEP } && path.size < MAX_STEPS) path = path + eye
        val t = SystemClock.elapsedRealtime()
        // 熱いときは、風景と間取りをゆっくり測る
        if (t - depthMs > DEPTH_EVERY_MS * (if (vision().hot) 4 else 1) && (hasDepth ?: s.hasDepth.also { hasDepth = it })) { depthMs = t; scan(frame, camera, toShelf, eye) }
        if (t - mappedMs > MAP_EVERY_MS) {
            mappedMs = t
            things = evened(shelf.spots.map {
                Thing(it.id, it.at, it.width, it.height, it.photo?.facing ?: it.facing, it.label, it.ignored, it.photo?.let { p -> p.cut ?: p.thumb }, it.photo?.tint ?: 0, it.photo?.outline)
            })
            val flat = s.getAllTrackables(Plane::class.java).filter { it.trackingState == TrackingState.TRACKING && it.subsumedBy == null && it.type == Plane.Type.HORIZONTAL_UPWARD_FACING }
                .map { p ->
                    val out = toShelf.compose(p.centerPose); val xz = p.polygon
                    Surface(out.ty(), List(xz.remaining() / 2) { vec(out.transformPoint(floatArrayOf(xz.get(2 * it), 0f, xz.get(2 * it + 1)))) })
                }.filter { it.edge.size >= 3 }
            if (!planning && t - plannedMs > PLAN_EVERY_MS) {
                planning = true; plannedMs = t
                val columns = room.columns(); val open = room.open(); val low = room.floor(); val n = planned
                planner.execute {
                    val made = Plan(wallsOf(columns), open, low)
                    if (n == planned) plan = made
                    planning = false
                }
            }
            // 床は、一番低い面。机を床と間違えないように、構えた高さから1m以上低い所だけ
            val hand = path.maxOf { it.y }
            floor = listOf(flat.minOfOrNull { it.y }, plan.floor).firstOrNull { it != null && hand - it in 1f..2.2f }
            if (t - sceneMs > SCENE_EVERY_MS) { sceneMs = t; scenery = scene.shown() }
            // 小さな切れ端は、並んで見えるだけなので出さない
            surfaces = flat.filter { f -> areaOf(f.edge) > 0.12f && floor.let { it == null || f.y - it > 0.2f } }.map(::squared)
        }
        return MapState(things, surfaces, plan.walls, plan.open, floor, now.mapNotNullTo(HashSet()) { shelf.spotOf(it.id)?.id }, path, eye, forward, scenery, sight)
    }

    /** 今の深度を間取りと風景に足す。深度は映像と同じ向きの、粗い画像（1画素が mm の数） */
    private fun scan(frame: ArFrame, camera: Camera, toShelf: Pose, eye: Vec3) {
        val image = try {
            frame.acquireDepthImage16Bits()
        } catch (_: NotYetAvailableException) { return
        } catch (_: ResourceExhaustedException) { return
        } catch (_: DeadlineExceededException) { return }
        val photo = cameraImage(frame)
        try { image.use {
            val plane = it.planes[0]; val mm = plane.buffer.order(ByteOrder.nativeOrder())
            fun at(u: Int, v: Int) = (mm.getShort(v * plane.rowStride + u * plane.pixelStride).toInt() and 0xffff) / 1000f
            val lens = camera.textureIntrinsics
            val (fx, fy) = lens.focalLength; val (cx, cy) = lens.principalPoint; val (lw, lh) = lens.imageDimensions
            val sx = it.width / lw.toFloat(); val sy = it.height / lh.toFloat()
            val pose = toShelf.compose(camera.pose)
            val step = max(2, it.width / 40)
            val columns = it.width / step; val rows = it.height / step; val depths = FloatArray(columns * rows)
            // 深度の画素が、映像のどこにあたるか
            val m = FloatArray(6)
            frame.transformCoordinates2d(Coordinates2d.TEXTURE_NORMALIZED, floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f), Coordinates2d.IMAGE_PIXELS, m)
            fun color(img: Image, u: Int, v: Int): Int {
                val a = (u + 0.5f) / it.width; val b = (v + 0.5f) / it.height
                val x = (m[0] + (m[2] - m[0]) * a + (m[4] - m[0]) * b).toInt().coerceIn(0, img.width - 1)
                val y = (m[1] + (m[3] - m[1]) * a + (m[5] - m[1]) * b).toInt().coerceIn(0, img.height - 1)
                fun value(p: Image.Plane, x: Int, y: Int) = p.buffer.get(y * p.rowStride + x * p.pixelStride).toInt() and 255
                val (py, pu, pv) = img.planes
                return rgbOf(value(py, x, y), value(pu, x / 2, y / 2), value(pv, x / 2, y / 2))
            }
            for (v in step / 2 until it.height - 2 step step) for (u in step / 2 until it.width - 2 step step) {
                val d = at(u, v)
                val spot = v / step * columns + u / step
                if (spot < depths.size && u / step < columns) depths[spot] = d
                if (d !in 0.4f..FAR) continue
                // 物のふちは、手前と奥の間の、何も無い所の値になる
                if (abs(at(u + 2, v) - d) > 0.04f * d || abs(at(u, v + 2) - d) > 0.04f * d) continue
                val p = vec(pose.transformPoint(floatArrayOf((u - cx * sx) / (fx * sx) * d, (cy * sy - v) / (fy * sy) * d, -d)))
                room.add(eye, p)
                if (photo != null) scene.add(eye, p, color(photo, u, v))
            }
            sight = Sight(eye, vec(pose.xAxis), vec(pose.yAxis), vec(pose.zAxis), fx * sx, fy * sy, cx * sx, cy * sy, step, columns, rows, depths, FAR)
        } } finally { photo?.close() }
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
        const val PHOTO_SHORT = 600
        const val PHOTO_EVERY_MS = 400L
        const val THUMB = 160f
        const val STEP = 0.15f
        const val MAX_STEPS = 2000
        const val MAP_EVERY_MS = 700L
        /** 壁の計算。部屋が広がるほど重い */
        const val PLAN_EVERY_MS = 3000L
        const val SCENE_EVERY_MS = 1000L
        /** 認識と同じスレッドの時間を使うので、控えめに */
        const val DEPTH_EVERY_MS = 300L
        /** 深度を使う距離。遠いほど粗くなる */
        const val FAR = 4.5f
        val EMPTY = Plan(emptyList(), emptyList(), null)
    }
}
