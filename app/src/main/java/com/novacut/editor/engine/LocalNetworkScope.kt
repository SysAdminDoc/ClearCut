package com.novacut.editor.engine

/**
 * Network scope of a destination URL, as Android 16's local network protection sees it.
 * LAN and multicast hosts (an OBS box, a hardware encoder, an NDI source on the same
 * Wi-Fi) need the local network permission; public internet egress and loopback don't.
 * A pure URL inspection, so the streaming preview build's permission contract can be
 * checked without any streaming backend.
 */
enum class LocalNetworkScope {
    /** Public internet host, no local network gate. */
    PUBLIC_INTERNET,
    /** RFC 1918 LAN host, gated on Android 16+. */
    LOCAL_LAN,
    /** Multicast group, gated on Android 16+. */
    MULTICAST,
    /** Loopback or localhost, gated only on hardened profiles. */
    LOOPBACK;

    companion object {
        /** [PUBLIC_INTERNET] when the host is missing or can't be parsed. */
        fun classify(url: String): LocalNetworkScope {
            val host = extractHost(url) ?: return PUBLIC_INTERNET
            val lower = host.lowercase()
            if (lower == "localhost" || lower == "ip6-localhost") return LOOPBACK
            val octets = lower.split('.').mapNotNull { it.toIntOrNull() }
            if (octets.size == 4 && octets.all { it in 0..255 }) {
                val a = octets[0]
                val b = octets[1]
                return when {
                    a == 127 -> LOOPBACK
                    a == 10 -> LOCAL_LAN                      // 10.0.0.0/8
                    a == 172 && b in 16..31 -> LOCAL_LAN      // 172.16.0.0/12
                    a == 192 && b == 168 -> LOCAL_LAN         // 192.168.0.0/16
                    a == 169 && b == 254 -> LOCAL_LAN         // 169.254.0.0/16 link-local
                    a in 224..239 -> MULTICAST                // 224.0.0.0/4
                    else -> PUBLIC_INTERNET
                }
            }
            // IPv6 loopback, link-local, unique local and multicast (cheap prefix checks, no full parser).
            if (lower == "::1" || lower == "[::1]") return LOOPBACK
            if (lower.startsWith("fe80:") || lower.startsWith("[fe80:")) return LOCAL_LAN
            if (lower.startsWith("fc") || lower.startsWith("fd") ||
                lower.startsWith("[fc") || lower.startsWith("[fd")
            ) {
                return LOCAL_LAN                              // fc00::/7 unique local
            }
            if (lower.startsWith("ff") || lower.startsWith("[ff")) return MULTICAST
            if (lower.endsWith(".local")) return LOCAL_LAN    // mDNS
            return PUBLIC_INTERNET
        }

        private fun extractHost(url: String): String? {
            val trimmed = url.trim()
            val schemeEnd = trimmed.indexOf("://")
            if (schemeEnd <= 0) return null
            val rest = trimmed.substring(schemeEnd + 3)
            if (rest.isEmpty()) return null
            val pathStart = rest.indexOfAny(charArrayOf('/', '?', '#'))
            val authority = if (pathStart >= 0) rest.substring(0, pathStart) else rest
            if (authority.isEmpty()) return null
            val at = authority.lastIndexOf('@')
            val hostPort = if (at >= 0) authority.substring(at + 1) else authority
            if (hostPort.isEmpty()) return null
            // Strip an optional port, keeping IPv6 brackets intact.
            return if (hostPort.startsWith("[")) {
                val close = hostPort.indexOf(']')
                if (close < 0) hostPort else hostPort.substring(0, close + 1)
            } else {
                val colon = hostPort.indexOf(':')
                if (colon < 0) hostPort else hostPort.substring(0, colon)
            }
        }
    }
}
