package dev.strix.core.player

import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response

/** Attach addon headers at the network hop, where the URL of each media request or redirect is known. */
internal class StreamRequestHeaders(
    private val origin: HttpUrl,
    private val headers: Map<String, String>,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        if (url.scheme != origin.scheme || url.host != origin.host || url.port != origin.port) {
            return chain.proceed(request)
        }
        val builder = request.newBuilder()
        for ((name, value) in headers) builder.header(name, value)
        return chain.proceed(builder.build())
    }
}
