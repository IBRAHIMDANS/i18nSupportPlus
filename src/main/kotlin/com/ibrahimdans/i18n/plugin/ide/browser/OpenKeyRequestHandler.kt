package com.ibrahimdans.i18n.plugin.ide.browser

import com.google.gson.JsonArray
import com.google.gson.JsonObject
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
import java.net.InetSocketAddress
import java.net.SocketAddress

/**
 * What the running application asks, on the IDE's own server: `POST /i18n-support-plus/open` opens a key,
 * `/values` reads its translations and `/write` writes one ([BrowserKeyEditor]), `/missing` lists the keys
 * the application did not find ([RuntimeMissingKeys]).
 *
 * Any page a browser shows can reach that server. What keeps the others out: the platform refuses a
 * request whose `Host` or `Origin` is not local, before [process]; only `POST` is read, which a link or
 * an image cannot send; and the token of [BrowserLink], which only a file of the user's home holds.
 * Another computer writes the headers it likes, and reaches the port the IDE opens to the network
 * under *Can accept external connections*: [process] looks at where the request comes from.
 */
internal class OpenKeyRequestHandler : HttpRequestHandler() {

    override fun isSupported(request: FullHttpRequest): Boolean =
        request.method() == HttpMethod.POST && request.uri() in PATHS

    override fun process(urlDecoder: QueryStringDecoder, request: FullHttpRequest, context: ChannelHandlerContext): Boolean {
        // Left to the server, which answers it as a path nobody serves.
        if (!isFromThisComputer(context.channel().remoteAddress())) return false
        // Read here: the request is released once this returns.
        val body = request.content().takeIf { it.readableBytes() <= MAX_BODY }?.toString(Charsets.UTF_8)
        val path = request.uri()
        // Off the server's thread, which every other request to the IDE shares.
        ApplicationManager.getApplication().executeOnPooledThread {
            var answer = NOT_FOUND
            try {
                answer = answerToBody(path, body)
            } finally {
                // Whatever happened: the page would otherwise wait for an answer that never comes.
                context.writeAndFlush(responseOf(answer)).addListener(ChannelFutureListener.CLOSE)
            }
        }
        return true
    }

    private fun responseOf(answer: Response): DefaultFullHttpResponse {
        val content = Unpooled.copiedBuffer(answer.json.toString(), Charsets.UTF_8)
        return DefaultFullHttpResponse(HttpVersion.HTTP_1_1, answer.status, content).apply {
            headers().set(HttpHeaderNames.CONTENT_TYPE, "application/json")
            headers().set(HttpHeaderNames.CONTENT_LENGTH, content.readableBytes())
            headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store")
        }
    }

    internal class Response(val status: HttpResponseStatus, val json: JsonObject)

    companion object {
        const val PATH = "/i18n-support-plus/open"
        const val VALUES_PATH = "/i18n-support-plus/values"
        const val WRITE_PATH = "/i18n-support-plus/write"
        const val MISSING_PATH = "/i18n-support-plus/missing"
        private val PATHS = setOf(PATH, VALUES_PATH, WRITE_PATH, MISSING_PATH)

        fun isFromThisComputer(remote: SocketAddress?): Boolean =
            (remote as? InetSocketAddress)?.address?.isLoopbackAddress == true

        /** A key, a path and two versions of a text: far less than this. The missing keys are sent in parts that fit. */
        private const val MAX_BODY = 100_000

        private val NOT_FOUND = result(HttpResponseStatus.NOT_FOUND, "not found")

        private fun result(status: HttpResponseStatus, result: String) = Response(status, JsonObject().apply { addProperty("result", result) })

        /** What the page is told for the [body] sent to [path]; null when it was too long. */
        fun answerToBody(path: String, body: String?): Response =
            if (path == MISSING_PATH) list(body?.let(MissingKeysRequest::parse)) else answerTo(path, body?.let(OpenKeyRequest::parse))

        /** Lists the keys of [request] in the IDE; the page is told nothing of the project. */
        private fun list(request: MissingKeysRequest?): Response {
            val project = request?.let { BrowserKeyOpener.projectOf(it.token) } ?: return result(HttpResponseStatus.FORBIDDEN, "refused")
            RuntimeMissingKeys.getInstance(project).report(request.keys)
            return result(HttpResponseStatus.OK, "listed")
        }

        /** What the page is told for [request], sent to [path]. */
        fun answerTo(path: String, request: OpenKeyRequest?): Response = when (path) {
            VALUES_PATH -> responseTo(BrowserKeyEditor.read(request))
            WRITE_PATH -> responseTo(BrowserKeyEditor.write(request))
            else -> when (BrowserKeyOpener.answer(request)) {
                BrowserKeyOpener.Answer.OPENED -> result(HttpResponseStatus.OK, "opened")
                BrowserKeyOpener.Answer.NOT_FOUND -> NOT_FOUND
                BrowserKeyOpener.Answer.REFUSED -> result(HttpResponseStatus.FORBIDDEN, "refused")
                BrowserKeyOpener.Answer.BUSY -> result(HttpResponseStatus.SERVICE_UNAVAILABLE, "busy")
            }
        }

        private fun responseTo(answer: BrowserKeyEditor.Answer): Response = when (answer) {
            is BrowserKeyEditor.Answer.Values -> result(HttpResponseStatus.OK, "values").apply {
                json.addProperty("reference", answer.reference)
                // An array: the order of the locales is the project's.
                json.add("values", JsonArray().apply {
                    answer.values.forEach { (locale, value) ->
                        add(JsonObject().apply {
                            addProperty("locale", locale)
                            addProperty("value", value)
                        })
                    }
                })
            }
            BrowserKeyEditor.Answer.Written -> result(HttpResponseStatus.OK, "written")
            BrowserKeyEditor.Answer.Changed -> result(HttpResponseStatus.CONFLICT, "changed")
            BrowserKeyEditor.Answer.Busy -> result(HttpResponseStatus.SERVICE_UNAVAILABLE, "busy")
            BrowserKeyEditor.Answer.NotFound -> NOT_FOUND
            BrowserKeyEditor.Answer.NotAllowed -> result(HttpResponseStatus.FORBIDDEN, "not allowed")
            BrowserKeyEditor.Answer.Refused -> result(HttpResponseStatus.FORBIDDEN, "refused")
        }
    }
}
