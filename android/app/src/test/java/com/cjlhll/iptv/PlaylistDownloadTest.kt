package com.cjlhll.iptv

import java.io.IOException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.*
import org.junit.Test

class PlaylistDownloadTest {
    @Test fun respectsSourceAgentAndCustomHeaders() {
        val request = PlaylistDownload.request("https://example.org/", "VLC", "global", "User-Agent: other\nOrigin: abc")
        assertEquals(HttpStreamAddress.DEFAULT_USER_AGENT, request.header("User-Agent"))
        assertEquals("abc", request.header("Origin"))
    }

    @Test fun acceptsExactLimitAndPreservesBomDecoding() {
        val bytes = "\uFEFF中文".toByteArray()
        assertEquals("中文", PlaylistDownload.read(bytes.toResponseBody(), bytes.size.toLong()))
        assertThrows(IOException::class.java) { PlaylistDownload.read(bytes.toResponseBody(), 4) }
    }

    @Test fun enforcesLimitOnChunkedBody() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setChunkedBody("123456", 2))
            val request = PlaylistDownload.request(server.url("/").toString(), "", "", "")
            NetUtil.okHttpClient.newCall(request).execute().use { response ->
                val body = requireNotNull(response.body)
                assertEquals(-1L, body.contentLength())
                assertThrows(IOException::class.java) { PlaylistDownload.read(body, 5) }
            }
        }
    }

    @Test(timeout = 5000) fun cancelledSwitchDoesNotWaitForNetworkTimeout() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val url = server.url("/old").toString()
            runBlocking {
                val job = launch(Dispatchers.IO) { PlaylistDownload.fetch(url, "", "", "") }
                assertNotNull(server.takeRequest(2, java.util.concurrent.TimeUnit.SECONDS))
                job.cancelAndJoin()
            }
        }
    }

    @Test fun headerLookupStopsBeforeReadingChannelRows() {
        val lines = sequence {
            yield("\uFEFF#EXTM3U url-tvg='https://example.org/guide'")
            error("unnecessary channel scan")
        }
        assertEquals("https://example.org/guide", HttpStreamAddress.findHeaderEpgUrl(lines))
        assertEquals("https://example.org/guide", HttpStreamAddress.extractM3uExtras(lines.first()).headerEpgUrl)
    }
}
