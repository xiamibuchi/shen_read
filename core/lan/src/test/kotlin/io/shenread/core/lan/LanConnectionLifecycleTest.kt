package io.shenread.core.lan

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class LanConnectionLifecycleTest {
    @Test fun callbacksCapturedBeforeStopCannotReopenAListenerEvenAfterAnotherStart() {
        val lifecycle = LanServiceLease()
        val original = lifecycle.begin("service A")
        assertThat(lifecycle.accepts(original)).isTrue()
        assertThat(lifecycle.stop("service A")).isTrue()
        assertThat(lifecycle.accepts(original)).isFalse()
        val newer = lifecycle.begin("service B")
        assertThat(lifecycle.accepts(original)).isFalse()
        assertThat(lifecycle.accepts(newer)).isTrue()
        assertThat(lifecycle.stop("service A")).isFalse()
        assertThat(lifecycle.accepts(newer)).isTrue()
    }

    @Test fun repeatedStartFromTheSameOwnerKeepsItsCallbackGeneration() {
        val lifecycle = LanServiceLease()
        val original = lifecycle.begin("service")
        assertThat(lifecycle.begin("service")).isEqualTo(original)
        lifecycle.stop(null)
        assertThat(lifecycle.current()).isNull()
    }

    @Test fun onlyExplicitLocalHttpRootsAreAccepted() {
        assertThat(LanEndpoint.normalize("http://192.168.1.2:18765/")).isEqualTo("http://192.168.1.2:18765")
        assertThat(LanEndpoint.normalize("http://shenread-demo.local:18765")).contains(".local")
        listOf(
            "https://192.168.1.2:18765",
            "http://8.8.8.8:18765",
            "http://192.168.1.2",
            "http://u:p@192.168.1.2:18765",
            "http://192.168.1.2:18765/path",
            "http://192.168.1.2:18765/?token=a",
        ).forEach { address ->
            assertThrows(IllegalArgumentException::class.java) { LanEndpoint.normalize(address) }
        }
    }

    @Test fun reciprocalAddressesMustShareTheSelectedLanPrefix() {
        assertThat(LanEndpoint.inSubnet("192.168.1.20", "192.168.1.2", 24)).isTrue()
        assertThat(LanEndpoint.inSubnet("192.168.2.20", "192.168.1.2", 24)).isFalse()
        assertThat(LanEndpoint.inSubnet("127.0.0.1", "192.168.1.2", 24)).isFalse()
        assertThat(LanEndpoint.inSubnet("8.8.8.8", "192.168.1.2", 0)).isFalse()
        assertThat(LanEndpoint.inSubnet("10.0.0.2", "10.0.0.1", 32)).isFalse()
    }
}
