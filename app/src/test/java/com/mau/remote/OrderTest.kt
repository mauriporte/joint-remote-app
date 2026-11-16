package com.mau.remote

import org.junit.Assert.assertEquals
import org.junit.Test

class OrderTest {
    private val ids = listOf("a", "b", "c", "d")

    @Test fun movingDownLandsAfterTheTarget() = assertEquals(listOf("b", "c", "a", "d"), Me.moved(ids, "a", "c"))
    @Test fun movingUpLandsBeforeTheTarget() = assertEquals(listOf("a", "d", "b", "c"), Me.moved(ids, "d", "b"))
    @Test fun ontoItselfOrUnknownChangesNothing() {
        assertEquals(ids, Me.moved(ids, "b", "b"))
        assertEquals(ids, Me.moved(ids, "x", "b"))
    }
}
