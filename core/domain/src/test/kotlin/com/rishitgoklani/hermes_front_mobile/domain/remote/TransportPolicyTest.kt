package com.rishitgoklani.hermes_front_mobile.domain.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TransportPolicyTest {
    private fun check(url: String, private: Boolean = false) = TransportPolicy.check(url, private)

    @Test fun tlsIsAllowedAnywhere() {
        assertEquals(TransportVerdict.Secure, check("https://hermes.example.com:8642"))
        assertEquals(TransportVerdict.Secure, check("wss://hermes.example.com/relay"))
    }

    @Test fun cleartextToLoopbackStaysAllowed() {
        listOf("http://127.0.0.1:8642", "http://localhost:8642", "ws://127.0.0.1:8644", "http://[::1]:8642").forEach { assertEquals(it, TransportVerdict.LoopbackCleartext, check(it)) }
    }

    @Test fun cleartextToAPrivateAddressNeedsTheSwitch() {
        listOf("http://192.168.1.20:8642", "ws://10.0.0.5:8644", "http://172.16.0.1", "ws://100.101.102.103:8644", "http://169.254.1.1", "http://[fd12:3456::1]:8642").forEach {
            assertFalse(it, check(it).allowed)
            assertEquals(it, TransportVerdict.PrivateCleartext, check(it, private = true))
        }
    }

    @Test fun cleartextToPublicAddressesAndNamesIsAlwaysRefused() {
        listOf("http://8.8.8.8", "ws://hermes.example.com", "http://nas.local", "http://172.32.0.1", "http://100.128.0.1", "http://192.169.0.1", "http://2001:db8::1").forEach {
            assertFalse(it, check(it, private = true).allowed)
        }
    }

    @Test fun lookAlikeAddressesAreNotTreatedAsLocal() {
        listOf("127.0.0.1.evil.example", "10.example.com", "192.168.1.1.nip.io", "0177.0.0.1", "127.1", "010.0.0.1", "fdfd.example.com").forEach {
            assertEquals(it, HostScope.Other, TransportPolicy.scope(it))
        }
    }

    @Test fun otherSchemesCredentialsInTheUrlAndRubbishAreRefused() {
        assertFalse(check("ftp://127.0.0.1").allowed)
        assertFalse(check("https://user:pass@hermes.example.com").allowed)
        assertFalse(check("hermes.example.com").allowed)
        assertFalse(check("").allowed)
        assertFalse(TransportPolicy.check("https://x.example.com", false, setOf("wss", "ws")).allowed)
    }

    @Test fun theRefusalSaysWhatToDo() {
        val r = check("http://192.168.1.20") as TransportVerdict.Refused
        assertTrue(r.reason, "https://" in r.reason && "private network" in r.reason)
    }
}
