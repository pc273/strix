package dev.strix.core.player

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Attaches headers at the network hop, where the URL of each media request or redirect is
 * known. With an [origin], headers go only to that scheme/host/port (addon headers, which
 * may be credentials). Without one, they go to every request of the media source
 * (allow-listed playlist player headers such as User-Agent and Referer).
 */
internal class StreamRequestHeaders(
    private val origin: HttpUrl?,
    private val headers: Map<String, String>,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (origin != null && !sameOrigin(origin, url)) return chain.proceed(request)
        val builder = request.newBuilder()
        for ((name, value) in headers) builder.header(name, value)
        return chain.proceed(builder.build())
    }

    private fun sameOrigin(
        origin: HttpUrl,
        url: HttpUrl,
    ) = url.scheme == origin.scheme && url.host == origin.host && url.port == origin.port
}
