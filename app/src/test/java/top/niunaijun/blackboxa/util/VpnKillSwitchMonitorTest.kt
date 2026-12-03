package top.niunaijun.blackboxa.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnKillSwitchMonitorTest {

    @Test
    fun shouldBlockTraffic_blocksOnlyWhenVpnRequiredAndDisconnected() {
        assertTrue(VpnKillSwitchMonitor.shouldBlockTraffic(requireVpn = true, isVpnActive = false))
        assertFalse(VpnKillSwitchMonitor.shouldBlockTraffic(requireVpn = true, isVpnActive = true))
        assertFalse(VpnKillSwitchMonitor.shouldBlockTraffic(requireVpn = false, isVpnActive = false))
        assertFalse(VpnKillSwitchMonitor.shouldBlockTraffic(requireVpn = false, isVpnActive = true))
    }

    @Test
    fun findGuardedClones_returnsOnlyClonesWithVpnGuardEnabled() {
        val installed = listOf(
            0 to "com.instagram.android",
            1 to "com.instagram.android",
            0 to "com.whatsapp",
            2 to "com.shopee.id"
        )
        val guardedSet = setOf(1 to "com.instagram.android", 2 to "com.shopee.id")
        val result = VpnKillSwitchMonitor.findGuardedClones(installed) { uid, pkg ->
            (uid to pkg) in guardedSet
        }
        assertEquals(
            listOf(1 to "com.instagram.android", 2 to "com.shopee.id"),
            result
        )
    }
}
