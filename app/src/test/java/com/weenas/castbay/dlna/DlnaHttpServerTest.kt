package com.weenas.castbay.dlna

import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Socket

class DlnaHttpServerTest {

    private class NoopTarget : DlnaRenderer.Target {
        override fun authorize(address: String, sender: String, opening: Boolean) {}
        override fun open(url: String, media: DlnaMedia) {}
        override fun play() {}
        override fun pause() {}
        override fun stop() {}
        override fun seek(positionSec: Double) {}
        override fun setVolume(percent: Int) {}
        override fun setMuted(muted: Boolean) {}
        override fun status() = DlnaRenderer.Status(DlnaState.STOPPED)
    }

    @Test
    fun oversizedChunkedBodyDoesNotExceedServerBound() {
        val renderer = DlnaRenderer(NoopTarget())
        val server = DlnaHttpServer(renderer, DlnaEvents(renderer)) { "<root/>" }
        val port = server.start(0)
        try {
            Socket("127.0.0.1", port).use { socket ->
                socket.soTimeout = 5_000
                val out = socket.getOutputStream()
                out.write(
                    ("POST /AVTransport/control HTTP/1.1\r\n" +
                        "Host: 127.0.0.1:$port\r\n" +
                        "Transfer-Encoding: chunked\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                )
                val chunk = "A".repeat(32 * 1024)
                val chunkHeader = "${Integer.toHexString(chunk.length)}\r\n".toByteArray(Charsets.ISO_8859_1)
                val chunkBody = "$chunk\r\n".toByteArray(Charsets.ISO_8859_1)
                // Send 10 x 32 KB = 320 KB (> 256 KB MAX_BODY_BYTES)
                repeat(10) {
                    out.write(chunkHeader)
                    out.write(chunkBody)
                }
                out.write("0\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                out.flush()
                val response = socket.getInputStream().bufferedReader().readText()
                assertTrue("Expected HTTP 400 Bad Request, got: $response", response.startsWith("HTTP/1.1 400"))
            }
        } finally {
            server.stop()
        }
    }
}
