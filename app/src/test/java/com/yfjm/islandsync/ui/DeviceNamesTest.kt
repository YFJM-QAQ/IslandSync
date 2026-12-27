package com.yfjm.islandsync.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceNamesTest {

    @Test
    fun codeNameFallsBackToTable() {
        assertEquals("Redmi K70 Pro", DeviceNames.of("23117RK66C-1234", "23117RK66C"))
    }

    @Test
    fun realNameIsKept() {
        assertEquals("Redmi K70 Pro", DeviceNames.of("23117RK66C-1234", "Redmi K70 Pro"))
    }

    @Test
    fun emptyNameUsesTable() {
        assertEquals("Redmi K70 Pro", DeviceNames.of("23117RK66C-1234", null))
    }

    @Test
    fun unknownModelKeepsPeerName() {
        assertEquals("DESKTOP-ABC123", DeviceNames.of("PC-1a2b", "DESKTOP-ABC123"))
    }
}
