package org.pingpimp.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.pingpimp.AppEntry

class AppFilterTest {
    private val apps = listOf(
        AppEntry("org.game", "Game", false, null),
        AppEntry("android", "System", true, null),
    )

    @Test
    fun systemAndUserFiltersAreMutuallyExclusive() {
        assertEquals(listOf("android"), filterApps(apps, "", true).map { it.packageName })
        assertEquals(listOf("org.game"), filterApps(apps, "", false).map { it.packageName })
    }

    @Test
    fun searchMatchesLabelAndPackageWithinSelectedCategory() {
        assertEquals(listOf("org.game"), filterApps(apps, " GAME ", false).map { it.packageName })
        assertEquals(listOf("org.game"), filterApps(apps, "ORG.", false).map { it.packageName })
        assertEquals(emptyList<AppEntry>(), filterApps(apps, "game", true))
    }
}
