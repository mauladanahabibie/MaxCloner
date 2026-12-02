package top.niunaijun.blackboxa.view.bubble

import java.util.Locale
import top.niunaijun.blackboxa.bean.AppInfo

/** Pure layout and clone-ordering helpers for the Floating Quick-Switcher Bubble. */
object FloatingBubbleHelper {

    fun computeEdgeSnapX(
        currentX: Int,
        bubbleWidth: Int,
        screenWidth: Int,
        marginPx: Int = 8
    ): Int {
        val maxLeft = (screenWidth - bubbleWidth - marginPx).coerceAtLeast(marginPx)
        val centerX = currentX + bubbleWidth / 2
        return if (centerX < screenWidth / 2) marginPx else maxLeft
    }

    fun clampBubbleY(
        currentY: Int,
        bubbleHeight: Int,
        screenHeight: Int,
        minTopPx: Int = 64,
        bottomMarginPx: Int = 48
    ): Int {
        val maxY = (screenHeight - bubbleHeight - bottomMarginPx).coerceAtLeast(minTopPx)
        return currentY.coerceIn(minTopPx, maxY)
    }

    /** Places most recently launched clones first so switching between active clones is 1 tap. */
    fun sortClonesForQuickSwitch(
        clones: List<AppInfo>,
        recentPairs: List<Pair<Int, String>>
    ): List<AppInfo> {
        if (clones.isEmpty() || recentPairs.isEmpty()) {
            return clones.sortedWith(
                compareBy<AppInfo> { it.name.lowercase(Locale.getDefault()) }
                    .thenBy { it.userId }
            )
        }
        val recencyRank = HashMap<Pair<Int, String>, Int>(recentPairs.size)
        recentPairs.forEachIndexed { idx, pair ->
            recencyRank.putIfAbsent(pair, idx)
        }
        return clones.sortedWith(
            compareBy<AppInfo> { recencyRank[it.userId to it.packageName] ?: Int.MAX_VALUE }
                .thenBy { it.name.lowercase(Locale.getDefault()) }
                .thenBy { it.userId }
        )
    }
}
