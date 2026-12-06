package com.bd2toolsbox.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ShizukuOwnershipPolicyTest {
    private val gameUid = 10123

    @Test fun matchingUidKeepsEveryPermissionModeForRootAndShell() {
        for (processUid in listOf(0, 2000)) {
            for (mode in listOf(0, 0x81b0, 0x8180, 0x41c0, 0x41e8, 0xffff)) {
                assertSame(PostChownAction.KeepAsIs, decidePostChownAction(processUid, gameUid, gameUid, mode))
            }
        }
    }

    @Test fun shellOwnedFilesBecomeReadableWithoutLosingExistingWritePermissions() {
        assertEquals(
            PostChownAction.EnsureReadableByGame(0b110_110_100, false),
            decidePostChownAction(2000, gameUid, 2000, 0x81b0),
        )
        assertEquals(
            PostChownAction.EnsureReadableByGame(0b110_100_100, false),
            decidePostChownAction(2000, gameUid, 2000, 0x8180),
        )
    }

    @Test fun shellOwnedDirectoriesBecomeReadableAndTraversable() {
        for (mode in listOf(0x41c0, 0x41e8)) {
            assertEquals(
                PostChownAction.EnsureReadableByGame(0b111_101_101, true),
                decidePostChownAction(2000, gameUid, 2000, mode),
            )
        }
    }

    @Test fun rootMustFailWhenOwnershipWasNotPreserved() {
        for (mode in listOf(0x81b0, 0x41c0)) {
            assertSame(PostChownAction.Fail, decidePostChownAction(0, gameUid, 2000, mode))
        }
    }
}
