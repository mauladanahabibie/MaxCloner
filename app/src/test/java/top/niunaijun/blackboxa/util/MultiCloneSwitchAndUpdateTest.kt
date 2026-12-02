package top.niunaijun.blackboxa.util

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import top.niunaijun.blackbox.core.system.am.ActivityStack
import top.niunaijun.blackbox.core.system.pm.Settings
import top.niunaijun.blackbox.core.system.user.BUserHandle

class MultiCloneSwitchAndUpdateTest {

    @Test
    fun buidCalculation_keepsSamePackageSeparatedAcrossUsers() {
        val appId = 10042
        val buidUser0 = BUserHandle.getUid(0, appId)
        val buidUser1 = BUserHandle.getUid(1, appId)
        val buidUser2 = BUserHandle.getUid(2, appId)

        assertNotEquals(buidUser0, buidUser1)
        assertNotEquals(buidUser1, buidUser2)
        assertEquals(appId, BUserHandle.getAppId(buidUser0))
        assertEquals(appId, BUserHandle.getAppId(buidUser1))
        assertEquals(appId, BUserHandle.getAppId(buidUser2))
        assertEquals(0, BUserHandle.getUserId(buidUser0))
        assertEquals(1, BUserHandle.getUserId(buidUser1))
        assertEquals(2, BUserHandle.getUserId(buidUser2))
    }

    @Test
    fun isolatedLaunchIdentity_neverCollidesAcrossSamePackageUsers() {
        val uri0 = ActivityStack.buildIsolatedLaunchUriString(0, "com.muse.app", 0)
        val uri1 = ActivityStack.buildIsolatedLaunchUriString(1, "com.muse.app", 1)
        assertNotEquals(uri0, uri1)
        assertTrue(uri0.startsWith("maxcloner://instance/0/com.muse.app/"))
        assertTrue(uri1.startsWith("maxcloner://instance/1/com.muse.app/"))

        val actionA = ActivityStack.buildIsolatedLaunchAction(0, 0, 100L)
        val actionB = ActivityStack.buildIsolatedLaunchAction(1, 1, 101L)
        assertNotEquals(actionA, actionB)
    }

    @Test
    fun shouldSyncSystemValues_detectsPathVersionAndSplitChanges() {
        val base = "/data/app/~~old==/com.app/base.apk"
        val splits = arrayOf("/data/app/~~old==/com.app/split_config.arm64_v8a.apk")

        assertFalse(
            Settings.shouldSyncSystemValues(
                base, base,
                100, 100,
                "1.0", "1.0",
                splits, splits.clone()
            )
        )

        // Play Store moves base.apk to a new randomized folder even on same version
        assertTrue(
            Settings.shouldSyncSystemValues(
                "/data/app/~~new==/com.app/base.apk", base,
                100, 100,
                "1.0", "1.0",
                splits, splits
            )
        )

        // Version code bumped
        assertTrue(
            Settings.shouldSyncSystemValues(
                base, base,
                101, 100,
                "1.0", "1.0",
                splits, splits
            )
        )

        // Split APKs changed (e.g. dynamic feature or density split added)
        assertTrue(
            Settings.shouldSyncSystemValues(
                base, base,
                100, 100,
                "1.0", "1.0",
                splits + "/data/app/~~old==/com.app/split_xxhdpi.apk",
                splits
            )
        )
    }

    @Test
    fun bcoreManifest_isolatesAllProxyTaskAffinitiesAndLauncherActivity() {
        val candidates = listOf(
            File("../Bcore/src/main/AndroidManifest.xml"),
            File("Bcore/src/main/AndroidManifest.xml")
        )
        val manifestFile = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate Bcore AndroidManifest.xml from ${File(".").absolutePath}")

        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)
        val activities = doc.getElementsByTagName("activity")
        val proxyAffinities = mutableMapOf<String, String>()
        val transparentAffinities = mutableMapOf<String, String>()
        var launcherMode: String? = null
        var launcherNoHistory: String? = null
        var launcherAffinity: String? = null

        for (i in 0 until activities.length) {
            val node = activities.item(i)
            val attrs = node.attributes ?: continue
            val name = attrs.getNamedItem("android:name")?.nodeValue ?: continue
            val affinity = attrs.getNamedItem("android:taskAffinity")?.nodeValue

            when {
                name == ".app.LauncherActivity" -> {
                    launcherMode = attrs.getNamedItem("android:launchMode")?.nodeValue
                    launcherNoHistory = attrs.getNamedItem("android:noHistory")?.nodeValue
                    launcherAffinity = affinity
                }
                name.startsWith(".proxy.ProxyActivity\$P") -> {
                    proxyAffinities[name] = affinity.orEmpty()
                }
                name.startsWith(".proxy.TransparentProxyActivity\$P") -> {
                    transparentAffinities[name] = affinity.orEmpty()
                }
            }
        }

        assertEquals("singleInstance", launcherMode)
        assertEquals("true", launcherNoHistory)
        assertEquals("top.niunaijun.blackbox.launcher", launcherAffinity)

        assertEquals(50, proxyAffinities.size)
        assertEquals(50, proxyAffinities.values.toSet().size)
        assertEquals(50, transparentAffinities.size)
        assertEquals(50, transparentAffinities.values.toSet().size)
        assertFalse(proxyAffinities.values.any { it == "top.niunaijun.blackbox.task_affinity" })
    }
}
