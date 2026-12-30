package dev.rustite

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketplaceTermsAcknowledgementTest {
    @Test
    fun acceptsOnlyTheCurrentVersionWithServerTimestamp() {
        assertTrue(isCurrentMarketplaceTermsAcknowledgement(true, 1L, true))
        assertFalse(isCurrentMarketplaceTermsAcknowledgement(false, 1L, true))
        assertFalse(isCurrentMarketplaceTermsAcknowledgement(null, 1L, true))
        assertFalse(isCurrentMarketplaceTermsAcknowledgement(true, 0L, true))
        assertFalse(isCurrentMarketplaceTermsAcknowledgement(true, 2L, true))
        assertFalse(isCurrentMarketplaceTermsAcknowledgement(true, 1L, false))
    }

    @Test
    fun localPreferenceKeyTracksTheTermsVersion() {
        assertEquals("acknowledged_v1", MARKETPLACE_TOS_LOCAL_ACK_KEY)
    }
}
