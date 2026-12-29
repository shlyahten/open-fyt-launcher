package com.android.launcher9

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangelogDialogTest {

    @Test
    fun freshInstallDoesNotShowChangelog() {
        assertFalse(
            ChangelogDialog.shouldShow(
                savedVersionCode = -1,
                currentVersionCode = 11,
                onboardingDone = false,
            )
        )
    }

    @Test
    fun upgradeFromPreChangelogVersionShowsChangelog() {
        assertTrue(
            ChangelogDialog.shouldShow(
                savedVersionCode = -1,
                currentVersionCode = 11,
                onboardingDone = true,
            )
        )
    }

    @Test
    fun upgradeFromOlderVersionShowsChangelog() {
        assertTrue(
            ChangelogDialog.shouldShow(
                savedVersionCode = 10,
                currentVersionCode = 11,
                onboardingDone = true,
            )
        )
    }

    @Test
    fun sameVersionDoesNotShowChangelog() {
        assertFalse(
            ChangelogDialog.shouldShow(
                savedVersionCode = 11,
                currentVersionCode = 11,
                onboardingDone = true,
            )
        )
    }
}
