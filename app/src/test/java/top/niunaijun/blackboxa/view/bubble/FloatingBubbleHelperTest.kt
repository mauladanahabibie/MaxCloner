package top.niunaijun.blackboxa.view.bubble

import org.junit.Assert.assertEquals
import org.junit.Test
import top.niunaijun.blackboxa.bean.AppInfo

class FloatingBubbleHelperTest {

    @Test
    fun computeEdgeSnapX_snapsToNearestHorizontalEdge() {
        assertEquals(8, FloatingBubbleHelper.computeEdgeSnapX(currentX = 120, bubbleWidth = 100, screenWidth = 1080, marginPx = 8))
        assertEquals(972, FloatingBubbleHelper.computeEdgeSnapX(currentX = 720, bubbleWidth = 100, screenWidth = 1080, marginPx = 8))
    }

    @Test
    fun clampBubbleY_respectsScreenTopAndBottomBounds() {
        assertEquals(64, FloatingBubbleHelper.clampBubbleY(currentY = -50, bubbleHeight = 100, screenHeight = 2000))
        assertEquals(1852, FloatingBubbleHelper.clampBubbleY(currentY = 2500, bubbleHeight = 100, screenHeight = 2000))
        assertEquals(500, FloatingBubbleHelper.clampBubbleY(currentY = 500, bubbleHeight = 100, screenHeight = 2000))
    }

    @Test
    fun sortClonesForQuickSwitch_prioritizesRecentClonesForInstantSwitch() {
        val cloneA = AppInfo("Muse", null, "com.muse", "", false, userId = 0, cloneIndex = 1, totalClones = 2)
        val cloneB = AppInfo("Muse", null, "com.muse", "", false, userId = 1, cloneIndex = 2, totalClones = 2)
        val cloneOther = AppInfo("Alpha", null, "com.alpha", "", false, userId = 0, cloneIndex = 1, totalClones = 1)

        val sorted = FloatingBubbleHelper.sortClonesForQuickSwitch(
            clones = listOf(cloneOther, cloneA, cloneB),
            recentPairs = listOf(1 to "com.muse", 0 to "com.muse")
        )

        assertEquals(listOf(cloneB, cloneA, cloneOther), sorted)
    }
}
