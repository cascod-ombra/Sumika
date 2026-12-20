package io.github.cascodombra.sumika.tracking

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class OAuthTest {
    @Test fun plainPkce() {
        val verifier = nonce()
        assertTrue(verifier.matches(Regex("[A-Za-z0-9_-]{43,128}")))
        assertNotEquals(verifier, nonce())
        assertTrue(Service.MAL.authorization("s", verifier).contains("code_challenge=$verifier&code_challenge_method=plain"))
    }

    @Test fun callbacks() {
        assertEquals("a+b=", Service.ANILIST.parseCallback(URI("sumika://anilist-auth#access_token=a%2Bb%3D&state=s"), "s")["access_token"])
        assertEquals("x", Service.MAL.parseCallback(URI("sumika://mal-auth?code=x&state=s"), "s")["code"])
    }

    @Test fun rejectInvalidCallbacks() {
        for (url in listOf("mal-auth?code=x", "mal-auth?code=x&state=z", "mal-auth?state=s",
            "mal-auth?code=x&state=s&state=s", "mal-auth#code=x&state=s", "user@mal-auth?code=x&state=s",
            "mal-auth?code=x&state=s&error=denied", "anilist-auth?code=x&state=s")) {
            assertTrue(runCatching { Service.MAL.parseCallback(URI("sumika://$url"), "s") }.isFailure)
        }
    }
}
