package app.mono.browser

import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * Not a test of its own: lets tools/sites.cjs ask the app's own ad blocker while Chromium opens real sites.
 * Runs only with MONO_SERVE=<port>; MONO_FILTERS is a folder which holds the filter lists under the names the app gives them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdServer {
    @Test fun serve() {
        val port = System.getenv("MONO_SERVE")?.toIntOrNull()
        assumeTrue(port != null)
        RuntimeEnvironment.getApplication()
        val dir = File(App.ctx.filesDir, "filters").apply { mkdirs() }
        File(System.getenv("MONO_FILTERS")!!).listFiles()!!.forEach { it.copyTo(File(dir, it.name), true) }
        Ads.lists = Ads.lists.onEach { it.updated = System.currentTimeMillis() }
        Ads::class.java.getDeclaredMethod("load").apply { isAccessible = true }.invoke(Ads)
        val server = ServerSocket(port!!, 50, InetAddress.getLoopbackAddress())
        println("SERVING ${Ads.lists.count { it.enabled }} lists")
        while (true) {
            val s = server.accept()
            thread {
                s.use {
                    val out = s.getOutputStream().bufferedWriter()
                    for (line in s.getInputStream().bufferedReader().lineSequence()) {
                        val q = JSONObject(line)
                        if (q.getString("do") == "stop") Runtime.getRuntime().halt(0)
                        out.write(JSONObject().put("id", q.getInt("id")).put("r", runCatching { answer(q) }.getOrElse { "" }).toString() + "\n")
                        out.flush()
                    }
                }
            }
        }
    }

    private fun answer(q: JSONObject): Any = when (q.getString("do")) {
        "active" -> Ads.activeOn(q.getString("url"))
        "page" -> Ads.page(q.getString("url"), q.getString("top"))
        "names" -> Ads.named(q.getString("names").split('\n'), q.getString("url"), q.getString("top"))
        else -> {
            val type = FilterSet.typeOf(q.getString("url"), q.optString("accept"), q.optString("dest"))
            val hit = Ads.check(q.getString("url"), q.getString("top"), type, q.optString("method"))
            if (hit == null) JSONObject() else Ads.answer(hit, type, q.optString("origin").ifEmpty { null }).let { a ->
                JSONObject().put("status", a.statusCode).put("mime", a.mimeType).put("body", java.util.Base64.getEncoder().encodeToString(a.data.readBytes())).put("headers", JSONObject(a.responseHeaders as Map<*, *>))
            }
        }
    }
}
