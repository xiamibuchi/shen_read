package io.shenread.core.data.repository

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class BookshelfInvalidationsTest {
    @Test fun `queries immediately then coalesces writes before querying and delivers final change`() = runTest {
        val invalidations = MutableStateFlow(0)
        var queries = 0
        invalidations.paceBookshelfQueries().map {
            queries++
            it
        }.test {
            assertThat(awaitItem()).isEqualTo(0)
            repeat(20) {
                invalidations.value++
                runCurrent()
                advanceTimeBy(40)
            }
            assertThat(queries).isEqualTo(1)
            expectNoEvents()
            advanceTimeBy(200)
            runCurrent()
            assertThat(awaitItem()).isEqualTo(20)
            assertThat(queries).isEqualTo(2)
            advanceTimeBy(5_000)
            runCurrent()
            expectNoEvents()
            assertThat(queries).isEqualTo(2)
            cancelAndIgnoreRemainingEvents()
        }
        invalidations.value = 21
        invalidations.paceBookshelfQueries().test {
            assertThat(awaitItem()).isEqualTo(21)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
