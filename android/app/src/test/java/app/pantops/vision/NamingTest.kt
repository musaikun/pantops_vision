package app.pantops.vision

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NamingTest {
    private val names = listOf("キッコーマン 特選丸大豆しょうゆ 1L", "ミツカン 穀物酢 500ml", "ヤマサ しょうゆ 1L", "塩")

    @Test fun 読めた文字から品目を決める() {
        assertEquals(names[1], nameFromText("MIZKAN\nミツカン 穀物酢\n５００ＭＬ", names))
        // 少し読み違えても当たる
        assertEquals(names[0], nameFromText("キッコーマン\n特選\n丸大豆しようゆ", names))
    }

    @Test fun 似た名前がほかにもある時や_短い名前は決めない() {
        assertNull(nameFromText("しょうゆ", listOf("しょうゆ 1L", "しょうゆ 2L")))
        assertNull(nameFromText("塩分控えめ", names))
        assertNull(nameFromText("", names))
    }

    /** 本物の AI の代わりに、決まった答えを返す */
    private fun server(code: Int, body: String, use: (String, () -> JSONObject) -> Unit) {
        var seen = ""
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/") { x ->
            seen = x.requestBody.readBytes().decodeToString()
            val b = body.toByteArray()
            x.responseHeaders.add("content-type", "application/json")
            x.sendResponseHeaders(code, b.size.toLong()); x.responseBody.use { it.write(b) }
        }
        s.start()
        try { use("http://127.0.0.1:${s.address.port}") { JSONObject(seen) } } finally { s.stop(0) }
    }

    private fun answer(text: String, stop: String = "end_turn") = JSONObject(mapOf(
        "id" to "m", "type" to "message", "role" to "assistant", "model" to "x", "stop_reason" to stop, "stop_sequence" to JSONObject.NULL,
        "content" to listOf(mapOf("type" to "thinking", "thinking" to "", "signature" to "s"), mapOf("type" to "text", "text" to text)),
        "usage" to mapOf("input_tokens" to 4000, "output_tokens" to 400),
    )).toString()

    @Test fun AIへ写真と一覧を送り_番号ごとの名前を受け取る() = server(200, answer("""{"items":[{"photo":1,"name":" 塩\n"},{"photo":0,"name":""},{"photo":9,"name":"x"}]}""")) { url, sent ->
        val a = CloudNamer("k", url).use { it.ask(listOf(byteArrayOf(1), byteArrayOf(2)), names) }
        assertEquals(mapOf(1 to "塩"), a.names)
        assertEquals(0.09, a.yen, 1e-9)
        val content = sent().getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        assertEquals(listOf("text", "text", "image", "text", "image"), List(content.length()) { content.getJSONObject(it).getString("type") })
        assertEquals("low", sent().getJSONObject("output_config").getString("effort"))
        assertEquals("object", sent().getJSONObject("output_config").getJSONObject("format").getJSONObject("schema").getString("type"))
    }

    @Test fun 断られた時と鍵の間違いは_理由を伝える() {
        fun why(code: Int, body: String): String {
            var m = ""
            server(code, body) { url, _ -> m = runCatching { CloudNamer("k", url).use { it.ask(listOf(byteArrayOf(1)), emptyList()) } }.exceptionOrNull()!!.message!! }
            return m
        }
        assertTrue(why(401, """{"type":"error","error":{"type":"authentication_error","message":"bad"}}""").contains("鍵"))
        assertTrue(why(200, answer("", "refusal")).contains("断り"))
        assertTrue(why(200, answer("{", "max_tokens")).contains("途中"))
        assertEquals("no credit", why(400, """{"type":"error","error":{"type":"invalid_request_error","message":"no credit"}}"""))
    }

    @Test fun 推した名前は印を付けて数え_認めると同じ物すべてに付く() {
        val s = Shelf()
        s.visible(setOf(1, 2))
        for (t in 1..2) repeat(Shelf.SAMPLES) { s.add(Sighting(t, Vec3(t.toFloat(), 0f, 0f), Vec3(0f, 0f, -1f), 0.07f, 0.1f, null, null)) }
        s.spots.forEach { it.guess = "塩" }
        assertEquals(listOf("塩？" to 2), s.totals())
        s.choose(s.spots.first(), "塩")
        assertEquals(listOf("塩" to 2), s.totals())
    }
}
