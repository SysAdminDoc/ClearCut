package com.novacut.editor.engine

import com.novacut.editor.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class LocalNetworkScopeTest {

    @Test
    fun publicHostnamesArePublicInternet() {
        listOf(
            "rtmp://live.twitch.tv/app/streamkey",
            "rtmps://a.rtmp.youtube.com/live2/streamkey",
            "srt://ingest.example.com:9999?streamid=foo",
        ).forEach { assertEquals(it, LocalNetworkScope.PUBLIC_INTERNET, LocalNetworkScope.classify(it)) }
    }

    @Test
    fun privateBlocksLinkLocalMdnsAndUserInfoAreLocalLan() {
        listOf(
            "rtmp://10.0.0.5/app",
            "rtmp://10.255.255.254/app",
            "rtmp://172.16.0.10/app",
            "rtmp://172.31.255.254/app",
            "rtmp://192.168.1.42/app",
            "rtmp://192.168.0.1/app",
            "rtsp://169.254.1.2/stream",
            "rtmp://[fe80::1]:1935/app",
            "rtmp://[fd00::1]:1935/app",
            "rtmp://stream.local/app",
            "rtmp://user:pass@192.168.5.10:1935/app",
        ).forEach { assertEquals(it, LocalNetworkScope.LOCAL_LAN, LocalNetworkScope.classify(it)) }
    }

    @Test
    fun multicastLoopbackAndMalformedUrls() {
        listOf("rist://224.0.0.1:5000", "rist://239.255.255.250:1900", "rist://[ff02::1]:5000")
            .forEach { assertEquals(it, LocalNetworkScope.MULTICAST, LocalNetworkScope.classify(it)) }
        listOf("rtmp://localhost:1935/app", "rtmp://127.0.0.1:1935/app", "rtmp://[::1]:1935/app")
            .forEach { assertEquals(it, LocalNetworkScope.LOOPBACK, LocalNetworkScope.classify(it)) }
        listOf("not-a-url", "rtmp:///app")
            .forEach { assertEquals(it, LocalNetworkScope.PUBLIC_INTERNET, LocalNetworkScope.classify(it)) }
    }

    @Test
    fun normalBuildKeepsLanStreamingOff() {
        val decision = LocalNetworkPermissionPolicy.evaluate(
            scope = LocalNetworkScope.classify("rtmp://192.168.1.5/app"),
            runtimeSdkInt = 37,
            targetSdkInt = 37,
            permissionGranted = false,
            permissionDenied = false,
            featureEnabled = BuildConfig.LOCAL_NETWORK_STREAMING_ENABLED,
        )

        assertEquals(LocalNetworkPermissionPolicy.GateState.FEATURE_DISABLED, decision.gateState)
        assertNull(decision.permissionName)
        assertFalse(decision.canAttemptConnection)
    }
}
