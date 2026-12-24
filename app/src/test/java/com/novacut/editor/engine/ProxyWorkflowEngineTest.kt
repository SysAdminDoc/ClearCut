package com.novacut.editor.engine

import android.net.FakeUri
import android.net.SecondFakeUri
import com.novacut.editor.engine.ProxyWorkflowEngine.MediaEntry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyWorkflowEngineTest {

    private val original = FakeUri
    private val proxy = SecondFakeUri

    private fun entry(height: Int, proxyReady: Boolean) = MediaEntry(
        originalUri = original,
        proxyUri = if (proxyReady) proxy else null,
        originalWidth = height * 16 / 9,
        originalHeight = height,
        proxyGenerated = proxyReady,
    )

    @Test
    fun previewPlaysTheProxyOnlyForSourcesOver1080pAndExportAlwaysReadsTheOriginal() {
        val uhdWithProxy = entry(2160, proxyReady = true)
        assertSame(proxy, ProxyWorkflowEngine.mediaUriFor(uhdWithProxy, forExport = false))
        assertSame(original, ProxyWorkflowEngine.mediaUriFor(uhdWithProxy, forExport = true))

        // Proxy not rendered yet: preview keeps playing the original.
        assertSame(original, ProxyWorkflowEngine.mediaUriFor(entry(2160, proxyReady = false), forExport = false))
        // 1080p plays directly even if a proxy exists.
        assertSame(original, ProxyWorkflowEngine.mediaUriFor(entry(1080, proxyReady = true), forExport = false))

        // Only sources over 1080p without a proxy are queued for one.
        assertTrue(ProxyWorkflowEngine.wantsProxy(entry(2160, proxyReady = false)))
        assertFalse(ProxyWorkflowEngine.wantsProxy(uhdWithProxy))
        assertFalse(ProxyWorkflowEngine.wantsProxy(entry(1080, proxyReady = false)))
    }
}
