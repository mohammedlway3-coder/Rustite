package dev.rustite

internal const val MARKETPLACE_TOS_VERSION = 1
internal val MARKETPLACE_TOS_LOCAL_ACK_KEY: String
    get() = "acknowledged_v$MARKETPLACE_TOS_VERSION"

internal fun isCurrentMarketplaceTermsAcknowledgement(
    acknowledged: Boolean?,
    version: Long?,
    hasServerTimestamp: Boolean
): Boolean = acknowledged == true &&
    version == MARKETPLACE_TOS_VERSION.toLong() &&
    hasServerTimestamp
