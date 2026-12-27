package com.prudii.mail

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoadableImageTypeTest {
    @Test
    fun aVectorBadgeLoads() {
        assertTrue(loadableImageType("image/svg+xml"))
        assertTrue(loadableImageType("image/png"))
    }

    @Test
    fun otherThingsDoNot() {
        assertFalse(loadableImageType("text/html"))
        assertFalse(loadableImageType("application/pdf"))
    }
}
