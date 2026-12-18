package io.shenread.feature.bookshelf

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/**
 * 用 TestDispatcher 替换 Dispatchers.Main。
 *
 * 这依赖被测代码不硬编码 Dispatcher —— 也就是 kotlin.md 里
 * 「InjectDispatcher」那条规则的意义：不注入就没有可测试性。
 */
class MainDispatcherRule(private val testDispatcher: TestDispatcher = StandardTestDispatcher()) : TestWatcher() {

    override fun starting(description: Description) {
        Dispatchers.setMain(testDispatcher)
    }

    override fun finished(description: Description) {
        Dispatchers.resetMain()
    }
}
