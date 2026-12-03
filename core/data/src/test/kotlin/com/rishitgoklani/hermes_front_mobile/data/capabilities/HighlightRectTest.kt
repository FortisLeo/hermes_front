package com.rishitgoklani.hermes_front_mobile.data.capabilities

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class HighlightRectTest {
    @Test fun aPointWithoutASizeIsTheCentreOfTheBox() = assertArrayEquals(intArrayOf(800, 150, 1000, 250), highlightRect(900, 200, null, null))
    @Test fun withASizeThePointIsTheCorner() {
        assertArrayEquals(intArrayOf(10, 20, 40, 60), highlightRect(10, 20, 30, 40))
        assertArrayEquals(intArrayOf(10, 20, 40, 120), highlightRect(10, 20, 30, null))
    }
}
