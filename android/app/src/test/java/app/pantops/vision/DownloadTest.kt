package app.pantops.vision

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress

class DownloadTest {
    @get:Rule val dir = TemporaryFolder()
    private val body = ByteArray(300_000) { (it * 7).toByte() }
    private lateinit var server: HttpServer
    private val ranges = ArrayList<String?>()
    private val url get() = "http://127.0.0.1:${server.address.port}/m"

    @Before fun open() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/m") { x ->
            val range = x.requestHeaders.getFirst("Range")
            ranges += range
            val from = range?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
            x.sendResponseHeaders(if (range == null) 200 else 206, (body.size - from).toLong())
            x.responseBody.use { it.write(body, from, body.size - from) }
        }
        server.start()
    }

    @After fun close() = server.stop(0)

    private fun hash() = File(dir.root, "h").apply { writeBytes(body) }.let(::hashOf)

    @Test fun 切れたところの続きから取る() {
        val to = File(dir.root, "m.bin")
        File(dir.root, "m.bin.part").writeBytes(body.copyOf(100_000))
        download(url, to, hash(), {})
        assertEquals("bytes=100000-", ranges.single())
        assertArrayEquals(body, to.readBytes())
    }

    @Test fun 中身が違えば使わず_次は最初から取る() {
        val to = File(dir.root, "m.bin")
        assertThrows(IOException::class.java) { download(url, to, "0".repeat(64), {}) }
        assertFalse(to.exists())
        assertFalse(File(dir.root, "m.bin.part").exists())
    }

    @Test fun アプリの更新では前の残りにつなげない() {
        val to = File(dir.root, "a.apk")
        File(dir.root, "a.apk.part").writeBytes(ByteArray(5_000))
        download(url, to, null, {})
        assertNull(ranges.single())
        assertArrayEquals(body, to.readBytes())
    }

    @Test fun 版の知らせを読む() {
        assertEquals(Release(5, "0.4.0"), Release.parse("5\n0.4.0\n"))
        assertNull(Release.parse("Not Found"))
        assertNull(Release.parse("5\n../../x"))
    }
}
