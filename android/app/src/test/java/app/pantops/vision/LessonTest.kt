package app.pantops.vision

import java.io.File
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LessonTest {
    @get:Rule val dir = TemporaryFolder()
    private val file by lazy { File(dir.root, "items.bin") }

    /** 向きの差が、そのまま見た目の違いになる */
    private fun view(degrees: Int) = Math.toRadians(degrees.toDouble()).let { floatArrayOf(cos(it).toFloat(), sin(it).toFloat()) }

    @Test fun 少しずつ回した見た目を足すと_横から見ても名前が付く() {
        val l = ItemLibrary(file); l.teach("醤油", view(0))
        assertNull(l.match(view(75)))
        val lesson = Lesson("醤油", l, 0)
        assertFalse(lesson.offer(view(5), 100))      // ほぼ同じなので足さない
        assertTrue(lesson.offer(view(30), 600))
        assertTrue(lesson.offer(view(60), 1200))
        assertFalse(lesson.offer(view(150), 1500))   // 別の物に見える
        assertEquals("醤油", l.match(view(75)))
        l.save()
        assertEquals("醤油", ItemLibrary(file).match(view(75)))
    }

    @Test fun 写ってから3秒か_5つ足したら終わる() {
        val l = ItemLibrary(file); l.teach("酢", view(0))
        val a = Lesson("酢", l, 0)
        assertFalse(a.over(4900)); assertTrue(a.over(5100))
        a.offer(view(20), 4900)
        assertFalse(a.over(7800)); assertTrue(a.over(8000))
        assertFalse(a.offer(view(40), 8000))
        val b = Lesson("酢", l, 9000)
        for (i in 2..6) assertTrue(b.offer(view(i * 20), 9000L + i))
        assertTrue(b.over(9010))
    }

    @Test fun 途中で消した品目は_足して生き返らせない() {
        val l = ItemLibrary(file); l.teach("塩", view(0))
        val a = Lesson("塩", l, 0)
        l.forget("塩")
        assertFalse(a.offer(view(20), 100)); assertTrue(l.isEmpty)
    }

    @Test fun 大きさは真ん中の値を返し_開き直しても残る() {
        val f = File(dir.root, "sizes.tsv")
        SizeBook(f).run { add("醤油", 0.07f, 0.21f); add("醤油", 0.2f, 0.22f); add("醤油", 0.08f, 0.2f); add("塩", 0.1f, 0.1f) }
        assertEquals(0.08f to 0.21f, SizeBook(f).of("醤油"))
        SizeBook(f).forget("醤油")
        assertNull(SizeBook(f).of("醤油")); assertEquals(0.1f to 0.1f, SizeBook(f).of("塩"))
    }

    @Test fun 場所から_今追っている番号をたどれる() {
        val s = Shelf(); s.visible(setOf(7))
        repeat(Shelf.SAMPLES) { s.add(Sighting(7, Vec3(0f, 0f, 0f), Vec3(0f, 0f, -1f), 0.07f, 0.2f, null, null)) }
        val spot = s.spotOf(7)!!
        assertEquals(7, s.trackOf(spot.id))
        s.visible(emptySet())
        assertNull(s.trackOf(spot.id))
        assertTrue(s.sizes().isEmpty())
        s.choose(spot, "醤油")
        assertEquals(1, s.sizes()["醤油"]!!.size)
    }
}
