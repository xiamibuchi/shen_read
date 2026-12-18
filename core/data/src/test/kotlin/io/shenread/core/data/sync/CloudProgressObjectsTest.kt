@file:Suppress("MagicNumber")

package io.shenread.core.data.sync

import io.shenread.core.model.book.*
import org.junit.Assert.*
import org.junit.Test

class CloudProgressObjectsTest {
    private val a = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
    private val b = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"
    private val key = "a".repeat(64)
    private fun event(counter: Long, device: String = a, offset: Long = counter) =
        ProgressEvent(key, device, device, mapOf(device to counter), ReadingLocator("v", offset, 0), 1)
    private fun file(event: ProgressEvent, id: String = event.id) = CloudObject(CloudProgressObjects.name(event), id)

    @Test fun immutableIdentityIncludesDigestAndRoundTripsTheWirePayload() {
        val event = event(3)
        assertEquals(event, CloudProgressObjects.decode(key, file(event), ProgressWire.encode(event)))
        assertNotEquals(file(event).name, file(event.copy(locator = event.locator.copy(offset = 999))).name)
    }

    @Test fun numericCountersSelectTenAfterNineEvenWhenReadingBackwards() {
        val nine = event(9, offset = 900)
        val ten = event(10, offset = 10)
        assertEquals(listOf(file(ten)), CloudProgressObjects.latest(key, listOf(file(nine), file(ten))))
    }

    @Test fun duplicateGoogleDriveFilesWithIdenticalLogicalIdentityAreIdempotent() {
        val event = event(1)
        assertEquals(
            listOf(file(event, "one")),
            CloudProgressObjects.latest(key, listOf(file(event, "two"), file(event, "one"))),
        )
    }

    @Test fun duplicateCounterWithDifferentPayloadFailsClosed() {
        assertThrows(IllegalArgumentException::class.java) {
            CloudProgressObjects.latest(key, listOf(file(event(1)), file(event(1, offset = 900))))
        }
    }

    @Test fun pruningRetainsTwoOwnVersionsAndEveryOtherDeviceAndFutureVersion() {
        val versions = listOf(event(1), event(2), event(3), event(4), event(1, b)).map { file(it) }
        assertEquals(listOf(file(event(1))), CloudProgressObjects.obsolete(key, event(3), versions))
    }

    @Test fun malformedForeignAndOverflowNamesNeverEnterTheManagedNamespace() {
        assertNull(CloudProgressObjects.parse("b".repeat(64), file(event(1)).name))
        assertNull(CloudProgressObjects.parse(key, key + "_" + a + "_9223372036854775808_" + key + ".json"))
        assertTrue(CloudProgressObjects.latest(key, listOf(CloudObject("unrelated.json", "foreign"))).isEmpty())
    }

    @Test fun aCorruptDownloadCannotBeAppliedOrAcknowledged() {
        assertThrows(IllegalArgumentException::class.java) {
            CloudProgressObjects.decode(key, file(event(1)), ProgressWire.encode(event(2)))
        }
    }

    @Test fun ownDeviceRegressionCannotOverwriteAServerSuccess() {
        assertThrows(IllegalArgumentException::class.java) { CloudProgressObjects.checkPrevious(event(1), event(2)) }
        CloudProgressObjects.checkPrevious(event(2), event(2))
        CloudProgressObjects.checkPrevious(event(3, offset = 0), event(2))
    }
}
