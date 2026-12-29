package com.android.launcher9

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun normalizeVersionStripsPrefixAndSuffix() {
        assertEquals("0.6.2", normalizeVersion("v0.6.2"))
        assertEquals("1.2.3", normalizeVersion(" V1.2.3-beta.1+build42 "))
        assertEquals("2.0", normalizeVersion("2.0"))
    }

    @Test
    fun isNewerVersionComparesSemverParts() {
        assertTrue(isNewerVersion("v0.6.2", "0.6.1"))
        assertTrue(isNewerVersion("0.7", "0.6.9"))
        assertTrue(isNewerVersion("1.0.0", "0.99.99"))
        assertTrue(isNewerVersion("0.6.1.1", "0.6.1"))

        assertFalse(isNewerVersion("0.6.1", "0.6.1"))
        assertFalse(isNewerVersion("v0.6.1", "0.6.1"))
        assertFalse(isNewerVersion("0.6.0", "0.6.1"))
        assertFalse(isNewerVersion("0.5.9", "0.6.1"))
        assertFalse(isNewerVersion("nightly", "0.6.1"))
        assertFalse(isNewerVersion("", "0.6.1"))
    }
}
