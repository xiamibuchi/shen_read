package io.shenread.core.data.sync

import org.junit.Assert.*
import org.junit.Test

class CloudOAuthProtocolTest {
    private val redirect = "io.shenread.app:/oauth/dropbox"

    @Test fun pkceMatchesTheRfc7636S256Example() {
        assertEquals(
            "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",
            CloudOAuthProtocol.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"),
        )
        assertNotEquals(CloudOAuthProtocol.random(), CloudOAuthProtocol.random())
    }

    @Test fun matchingCallbackReturnsOnlyTheDecodedAuthorizationCode() {
        assertEquals(
            "code+value",
            CloudOAuthProtocol.code("$redirect?state=expected&code=code%2Bvalue", redirect, "expected"),
        )
    }

    @Test fun mismatchedStateProviderFragmentAndDuplicateFieldsAreRejected() {
        listOf(
            "$redirect?state=other&code=secret",
            "io.shenread.app:/oauth/onedrive?state=expected&code=secret",
            "$redirect?state=expected&code=secret#token",
            "$redirect?state=expected&state=expected&code=secret",
            "$redirect?state=expected&error=access_denied",
            "$redirect?code=secret",
        ).forEach { callback ->
            assertThrows(IllegalArgumentException::class.java) {
                CloudOAuthProtocol.code(callback, redirect, "expected")
            }
        }
    }
}
