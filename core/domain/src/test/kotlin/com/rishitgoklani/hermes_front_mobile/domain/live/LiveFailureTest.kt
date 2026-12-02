package com.rishitgoklani.hermes_front_mobile.domain.live

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveFailureTest {
    private fun kind(r: String?) = LiveFailure.classify(r).kind
    @Test fun badKeysAreAuthAndNotRetryable() { assertEquals(LiveFailureKind.Auth, kind("HTTP 403 Forbidden")); assertEquals(LiveFailureKind.Auth, kind("API key not valid. Please pass a valid API key.")); assertFalse(LiveFailureKind.Auth.retryable) }
    @Test fun rateLimitsAreQuota() { assertEquals(LiveFailureKind.Quota, kind("HTTP 429 Too Many Requests")); assertEquals(LiveFailureKind.Quota, kind("RESOURCE_EXHAUSTED: quota")) }
    @Test fun unknownModelsAreModel() = assertEquals(LiveFailureKind.Model, kind("models/gemini-x is not found for API version v1beta"))
    @Test fun networkProblemsAreRetryable() { assertEquals(LiveFailureKind.Network, kind("Unable to resolve host \"generativelanguage.googleapis.com\"")); assertEquals(LiveFailureKind.Network, kind("Gemini Live did not answer in time")); assertTrue(LiveFailureKind.Network.retryable) }
    @Test fun anythingElseKeepsTheServersWordsAndBlankGetsAGenericLine() { assertEquals("Stopped: boom", LiveFailure.classify("boom").notice); assertEquals("Stopped: connection problem", LiveFailure.classify(null).notice) }
}
