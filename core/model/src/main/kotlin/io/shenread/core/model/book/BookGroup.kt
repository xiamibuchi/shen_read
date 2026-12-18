package io.shenread.core.model.book

/** 书架分组。groupId = 0 表示「全部」，与旧项目约定一致。 */
data class BookGroup(val id: Long, val name: String, val order: Int, val isPrivate: Boolean = false) {
    companion object {
        const val ALL_GROUP_ID = 0L
        const val UNGROUPED_ID = -1L
    }
}
