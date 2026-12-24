package com.prudii.mail.reader

import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Loads mails into a real WebView, the way [MailWeb] does, and reads back what the page shows. */
class MailWebDeviceTest {
    // A 1x1 picture.
    private val png = android.util.Base64.decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
        android.util.Base64.DEFAULT,
    )
    private val remoteAsked = mutableListOf<String>()

    private fun policy() = WebPolicy(
        { if (it == "0") ByteArrayInputStream(png) else null },
        { url -> remoteAsked += url; null },
    )

    /** Loads [html], waits for the page to be drawn, then evaluates [js] in it. */
    private fun show(html: String, js: String): String {
        val instr = InstrumentationRegistry.getInstrumentation()
        var result = ""
        val done = CountDownLatch(1)
        instr.runOnMainSync {
            val web: WebView = newWeb(ApplicationProvider.getApplicationContext(), policy(), {}, {})!!
            web.settings.javaScriptEnabled = true // only to read the page back in the test
            web.webViewClient = object : android.webkit.WebViewClient() {
                private val inner = web.webViewClient
                override fun shouldInterceptRequest(view: WebView, request: android.webkit.WebResourceRequest) =
                    inner.shouldInterceptRequest(view, request)

                override fun onReceivedHttpError(view: WebView, request: android.webkit.WebResourceRequest, errorResponse: android.webkit.WebResourceResponse) {
                    if (request.isForMainFrame) { result = "main frame answered ${errorResponse.statusCode}"; done.countDown() }
                }

                override fun onReceivedError(view: WebView, request: android.webkit.WebResourceRequest, error: android.webkit.WebResourceError) {
                    if (request.isForMainFrame) { result = "main frame error ${error.description}"; done.countDown() }
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    // Give the picture a moment to arrive.
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                        { view.evaluateJavascript(js) { result = it; done.countDown() } },
                        1000,
                    )
                }
            }
            loadMail(web, html)
        }
        assertTrue("page did not load", done.await(20, TimeUnit.SECONDS))
        return result
    }

    @Test fun htmlMailIsShown() {
        assertEquals("\"Hallo Welt\"", show("<p>Hallo <b>Welt</b></p>", "document.body.innerText.trim()"))
    }

    @Test fun plainTextMailIsShown() {
        assertEquals("\"Nur Text\"", show("<pre>Nur Text</pre>", "document.body.innerText.trim()"))
    }

    @Test fun cidPictureIsLoaded() {
        val html = "<img id=i src=\"${inlineUrl(0)}\">"
        assertEquals("1", show(html, "String(document.getElementById('i').naturalWidth)").trim('"'))
    }

    @Test fun outsidePictureStaysBlocked() {
        val width = show("<img id=i src=\"https://pics.example.test/a.png\">", "String(document.getElementById('i').naturalWidth)")
        assertEquals("0", width.trim('"'))
        // The page may only ask the policy, which asks the (refusing) bridge; nothing goes out by itself.
        assertTrue(remoteAsked.all { it.startsWith("https://pics.example.test/") })
    }
}
