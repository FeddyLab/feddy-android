package app.feddy.sdk.core

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.util.Base64

class DeviceSyncTest {
    private data class Recorded(val path: String, val headers: Map<String, String>, val body: String)

    @Test
    fun unreadCountSendsDeviceHeadersOnceAndOnChange() = runBlocking {
        val requests = mutableListOf<Recorded>()
        var nextStatus = 500
        var nextResponse = """{"error":"boom"}"""

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val headers = ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.firstOrNull().orEmpty() }
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            requests.add(Recorded(ex.requestURI.path, headers, body))
            val out = nextResponse.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(nextStatus, out.size.toLong())
            ex.responseBody.use { it.write(out) }
        }
        server.start()

        try {
            var version = "1.0.0"
            var stored: String? = null
            val device = object : ContextSource {
                override val platform = "android"
                override fun context() = mapOf("app_version" to version, "os_version" to "Android 15")
                override fun locale() = "en-US"
            }
            val client = ApiClient(
                projectId = "proj_test",
                baseUrl = "http://127.0.0.1:${server.address.port}",
                anonId = "anon-android-1",
                device = device,
                getSyncedDevice = { stored },
                setSyncedDevice = { stored = it },
            )

            var failed = false
            try {
                client.unreadCount()
            } catch (_: ApiError) {
                failed = true
            }
            assertTrue(failed)
            assertNull(stored)

            nextStatus = 200
            nextResponse = """{"unread_count":2}"""
            assertEquals(2, client.unreadCount())
            assertEquals(2, client.unreadCount())

            version = "1.0.1"
            assertEquals(2, client.unreadCount())

            assertEquals(4, requests.size)
            assertEquals("android", requests[0].headers["x-feddy-platform"])
            assertNotNull(requests[0].headers["x-feddy-context"])

            val header1 = requests[1].headers["x-feddy-context"]!!
            val decoded1 = JSONObject(String(Base64.getDecoder().decode(header1), Charsets.UTF_8))
            assertEquals("1.0.0", decoded1.getString("app_version"))

            assertNull(requests[2].headers["x-feddy-platform"])
            assertNull(requests[2].headers["x-feddy-context"])

            val header4 = requests[3].headers["x-feddy-context"]!!
            val decoded4 = JSONObject(String(Base64.getDecoder().decode(header4), Charsets.UTF_8))
            assertEquals("1.0.1", decoded4.getString("app_version"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun identifyIncludesDeviceContextAndMarksSynced() = runBlocking {
        val requests = mutableListOf<Recorded>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val headers = ex.requestHeaders.entries.associate { it.key.lowercase() to it.value.firstOrNull().orEmpty() }
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            requests.add(Recorded(ex.requestURI.path, headers, body))
            val out = (if (ex.requestURI.path.endsWith("identify")) """{"id":"c1"}""" else """{"unread_count":0}""").toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, out.size.toLong())
            ex.responseBody.use { it.write(out) }
        }
        server.start()

        try {
            var stored: String? = null
            val device = object : ContextSource {
                override val platform = "android"
                override fun context() = mapOf("app_version" to "2.0.0", "device_model" to "Pixel 9")
                override fun locale() = "en-US"
            }
            val client = ApiClient(
                projectId = "proj_test",
                baseUrl = "http://127.0.0.1:${server.address.port}",
                anonId = "anon-android-2",
                device = device,
                getSyncedDevice = { stored },
                setSyncedDevice = { stored = it },
            )

            assertEquals("c1", client.identify("u1", null, null, null, mapOf("is_pro" to true)))
            assertEquals(0, client.unreadCount())

            assertEquals(2, requests.size)
            val bodyJson = JSONObject(requests[0].body)
            assertEquals("android", bodyJson.getString("platform"))
            assertEquals("2.0.0", bodyJson.getJSONObject("context").getString("app_version"))
            assertNull(requests[1].headers["x-feddy-context"])
        } finally {
            server.stop(0)
        }
    }
}
