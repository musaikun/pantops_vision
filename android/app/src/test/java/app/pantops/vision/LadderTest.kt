package app.pantops.vision

import org.junit.Assert.assertEquals
import org.junit.Test

class LadderTest {
    private val memo = object : Memo {
        val m = HashMap<String, Int>()
        override fun get(key: String) = m[key]
        override fun set(key: String, value: Int?) { if (value == null) m.remove(key) else m[key] = value }
    }
    private fun ladder() = Ladder("x", 4, memo)

    @Test fun うまくいった段から次も始める() {
        ladder().apply { trying(); failed(); trying(); worked() }
        assertEquals(1, ladder().step)
        assertEquals(true, ladder().proven)
    }

    @Test fun 同じ段で2回続けて落ちたら飛ばす() {
        ladder().trying()
        assertEquals(0, ladder().step)   // 1回なら、人が閉じただけかもしれない
        ladder().trying()
        assertEquals(1, ladder().step)
        assertEquals(1, ladder().step)   // 開き直しただけで先へ進まない
    }

    @Test fun 間に1回でもうまくいけば数え直す() {
        ladder().trying()
        ladder().apply { trying(); worked() }
        ladder().trying()
        assertEquals(0, ladder().step)
    }

    @Test fun 最後の段より先へは行かない() {
        val l = ladder()
        repeat(9) { l.trying(); l.failed() }
        assertEquals(3, l.step)
    }
}
