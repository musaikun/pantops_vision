package app.pantops.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ItemsTest {
    @get:Rule val dir = TemporaryFolder()
    private fun library() = ItemLibrary(File(dir.root, "items.bin"))
    private val soy = unit(floatArrayOf(1f, 0f, 0.1f))
    private val vinegar = unit(floatArrayOf(0f, 1f, 0.1f))
    private fun track(id: Int) = Track(id, "瓶", Box(0f, 0f, 1f, 1f), 1, 0, true)

    @Test fun 教えた品目を次に開いたときも覚えている() {
        library().teach("醤油", soy)
        val l = library()
        assertEquals("醤油", l.match(unit(floatArrayOf(1f, 0.1f, 0.1f))))
        assertNull(l.match(vinegar))
        l.forget("醤油")
        assertNull(library().match(soy))
    }

    @Test fun どちらとも言えないときは名前を出さない() {
        val l = library()
        l.teach("醤油", soy); l.teach("減塩醤油", unit(floatArrayOf(1f, 0.02f, 0.1f)))
        assertNull(l.match(unit(floatArrayOf(1f, 0.01f, 0.1f))))
    }

    @Test fun まだ見ていない物から見分ける() {
        val l = library(); l.teach("醤油", soy)
        val ids = Identities(l)
        val tracks = listOf(track(1), track(2))
        assertEquals(1, ids.next(tracks, 0)!!.id)
        ids.saw(1, soy, 0)
        assertEquals("醤油", ids.nameOf(1))
        assertEquals(2, ids.next(tracks, 10)!!.id)
    }

    @Test fun 後から教えても見えている物の名前が変わる() {
        val l = library(); l.teach("酢", vinegar)
        val ids = Identities(l)
        ids.saw(1, soy, 0)
        assertNull(ids.nameOf(1))
        l.teach("醤油", soy); ids.rematch()
        assertEquals("醤油", ids.nameOf(1))
    }

    private fun item(id: Int, x: Float, y: Float, name: String? = "醤油") =
        Shown(id, name, Box(x, y, x + 0.1f, y + 0.2f))

    @Test fun 隣り合う同じ品目は1つにまとめ_離れた物と違う物は分ける() {
        val items = listOf(item(1, 0.1f, 0.1f), item(2, 0.22f, 0.1f), item(3, 0.34f, 0.12f), item(4, 0.46f, 0.1f, "酢"), item(5, 0.8f, 0.7f))
        assertEquals(listOf("醤油" to 3, "酢" to 1, "醤油" to 1), groupNeighbours(items).map { it.name to it.members.size })
        assertEquals(listOf("醤油" to 4, "酢" to 1), countByName(items))
    }

    @Test fun 名前の分からない物は_まとめず品目の個数にも入れない() {
        val items = listOf(item(1, 0f, 0f, null), item(2, 0.11f, 0f, null), item(3, 0.5f, 0f))
        assertEquals(listOf("醤油" to 1), groupNeighbours(items).map { it.name to it.members.size })
        assertEquals(listOf("醤油" to 1), countByName(items))
    }

    @Test fun 認識が途切れた物も_同じまとまりのままにする() {
        val items = listOf(item(1, 0.1f, 0f), item(-2, 0.21f, 0f).copy(state = State.REMEMBERED), item(3, 0.32f, 0f).copy(state = State.MEASURING))
        assertEquals(listOf("醤油" to 2), groupNeighbours(items).map { it.name to it.members.size })
    }

    @Test fun 迷って名前を出さないときも_近い品目は候補に出す() {
        val l = library()
        l.teach("醤油", soy); l.teach("減塩醤油", unit(floatArrayOf(1f, 0.02f, 0.1f))); l.teach("酢", vinegar)
        assertEquals(listOf("醤油", "減塩醤油"), l.similar(soy))
    }
}
