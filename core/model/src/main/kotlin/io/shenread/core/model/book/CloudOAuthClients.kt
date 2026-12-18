package io.shenread.core.model.book

/** Public application identifiers. Native applications must never embed client secrets. */
data class CloudOAuthClients(val microsoftClientId: String, val dropboxAppKey: String)
