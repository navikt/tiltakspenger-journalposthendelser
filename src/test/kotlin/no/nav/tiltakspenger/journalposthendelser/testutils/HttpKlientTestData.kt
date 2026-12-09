package no.nav.tiltakspenger.journalposthendelser.testutils

import no.nav.tiltakspenger.libs.common.AccessToken
import no.nav.tiltakspenger.libs.common.fixedClock
import no.nav.tiltakspenger.libs.httpklient.infra.kall.AuthTokenProvider
import java.time.Instant

val testTokenProvider = object : AuthTokenProvider {
    override suspend fun hentToken(skipCache: Boolean) = AccessToken("token", Instant.now(fixedClock).plusSeconds(3600))
}
