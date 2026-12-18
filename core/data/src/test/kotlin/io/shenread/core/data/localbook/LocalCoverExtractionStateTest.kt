package io.shenread.core.data.localbook

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class LocalCoverExtractionStateTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun emptyResultIsFinalAcrossNewInstances() = runTest {
        val directory = temporary.newFolder()
        LocalCoverExtractionState(directory).extract { false }
        repeat(5) {
            LocalCoverExtractionState(directory).extract { error("终态不能再触发提取") }
        }
    }

    @Test fun failuresAcrossRestartsBecomeFinalAfterThreeAttempts() = runTest {
        val directory = temporary.newFolder()
        var attempts = 0
        repeat(6) {
            try {
                LocalCoverExtractionState(directory).extract {
                    attempts++
                    throw IOException("封面解码失败")
                }
            } catch (_: IOException) {
                // The extraction adapter reports this failure and keeps the book readable.
            }
        }
        assertEquals(3, attempts)
        assertEquals(listOf("cover-v1.state"), directory.list()!!.toList())
    }

    @Test fun successfulRetryClearsPreviousFailures() = runTest {
        val directory = temporary.newFolder()
        repeat(2) {
            try {
                LocalCoverExtractionState(directory).extract { throw IOException() }
            } catch (_: IOException) {
                // Retry on a later run.
            }
        }
        LocalCoverExtractionState(directory).extract { true }
        assertTrue(directory.list()!!.isEmpty())
        var attempts = 0
        repeat(4) {
            try {
                LocalCoverExtractionState(directory).extract {
                    attempts++
                    throw IOException()
                }
            } catch (_: IOException) {
                // The successful extraction reset the entire failure budget.
            }
        }
        assertEquals(3, attempts)
    }

    @Test fun cancellationPropagatesWithoutConsumingFailureBudget() = runTest {
        val directory = temporary.newFolder()
        repeat(5) {
            val failure = runCatching {
                LocalCoverExtractionState(directory).extract { throw CancellationException("离开书架") }
            }.exceptionOrNull()
            assertTrue(failure is CancellationException)
        }
        assertTrue(directory.list()!!.isEmpty())
        var called = false
        LocalCoverExtractionState(directory).extract {
            called = true
            false
        }
        assertTrue(called)
    }

    @Test fun booksHaveIndependentFailureBudgetsAndTemporaryWritesAreNotFinal() = runTest {
        val absent = temporary.newFolder()
        LocalCoverExtractionState(absent).extract { false }
        val other = temporary.newFolder()
        java.io.File(other, "cover-v1.state.part").writeText("absent")
        var called = false
        LocalCoverExtractionState(other).extract {
            called = true
            false
        }
        assertTrue(called)
        assertFalse(java.io.File(other, "cover-v1.state.part").exists())
    }
}
