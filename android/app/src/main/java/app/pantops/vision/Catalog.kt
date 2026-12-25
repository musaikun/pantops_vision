package app.pantops.vision

import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.text.Normalizer

/** 店の品目の一覧。名前だけを端末の中に置く */
class Catalog(private val file: File) {
    @Volatile var names: List<String> = if (file.exists()) file.readLines().filter { it.isNotEmpty() } else emptyList()
        private set(value) { field = value; stock = value.toHashSet() }
    @Volatile private var stock: Set<String> = names.toHashSet()

    /** 在庫の品目と確かに分かった名前か。推しただけの名前（「？」付き）は含めない。一覧がまだ無ければ、人が教えた名前はすべて在庫とみなす */
    fun covers(name: String?) = name != null && !name.endsWith(Shelf.GUESSED) && stock.let { it.isEmpty() || name in it }

    fun replace(names: List<String>) {
        val tmp = File(file.path + ".tmp")
        tmp.writeText(names.joinToString("\n"))
        check(tmp.renameTo(file)) { "一覧を保存できない" }
        this.names = names
    }
}

private val HEADERS = listOf("品目名", "商品名", "品名", "品目", "名称")
private const val MAX_NAME = 200
private const val MAX_ITEMS = 10_000

/** ファイルの中身を文字にする。pantops は UTF-8、日本語の Excel は Shift_JIS で書き出す */
fun decodeText(bytes: ByteArray): String {
    require(!(bytes.size > 1 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte())) { "Excel ではなく CSV で書き出してください" }
    val text = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (e: CharacterCodingException) {
        String(bytes, Charset.forName("windows-31j"))
    }
    return text.removePrefix("\uFEFF")
}

/** 品目名を取り出す。見出しに「品目名」などの列があればその列、無ければ1列目を読む。並びは元のまま */
fun parseItemNames(text: String): List<String> {
    val rows = parseTable(text.removePrefix("\uFEFF"))
    var column = 0
    var start = 0
    for ((i, row) in rows.take(10).withIndex()) {
        val c = HEADERS.firstNotNullOfOrNull { h -> row.indexOfFirst { it.trim() == h }.takeIf { it >= 0 } } ?: continue
        column = c; start = i + 1
        break
    }
    return rows.drop(start).mapNotNull { it.getOrNull(column) }
        // 表計算で式と読まれないように、pantops は頭に ' を付けて書き出す
        .map { it.replace(Regex("\\s+"), " ").trim().replace(Regex("^'(?=[=+\\-@|])"), "").take(MAX_NAME) }
        .filter { it.isNotEmpty() && it != "【合計】" }
        .distinct().take(MAX_ITEMS)
}

/** CSV か、表計算からコピーしたタブ区切り。引用符の中の区切りと改行は文字として読む */
private fun parseTable(text: String): List<List<String>> {
    val separator = if ('\t' in text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()) '\t' else ','
    val rows = ArrayList<List<String>>()
    var row = ArrayList<String>()
    val cell = StringBuilder()
    var quoted = false
    var i = 0
    fun endCell() { row.add(cell.toString()); cell.setLength(0) }
    fun endRow() { endCell(); if (row.any { it.isNotBlank() }) rows += row; row = ArrayList() }
    while (i < text.length) {
        val c = text[i]
        when {
            quoted && c == '"' && text.getOrNull(i + 1) == '"' -> { cell.append('"'); i++ }
            quoted && c == '"' -> quoted = false
            quoted -> cell.append(c)
            c == '"' && cell.isEmpty() -> quoted = true
            c == separator -> endCell()
            c == '\n' || c == '\r' -> endRow()
            else -> cell.append(c)
        }
        i++
    }
    endRow()
    return rows
}

/** 全角と半角、大文字と小文字、ひらがなとカタカナ、空白の違いを無くす */
fun plain(s: String) = Normalizer.normalize(s, Normalizer.Form.NFKC).lowercase()
    .map { if (it in 'ァ'..'ヶ') it - 0x60 else it }.filterNot { it.isWhitespace() }.joinToString("")

/** 空白で区切った言葉を全部含む名前。頭から合う物が先 */
fun searchNames(names: List<String>, query: String): List<String> {
    val words = query.split(Regex("\\s+")).map(::plain).filter { it.isNotEmpty() }
    if (words.isEmpty()) return names
    return names.map { it to plain(it) }.filter { (_, p) -> words.all { it in p } }
        .sortedBy { (_, p) -> if (p.startsWith(words[0])) 0 else 1 }.map { it.first }
}
