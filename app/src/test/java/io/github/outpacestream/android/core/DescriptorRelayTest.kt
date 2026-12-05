package io.github.outpacestream.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DescriptorRelayTest {
    private val url = "https://relay.example.invalid:8443/descriptors"
    private val token = "synthetic-bearer+/=="

    @Test fun acceptsHttpsAndLoopbackHttp() {
        assertEquals(url, DescriptorRelay.parse("  $url  ", "")?.url)
        for (address in listOf("http://localhost:8653", "http://127.5.6.7", "http://[::1]:8653", "http://[0:0:0:0:0:0:0:1]")) {
            assertNotNull(address, DescriptorRelay.parse(address, ""))
        }
    }

    @Test fun rejectsUrlsThatCouldBeRejectedByTheEngineOrChangeResolverOptions() {
        for (address in listOf(
            "http://relay.example.invalid", "http://192.0.2.1:8653", "http://[::ffff:127.0.0.1]",
            "http://127.0.0.1.example.invalid", "http://127.0.0.999", "http://127.0.0.01",
            "https://relay.example.invalid:", "https://relay.example.invalid:0", "https://relay.example.invalid:65536",
            "$url?a=b", "$url#fragment", "$url trust=none", "$url,https://other.example.invalid",
            "https://user:pass@relay.example.invalid", "file:///local", "relay.example.invalid",
        )) {
            assertNull(address, DescriptorRelay.parse(address, ""))
        }
    }

    @Test fun validatesAndRedactsTheOptionalBearerToken() {
        val relay = checkNotNull(DescriptorRelay.parse(url, token))
        assertFalse(relay.toString().contains(token))
        assertFalse(EngineSettings(descriptorRelay = relay).toString().contains(token))
        for (invalid in listOf("short", "a".repeat(513), "=".repeat(16), "abcd=efghijklmnop", " $token", "$token\n")) {
            assertNull(DescriptorRelay.parse(url, invalid))
        }
    }

    @Test fun acceptsHttpsForPublicAndPrivateIpLiterals() {
        for (host in listOf("127.0.0.1", "192.168.10.2", "100.64.1.2", "8.8.8.8", "[::1]", "[fd00::1]", "[::ffff:192.168.10.2]")) {
            assertNotNull(host, DescriptorRelay.parse("https://$host", ""))
        }
    }

    @Test fun rejectsHttpsAddressesTheEngineWillNotStartWith() {
        for (host in listOf(
            "0.0.0.0", "169.254.1.1", "192.0.2.1", "198.51.100.1", "203.0.113.1", "255.255.255.255", "224.0.0.1",
            "[::]", "[fe80::1]", "[ff02::1]", "[::ffff:169.254.1.1]", "[::ffff:192.0.2.1]", "0xc0000201",
        )) {
            assertNull(host, DescriptorRelay.parse("https://$host", ""))
        }
        assertNull(DescriptorRelay.parse("$url/" + "a".repeat(8192), ""))
    }

    @Test fun passesTheTokenSeparatelyOnlyOnSupportedEngines() {
        val relay = checkNotNull(DescriptorRelay.parse(url, token))
        val settings = EngineSettings(descriptorRelay = relay)
        val older = settings.env("data", "cache", resolverSupported = EngineSettings.resolverSupported("1.4.0"))
        assertNull(older["OUTPACE_RESOLVERS"])
        assertFalse(older.values.contains(token))

        assertTrue(EngineSettings.resolverSupported("1.5.0"))
        val supported = settings.env("data", "cache", resolverSupported = true)
        assertEquals("$url token-env=OUTPACE_ANDROID_RELAY_TOKEN", supported["OUTPACE_RESOLVERS"])
        assertEquals(token, supported["OUTPACE_ANDROID_RELAY_TOKEN"])

        val anonymous = EngineSettings(descriptorRelay = DescriptorRelay.parse(url, "")).env("data", "cache", resolverSupported = true)
        assertEquals(url, anonymous["OUTPACE_RESOLVERS"])
        assertNull(anonymous["OUTPACE_ANDROID_RELAY_TOKEN"])

        val disabled = EngineSettings().env("data", "cache", resolverSupported = true)
        assertNull(disabled["OUTPACE_RESOLVERS"])
        assertNull(disabled["OUTPACE_ANDROID_RELAY_TOKEN"])
    }
}
