package eu.kanade.tachiyomi.extension.en.batcave

import android.graphics.BitmapFactory
import android.graphics.Color
import keiyoushi.utils.runWebViewBlocking
import keiyoushi.utils.toJsonString
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException
import kotlin.io.encoding.Base64
import kotlin.math.abs
import kotlin.time.Duration.Companion.minutes

internal const val LIMIT_MESSAGE = "Chapter limit reached, try again in 10 minutes"

// Loads covers and pages in a WebView: the site sends OkHttp placeholder pages
class ImageInterceptor(private val baseUrl: String) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val reader = PAGE_PATH.matchEntire(request.url.encodedPath)?.destructured
            ?.let { (comicId, chapterId) -> "$baseUrl/reader/$comicId/$chapterId" }

        val image = try {
            runWebViewBlocking<String>(chain.call(), timeout = 2.minutes) {
                userAgent = request.header("User-Agent")!!
                webMessageBridge("image", setOf(baseUrl)) { resolve(it) }
                onPageFinished { evaluateJs(imageScript(request.url.toString(), sendReferrer = reader != null)) }
                loadData(reader ?: "$baseUrl/", """<link rel="icon" href="data:,">""")
            }
        } catch (e: Exception) {
            throw e as? IOException ?: IOException(IMAGE_ERROR, e)
        }
        if (image.isEmpty()) throw IOException(IMAGE_ERROR)
        val bytes = Base64.decode(image)
        if (bytes.isPlaceholder()) throw IOException(LIMIT_MESSAGE)

        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_2)
            .code(200)
            .message("OK")
            .body(bytes.toResponseBody())
            .build()
    }

    // Grey stripes of 1000x1500, 34-49 KB. Real grey pages have rows with more contrast, or blank ones
    private fun ByteArray.isPlaceholder(): Boolean {
        if (size !in 30_000..60_000) return false
        val bitmap = BitmapFactory.decodeByteArray(this, 0, size) ?: return false
        val isPlaceholder = bitmap.width == 1000 && bitmap.height == 1500 && (0 until 1500 step 50).all { y ->
            val pixels = (0..450 step 50).map { x -> bitmap.getPixel(x, y) }
            val reds = pixels.map(Color::red)
            reds.max() - reds.min() in 1..99 &&
                pixels.all { abs(Color.red(it) - Color.green(it)) <= 8 && abs(Color.red(it) - Color.blue(it)) <= 8 }
        }
        bitmap.recycle()
        return isPlaceholder
    }

    // With the referrer policy of the site's own images
    private fun imageScript(url: String, sendReferrer: Boolean) = """
        (async () => {
            const response = await fetch(${url.toJsonString()}, { referrerPolicy: '${if (sendReferrer) "no-referrer-when-downgrade" else "no-referrer"}' });
            if (!response.ok) throw new Error(response.status);
            const blob = await response.blob();
            const file = new FileReader();
            file.onload = () => window.image.postMessage(file.result.split(',')[1] ?? '');
            file.readAsDataURL(blob);
        })().catch(() => window.image.postMessage(''));
    """.trimIndent()

    companion object {
        private const val IMAGE_ERROR = "Image didn't load, retry or open the site in WebView"

        // /img/<server>/<comic>/<chapter>/<file>, without the server for recent uploads
        private val PAGE_PATH = Regex("""/img/(?:\d+/)?(\d+)/(\d+)/[^/]+""")
    }
}
