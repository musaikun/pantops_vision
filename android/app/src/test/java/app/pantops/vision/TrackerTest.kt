package app.pantops.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerTest {
    private fun shown(tracks: List<Track>) = tracks.map { Shown(it.id, it.label, false, it.box) }

    private fun bottle(x: Float, score: Float = 0.8f, label: String = "瓶") =
        Detection(label, score, Box(x, 0.3f, x + 0.1f, 0.6f))

    // 日本語名のテストの中に sortedBy を書くと、日本語のファイル名が作られて環境によりビルドが落ちる
    private fun leftToRight(tracks: List<Track>) = tracks.sortedBy { it.box.left }.map { it.id }

    @Test fun はっきり見えた物はすぐ出す() {
        assertEquals(listOf("瓶" to 2), countByName(shown(Tracker().update(listOf(bottle(0.1f), bottle(0.3f)), 0))))
    }

    @Test fun あいまいな物は2コマ続いたら出す() {
        val t = Tracker()
        assertTrue(t.update(listOf(bottle(0.1f, 0.4f)), 0).isEmpty())
        assertEquals(1, t.update(listOf(bottle(0.1f, 0.4f)), 100).size)
    }

    @Test fun 少し動いても同じ物として追う() {
        val t = Tracker()
        val id = t.update(listOf(bottle(0.10f)), 0).single().id
        assertEquals(id, t.update(listOf(bottle(0.15f)), 100).single().id)
    }

    @Test fun 隣り合う瓶が入れ替わらない() {
        val t = Tracker()
        val before = t.update(listOf(bottle(0.1f), bottle(0.21f), bottle(0.32f)), 0).map { it.id }
        val after = t.update(listOf(bottle(0.34f), bottle(0.12f), bottle(0.23f)), 100)
        assertEquals(before, leftToRight(after))
    }

    @Test fun 一瞬の見落としでは消えず_しばらく見えなければ消える() {
        val t = Tracker()
        t.update(listOf(bottle(0.1f)), 0)
        assertEquals(1, t.update(emptyList(), 300).size)
        assertEquals(0, t.update(emptyList(), 800).size)
    }

    @Test fun 点数が下がっても追い続ける() {
        val t = Tracker()
        t.update(listOf(bottle(0.1f)), 0)
        t.update(listOf(bottle(0.1f, 0.26f)), 400)
        assertEquals(1, t.update(emptyList(), 800).size)
    }

    @Test fun 種類の判定が揺れても2つに増えない() {
        val t = Tracker()
        t.update(listOf(bottle(0.1f)), 0)
        assertEquals(listOf("瓶" to 1), countByName(shown(t.update(listOf(bottle(0.1f, label = "カップ")), 100))))
    }
}
