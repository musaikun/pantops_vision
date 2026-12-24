package app.pantops.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.Charset

class CatalogTest {
    @get:Rule val dir = TemporaryFolder()

    @Test fun pantops_の棚卸CSVから品目名だけを読む() {
        val csv = "\uFEFF日付,商品コード,品目名,カテゴリ,単位,入数,前月実績,数量,単価,在庫金額\r\n" +
            "\"2026-12-24\",\"A1\",\"醤油 1L\",\"調味料\",\"本\",\"\",\"\",3,200,600\r\n" +
            "\"2026-12-24\",\"\",\"'-196 レモン\",\"酒\",\"缶\",\"\",\"\",,,\r\n" +
            "\"2026-12-24\",\"\",\"【合計】\",\"\",\"\",\"\",\"\",,,600"
        assertEquals(listOf("醤油 1L", "-196 レモン"), parseItemNames(csv))
    }

    @Test fun 引用符の中のカンマと改行は名前の一部として読む() {
        assertEquals(listOf("水, 炭酸", "A \"B\""), parseItemNames("商品名,数\n\"水,\n炭酸\",1\n\"A \"\"B\"\"\",2"))
    }

    @Test fun 貼り付けた一覧は1行1品目で_重なりと空の行を除く() {
        assertEquals(listOf("醤油", "酢"), parseItemNames("醤油\n\n 酢 \r\n醤油\n"))
        assertEquals(listOf("醤油", "酢"), parseItemNames("コード\t品名\n1\t醤油\n2\t酢"))
        assertEquals(emptyList<String>(), parseItemNames("  \n"))
    }

    @Test fun 文字の種類を見分け_Excelのファイルは断る() {
        assertEquals("醤油", decodeText("\uFEFF醤油".toByteArray()))
        assertEquals("醤油", decodeText("醤油".toByteArray(Charset.forName("windows-31j"))))
        assertThrows(IllegalArgumentException::class.java) { decodeText(byteArrayOf(0x50, 0x4b, 3, 4)) }
    }

    @Test fun 表記の違いを越えて探し_頭から合う物を先に出す() {
        val names = listOf("生ビール 樽", "ビール 350ml", "コーラ")
        assertEquals(listOf("ビール 350ml", "生ビール 樽"), searchNames(names, "びーる"))
        assertEquals(listOf("ビール 350ml"), searchNames(names, "ビール　３５０ＭＬ"))
        assertEquals(names, searchNames(names, " "))
    }

    @Test fun 一覧を次に開いたときも覚えている() {
        val f = File(dir.root, "catalog.txt")
        assertEquals(emptyList<String>(), Catalog(f).names)
        Catalog(f).replace(listOf("醤油", "酢"))
        assertEquals(listOf("醤油", "酢"), Catalog(f).names)
    }
}
