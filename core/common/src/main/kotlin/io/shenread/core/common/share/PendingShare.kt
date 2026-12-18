package io.shenread.core.common.share

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * 「待处理的书源分享」信箱。
 *
 * 一键导入链接（`yuedu://booksource/importonline?src=…`）由系统唤起 Activity，
 * 但真正处理它的是书源页。两边跨模块，用一个极简的单例信箱传递：
 * Activity 收到 Intent 就投递，书源页消费后清空。
 *
 * 为什么不用 Intent 一路往下传：Compose 导航的入口是 NavHost，
 * 为了一个参数把 Intent 穿过整个组合树不划算；而且 Activity 重建时
 * （旋转、被系统回收）Intent 仍在，信箱能保证不重复导入。
 */
object PendingShare {

    private val _text = MutableStateFlow<String?>(null)
    val text: MutableStateFlow<String?> = _text

    /** Activity 收到分享链接时调用。 */
    fun post(raw: String?) {
        if (!raw.isNullOrBlank()) _text.value = raw
    }

    /** 书源页处理完调用，避免重复导入。 */
    fun consume() {
        _text.value = null
    }
}
