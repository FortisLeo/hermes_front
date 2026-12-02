package com.rishitgoklani.hermes_front_mobile.domain.hermes

import com.rishitgoklani.hermes_front_mobile.domain.bridge.ActionResult
import com.rishitgoklani.hermes_front_mobile.testing.FakeHermesTaskGateway
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HermesNotSetUpTest {
    @Test fun handingOverATaskSaysPlainlyThatHermesIsNotSetUp() {
        val gateway = FakeHermesTaskGateway()
        val delegate = DelegateToHermes(gateway, CoroutineScope(Dispatchers.Unconfined), unavailable = { "Hermes is not set up." })
        val r = HermesTaskTool.handle(delegate, buildJsonObject { put("task", JsonPrimitive("order tea")) })
        assertEquals(ActionResult.FAILED, r.status); assertEquals("Hermes is not set up.", r.message)
        assertTrue(gateway.calls.isEmpty()); assertTrue(delegate.tasks.value.isEmpty())
    }
}
