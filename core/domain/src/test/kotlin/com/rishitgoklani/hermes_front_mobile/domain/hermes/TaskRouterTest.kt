package com.rishitgoklani.hermes_front_mobile.domain.hermes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskRouterTest {
    private fun route(s: String) = TaskRouter.decide(s).route

    @Test fun quickSingleActionsStayWithLive() {
        listOf("what's the time", "set the volume to 30", "start a timer for five minutes", "what do you see", "hello", "switch to the avatar").forEach { assertEquals(it, Route.Live, route(it)) }
    }
    @Test fun longMultiScreenJobsGoToHermes() {
        listOf("open Chrome and find the best headphones under 2000 and order them", "book a cab to the airport", "order a pizza from Zomato", "research the best laptop for coding and compare prices", "fill out the form on that site").forEach { assertEquals(it, Route.Hermes, route(it)) }
    }
    @Test fun recurringJobsAndMemoryGoToHermes() {
        assertEquals(Route.Hermes, route("remind me every morning to take my vitamins")); assertEquals(Route.Hermes, route("remember that my locker code is 4412"))
        assertTrue("cron" in TaskRouter.decide("run this daily").reason)
    }
    @Test fun aShortChainOfStepsIsStillLive() = assertEquals(Route.Live, route("turn on the torch and then set the brightness to max"))
    @Test fun emptyInputNeedsNothing() = assertEquals(0, TaskRouter.decide("  ").steps)
}
