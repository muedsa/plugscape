package com.muedsa.plugscape.plugin.runtime.update

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SemVerTest {

    @Test
    fun ordersVersions() {
        assertTrue(SemVer.parse("1.0.0")!! < SemVer.parse("1.0.1")!!)
        assertTrue(SemVer.parse("1.0.1")!! < SemVer.parse("1.1.0")!!)
        assertTrue(SemVer.parse("1.9.9")!! < SemVer.parse("2.0.0")!!)
        assertTrue(SemVer.parse("1.0.0-alpha")!! < SemVer.parse("1.0.0-beta")!!)
        assertTrue(SemVer.parse("1.0.0-beta")!! < SemVer.parse("1.0.0")!!)
        assertTrue(SemVer.parse("1.0.0-alpha.1")!! < SemVer.parse("1.0.0-alpha.2")!!)
        assertTrue(SemVer.parse("1.0.0-alpha.1")!! < SemVer.parse("1.0.0-alpha.beta")!!)
        assertEquals(0, SemVer.parse("1.0.0+build.1")!!.compareTo(SemVer.parse("1.0.0")!!))
    }

    @Test
    fun rejectsInvalid() {
        assertNull(SemVer.parse("1.0"))
        assertNull(SemVer.parse("v1.0.0.0"))
        assertNull(SemVer.parse("1.0.0-"))
    }
}
