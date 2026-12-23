package com.ibrahimdans.i18n.plugin.ide.browser

import com.intellij.openapi.application.ApplicationManager
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelFutureListener
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.http.DefaultFullHttpResponse
import io.netty.handler.codec.http.FullHttpRequest
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.QueryStringDecoder
import org.jetbrains.ide.HttpRequestHandler

/**
 * `POST /i18n-support-plus/open` on the IDE's own server: opens a key of the running application.
 *
 * Any page a browser shows can reach that server. What keeps the others out: the platform refuses a
 * request whose `Host` or `Origin` is not local, before [process]; only `POST` is read, which a link or
 * an image cannot send; and the token of [BrowserLink], which only a file of the user's home holds.
 */
internal class OpenKeyRequestHandler : HttpRequestHandler() {

    override fun isSupported(request: FullHttpRequest): Boolean =
        request.method() == HttpMethod.POST && request.uri() == PATH

    override fun process(urlDecoder: QueryStringDecoder, request: FullHttpRequest, context: ChannelHandlerContext): Boolean {
        // Read here: the request is released once this returns.
        val body = request.content().takeIf { it.readableBytes() <= MAX_BODY }?.toString(Charsets.UTF_8)
        // Off the server's thread, which every other request to the IDE shares.
        ApplicationManager.getApplication().executeOnPooledThread {
            var answer = BrowserKeyOpener.Answer.NOT_FOUND
            try {
                answer = BrowserKeyOpener.answer(body?.let(OpenKeyRequest::parse))
            } finally {
                // Whatever happened: the page would otherwise wait for an answer that never comes.
                context.writeAndFlush(responseOf(answer)).addListener(ChannelFutureListener.CLOSE)
            }
        }
        return true
    }

    private fun responseOf(answer: BrowserKeyOpener.Answer): DefaultFullHttpResponse {
        val (status, result) = when (answer) {
            BrowserKeyOpener.Answer.OPENED -> HttpResponseStatus.OK to "opened"
            BrowserKeyOpener.Answer.NOT_FOUND -> HttpResponseStatus.NOT_FOUND to "not found"
            BrowserKeyOpener.Answer.REFUSED -> HttpResponseStatus.FORBIDDEN to "refused"
        }
        val content = Unpooled.copiedBuffer("""{"result":"$result"}""", Charsets.UTF_8)
        return DefaultFullHttpResponse(HttpVersion.HTTP_1_1, status, content).apply {
            headers().set(HttpHeaderNames.CONTENT_TYPE, "application/json")
            headers().set(HttpHeaderNames.CONTENT_LENGTH, content.readableBytes())
            headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store")
        }
    }

    companion object {
        const val PATH = "/i18n-support-plus/open"

        /** A key and a path: far less than this. */
        private const val MAX_BODY = 10_000
    }
}
