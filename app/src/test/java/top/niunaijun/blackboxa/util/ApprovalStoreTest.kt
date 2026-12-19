package top.niunaijun.blackboxa.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalStoreTest {

    @Test
    fun purchaseGuard_blocksCheckoutAndPaymentCards() {
        assertTrue(ApprovalStore.isPurchaseCard("Approve at checkout instead for this order"))
        assertTrue(ApprovalStore.isPurchaseCard("Confirm the payment to continue"))
        assertTrue(ApprovalStore.isPurchaseCard("Setujui saat checkout untuk pesanan ini"))
        assertTrue(ApprovalStore.isPurchaseCard("Total harga: Rp 150.000"))
        assertTrue(ApprovalStore.isPurchaseCard("Link will create a virtual card for this purchase"))
    }

    @Test
    fun purchaseGuard_allowsNormalAgentActions() {
        assertFalse(ApprovalStore.isPurchaseCard("Muse needs approval to open https://github.com in cloud browser"))
        assertFalse(ApprovalStore.isPurchaseCard("Allow once to read file README.md"))
        assertFalse(ApprovalStore.isPurchaseCard("Muse memerlukan persetujuan untuk membuka situs berita"))
    }

    @Test
    fun trustedRules_parsesAndMatchesDomainsAndKeywords() {
        val rules = "github.com, google.com\nread file; cloud browser"
        assertTrue(ApprovalStore.matchesTrustedRule("Visit https://github.com/h4rcakedv/muse2gate", rules))
        assertTrue(ApprovalStore.matchesTrustedRule("Agent wants to use cloud browser", rules))
        assertFalse(ApprovalStore.matchesTrustedRule("Agent wants to run bash rm -rf", rules))
        assertFalse(ApprovalStore.matchesTrustedRule("Anything", ""))
    }

    @Test
    fun classify_detectsMuseCategoriesEnAndId() {
        assertEquals(ApprovalType.SHELL, ApprovalStore.classify("Run command in sandbox terminal"))
        assertEquals(ApprovalType.FILE, ApprovalStore.classify("Read file notes.txt from folder"))
        assertEquals(ApprovalType.BROWSER, ApprovalStore.classify("Open cloud browser to visit muse.ai"))
        assertEquals(ApprovalType.OTHER, ApprovalStore.classify("Muse memerlukan persetujuan konektor"))
    }
}
