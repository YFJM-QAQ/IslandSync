package com.yfjm.islandsync.ui

import com.yfjm.islandsync.SyncHub
import com.yfjm.islandsync.core.SyncObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsuleStateTest {

    @Test
    fun swipeUpdatesSelectionAndSyncHub() {
        val a = SyncObject("m1:a", "media", "m1", 0L, "", "m1")
        val b = SyncObject("m1:b", "media", "m1", 0L, "", "m1")
        val c = SyncObject("m2:c", "media", "m2", 0L, "", "m2")
        CapsuleState.render(listOf(a, b, c))

        assertEquals("m1:a", CapsuleState.state.currentIsland?.id)

        assertTrue(CapsuleState.swipe(1, 1))
        assertEquals("m1:b", CapsuleState.state.currentIsland?.id)
        assertEquals("m1:b", SyncHub.selectedIslandId)

        assertTrue(CapsuleState.swipe(2, 1))
        assertEquals("m2:c", CapsuleState.state.currentIsland?.id)
        assertEquals("m2:c", SyncHub.selectedIslandId)
    }
}
