package io.shenread.core.contracts.repository

data class LanCoverPreview(val token: String, val width: Int, val height: Int)
data class LanCoverCommit(val id: String, val version: String, val token: String? = null, val reset: Boolean = false)
