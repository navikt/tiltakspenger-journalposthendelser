package no.nav.tiltakspenger.journalposthendelser.journalpost

import arrow.core.left
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.test.runTest
import no.nav.tiltakspenger.journalposthendelser.journalpost.domene.Brevkode
import no.nav.tiltakspenger.journalposthendelser.journalpost.domene.JournalposthendelseIkkeBehandlet
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.dokarkiv.DokarkivClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.dokarkiv.OppdaterJournalpostRequest
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.saksbehandlingapi.FnrDTO
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.saksbehandlingapi.SaksbehandlingApiClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.saksbehandlingapi.SaksnummerResponse
import no.nav.tiltakspenger.journalposthendelser.journalpost.repository.JournalposthendelseDB
import no.nav.tiltakspenger.journalposthendelser.testutils.fnrGenerator
import no.nav.tiltakspenger.journalposthendelser.testutils.nesteJournalpostId
import no.nav.tiltakspenger.journalposthendelser.testutils.testTokenProvider
import no.nav.tiltakspenger.journalposthendelser.testutils.withMigratedDb
import no.nav.tiltakspenger.libs.common.CorrelationId
import no.nav.tiltakspenger.libs.common.TikkendeKlokke
import no.nav.tiltakspenger.libs.common.getOrFail
import no.nav.tiltakspenger.libs.common.nå
import no.nav.tiltakspenger.libs.httpklient.infra.transport.FakeHttpTransport
import no.nav.tiltakspenger.libs.json.objectMapper
import org.junit.jupiter.api.Test
import tools.jackson.module.kotlin.readValue
import java.time.Clock

class JournalpostServiceTest {
    private val saksnummer = "34567"

    private class TestKontekst {
        val journalpostId = nesteJournalpostId()
        val fnr = fnrGenerator.generer().verdi
        val clock: Clock = TikkendeKlokke()
        val saksbehandlingTransport = FakeHttpTransport()
        val dokarkivTransport = FakeHttpTransport()
        val saksbehandlingApiClient = SaksbehandlingApiClient(
            baseUrl = "http://saksbehandling-api",
            clock = clock,
            authTokenProvider = testTokenProvider,
            transport = saksbehandlingTransport,
        )
        val dokarkivClient = DokarkivClient(
            baseUrl = "http://dokarkiv",
            clock = clock,
            authTokenProvider = testTokenProvider,
            transport = dokarkivTransport,
        )

        fun køSaksnummer(saksnummer: String) {
            saksbehandlingTransport.leggIKøJson(SaksnummerResponse(saksnummer))
        }

        fun køDokarkivOk() {
            dokarkivTransport.leggIKøTomRespons(200)
        }

        fun knyttSakKall(): List<OppdaterJournalpostRequest> = dokarkivTransport.mottatteKall
            .filter { it.metode == "PUT" }
            .map { objectMapper.readValue<OppdaterJournalpostRequest>(it.bodyTekst) }

        fun ferdigstillKall() = dokarkivTransport.mottatteKall
            .filter { it.metode == "PATCH" }
    }

    private fun medKontekst(block: TestKontekst.() -> Unit) = TestKontekst().block()

    @Test
    fun `oppdaterEllerFerdigstillJournalpost - papirsoknad - oppdaterer og ferdigstiller`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køSaksnummer(saksnummer)
                køDokarkivOk()
                køDokarkivOk()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalpostService =
                    JournalpostService(saksbehandlingApiClient, dokarkivClient, journalposthendelseRepo, clock)
                val journalposthendelseDB = JournalposthendelseDB(
                    journalpostId = journalpostId,
                    fnr = fnr,
                    brevkode = Brevkode.SØKNAD.brevkode,
                    opprettet = nå(clock),
                    sistEndret = nå(clock),
                )
                journalposthendelseRepo.lagre(journalposthendelseDB)

                val returnertJournalposthendelseDB = journalpostService.oppdaterEllerFerdigstillJournalpost(
                    journalposthendelseDB,
                    CorrelationId.generate(),
                ).getOrFail()

                returnertJournalposthendelseDB.saksnummer shouldBe saksnummer
                returnertJournalposthendelseDB.journalpostOppdatertTidspunkt shouldNotBe null
                returnertJournalposthendelseDB.journalpostFerdigstiltTidspunkt shouldNotBe null
                returnertJournalposthendelseDB.oppgaveId shouldBe null

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalposthendelseDB.journalpostId)
                journalposthendelseFraDB?.saksnummer shouldBe saksnummer
                journalposthendelseFraDB?.journalpostOppdatertTidspunkt shouldNotBe null
                journalposthendelseFraDB?.journalpostFerdigstiltTidspunkt shouldNotBe null
                journalposthendelseFraDB?.oppgaveId shouldBe null

                saksbehandlingTransport.mottatteKall.size shouldBe 1
                objectMapper.readValue<FnrDTO>(saksbehandlingTransport.mottatteKall.single().bodyTekst).fnr shouldBe fnr

                val oppdaterRequest = knyttSakKall().single()
                oppdaterRequest.sak.fagsakId shouldBe saksnummer
                oppdaterRequest.bruker.id shouldBe fnr
                oppdaterRequest.avsenderMottaker?.id shouldBe fnr

                ferdigstillKall().size shouldBe 1
                ferdigstillKall().single().uri.path shouldBe "/rest/journalpostapi/v1/journalpost/$journalpostId/ferdigstill"
            }
        }
    }

    @Test
    fun `oppdaterEllerFerdigstillJournalpost - papirsoknad, oppdatert, ikke ferdigstilt - ferdigstiller`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køDokarkivOk()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalpostService =
                    JournalpostService(saksbehandlingApiClient, dokarkivClient, journalposthendelseRepo, clock)
                val journalposthendelseDB = JournalposthendelseDB(
                    journalpostId = journalpostId,
                    fnr = fnr,
                    brevkode = Brevkode.SØKNAD.brevkode,
                    saksnummer = saksnummer,
                    journalpostOppdatertTidspunkt = nå(clock),
                    opprettet = nå(clock),
                    sistEndret = nå(clock),
                )
                journalposthendelseRepo.lagre(journalposthendelseDB)

                val returnertJournalposthendelseDB = journalpostService.oppdaterEllerFerdigstillJournalpost(
                    journalposthendelseDB,
                    CorrelationId.generate(),
                ).getOrFail()

                returnertJournalposthendelseDB.saksnummer shouldBe saksnummer
                returnertJournalposthendelseDB.journalpostOppdatertTidspunkt shouldNotBe null
                returnertJournalposthendelseDB.journalpostFerdigstiltTidspunkt shouldNotBe null
                returnertJournalposthendelseDB.oppgaveId shouldBe null

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalposthendelseDB.journalpostId)
                journalposthendelseFraDB?.saksnummer shouldBe saksnummer
                journalposthendelseFraDB?.journalpostOppdatertTidspunkt shouldNotBe null
                journalposthendelseFraDB?.journalpostFerdigstiltTidspunkt shouldNotBe null
                journalposthendelseFraDB?.oppgaveId shouldBe null

                saksbehandlingTransport.mottatteKall.size shouldBe 0
                knyttSakKall().size shouldBe 0
                ferdigstillKall().size shouldBe 1
                ferdigstillKall().single().uri.path shouldBe "/rest/journalpostapi/v1/journalpost/$journalpostId/ferdigstill"
            }
        }
    }

    @Test
    fun `oppdaterEllerFerdigstillJournalpost - papirsoknad, ferdigstilt - oppdaterer ingenting`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalpostService =
                    JournalpostService(saksbehandlingApiClient, dokarkivClient, journalposthendelseRepo, clock)
                val journalposthendelseDB = JournalposthendelseDB(
                    journalpostId = journalpostId,
                    fnr = fnr,
                    brevkode = Brevkode.SØKNAD.brevkode,
                    saksnummer = saksnummer,
                    journalpostOppdatertTidspunkt = nå(clock),
                    journalpostFerdigstiltTidspunkt = nå(clock),
                    opprettet = nå(clock),
                    sistEndret = nå(clock),
                )
                journalposthendelseRepo.lagre(journalposthendelseDB)

                val returnertJournalposthendelseDB = journalpostService.oppdaterEllerFerdigstillJournalpost(
                    journalposthendelseDB,
                    CorrelationId.generate(),
                ).getOrFail()

                returnertJournalposthendelseDB.saksnummer shouldBe saksnummer
                returnertJournalposthendelseDB.journalpostOppdatertTidspunkt shouldNotBe null
                returnertJournalposthendelseDB.journalpostFerdigstiltTidspunkt shouldNotBe null
                returnertJournalposthendelseDB.oppgaveId shouldBe null

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalposthendelseDB.journalpostId)
                journalposthendelseFraDB?.saksnummer shouldBe saksnummer
                journalposthendelseFraDB?.journalpostOppdatertTidspunkt shouldNotBe null
                journalposthendelseFraDB?.journalpostFerdigstiltTidspunkt shouldNotBe null
                journalposthendelseFraDB?.oppgaveId shouldBe null

                saksbehandlingTransport.mottatteKall.size shouldBe 0
                dokarkivTransport.mottatteKall.size shouldBe 0
            }
        }
    }

    @Test
    fun `oppdaterEllerFerdigstillJournalpost - klage - oppdaterer, ferdigstiller ikke`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køSaksnummer(saksnummer)
                køDokarkivOk()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalpostService =
                    JournalpostService(saksbehandlingApiClient, dokarkivClient, journalposthendelseRepo, clock)
                val journalposthendelseDB = JournalposthendelseDB(
                    journalpostId = journalpostId,
                    fnr = fnr,
                    brevkode = Brevkode.KLAGE.brevkode,
                    opprettet = nå(clock),
                    sistEndret = nå(clock),
                )
                journalposthendelseRepo.lagre(journalposthendelseDB)

                val returnertJournalposthendelseDB = journalpostService.oppdaterEllerFerdigstillJournalpost(
                    journalposthendelseDB,
                    CorrelationId.generate(),
                ).getOrFail()

                returnertJournalposthendelseDB.saksnummer shouldBe saksnummer
                returnertJournalposthendelseDB.journalpostOppdatertTidspunkt shouldNotBe null
                returnertJournalposthendelseDB.journalpostFerdigstiltTidspunkt shouldBe null
                returnertJournalposthendelseDB.oppgaveId shouldBe null

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalposthendelseDB.journalpostId)
                journalposthendelseFraDB?.saksnummer shouldBe saksnummer
                journalposthendelseFraDB?.journalpostOppdatertTidspunkt shouldNotBe null
                journalposthendelseFraDB?.journalpostFerdigstiltTidspunkt shouldBe null
                journalposthendelseFraDB?.oppgaveId shouldBe null

                saksbehandlingTransport.mottatteKall.size shouldBe 1
                objectMapper.readValue<FnrDTO>(saksbehandlingTransport.mottatteKall.single().bodyTekst).fnr shouldBe fnr

                val oppdaterRequest = knyttSakKall().single()
                oppdaterRequest.sak.fagsakId shouldBe saksnummer
                oppdaterRequest.bruker.id shouldBe fnr
                oppdaterRequest.avsenderMottaker shouldBe null

                ferdigstillKall().size shouldBe 0
            }
        }
    }

    @Test
    fun `oppdaterEllerFerdigstillJournalpost - henting av saksnummer feiler - returnerer JournalposthendelseIkkeBehandlet`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                saksbehandlingTransport.leggIKøStatusForAlleForsøk(500, body = "{}")
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalpostService =
                    JournalpostService(saksbehandlingApiClient, dokarkivClient, journalposthendelseRepo, clock)
                val journalposthendelseDB = JournalposthendelseDB(
                    journalpostId = journalpostId,
                    fnr = fnr,
                    brevkode = Brevkode.SØKNAD.brevkode,
                    opprettet = nå(clock),
                    sistEndret = nå(clock),
                )
                journalposthendelseRepo.lagre(journalposthendelseDB)

                journalpostService.oppdaterEllerFerdigstillJournalpost(
                    journalposthendelseDB,
                    CorrelationId.generate(),
                ) shouldBe JournalposthendelseIkkeBehandlet.left()

                dokarkivTransport.mottatteKall.size shouldBe 0
            }
        }
    }

    @Test
    fun `oppdaterEllerFerdigstillJournalpost - oppdatering i dokarkiv feiler - returnerer JournalposthendelseIkkeBehandlet`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køSaksnummer(saksnummer)
                dokarkivTransport.leggIKøStatusForAlleForsøk(500, body = "{}")
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalpostService =
                    JournalpostService(saksbehandlingApiClient, dokarkivClient, journalposthendelseRepo, clock)
                val journalposthendelseDB = JournalposthendelseDB(
                    journalpostId = journalpostId,
                    fnr = fnr,
                    brevkode = Brevkode.SØKNAD.brevkode,
                    opprettet = nå(clock),
                    sistEndret = nå(clock),
                )
                journalposthendelseRepo.lagre(journalposthendelseDB)

                journalpostService.oppdaterEllerFerdigstillJournalpost(
                    journalposthendelseDB,
                    CorrelationId.generate(),
                ) shouldBe JournalposthendelseIkkeBehandlet.left()

                ferdigstillKall().size shouldBe 0
            }
        }
    }

    @Test
    fun `oppdaterEllerFerdigstillJournalpost - ferdigstilling i dokarkiv feiler - returnerer JournalposthendelseIkkeBehandlet`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                dokarkivTransport.leggIKøStatusForAlleForsøk(500, body = "{}")
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalpostService =
                    JournalpostService(saksbehandlingApiClient, dokarkivClient, journalposthendelseRepo, clock)
                val journalposthendelseDB = JournalposthendelseDB(
                    journalpostId = journalpostId,
                    fnr = fnr,
                    brevkode = Brevkode.SØKNAD.brevkode,
                    saksnummer = saksnummer,
                    journalpostOppdatertTidspunkt = nå(clock),
                    opprettet = nå(clock),
                    sistEndret = nå(clock),
                )
                journalposthendelseRepo.lagre(journalposthendelseDB)

                journalpostService.oppdaterEllerFerdigstillJournalpost(
                    journalposthendelseDB,
                    CorrelationId.generate(),
                ) shouldBe JournalposthendelseIkkeBehandlet.left()
            }
        }
    }

    @Test
    fun `oppdaterEllerFerdigstillJournalpost - klage, allerede oppdatert - oppdaterer ingenting`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalpostService =
                    JournalpostService(saksbehandlingApiClient, dokarkivClient, journalposthendelseRepo, clock)
                val journalposthendelseDB = JournalposthendelseDB(
                    journalpostId = journalpostId,
                    fnr = fnr,
                    brevkode = Brevkode.KLAGE.brevkode,
                    saksnummer = saksnummer,
                    journalpostOppdatertTidspunkt = nå(clock),
                    opprettet = nå(clock),
                    sistEndret = nå(clock),
                )
                journalposthendelseRepo.lagre(journalposthendelseDB)

                val returnertJournalposthendelseDB = journalpostService.oppdaterEllerFerdigstillJournalpost(
                    journalposthendelseDB,
                    CorrelationId.generate(),
                ).getOrFail()

                returnertJournalposthendelseDB.saksnummer shouldBe saksnummer
                returnertJournalposthendelseDB.journalpostOppdatertTidspunkt shouldNotBe null
                returnertJournalposthendelseDB.journalpostFerdigstiltTidspunkt shouldBe null
                returnertJournalposthendelseDB.oppgaveId shouldBe null

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalposthendelseDB.journalpostId)
                journalposthendelseFraDB?.saksnummer shouldBe saksnummer
                journalposthendelseFraDB?.journalpostOppdatertTidspunkt shouldNotBe null
                journalposthendelseFraDB?.journalpostFerdigstiltTidspunkt shouldBe null
                journalposthendelseFraDB?.oppgaveId shouldBe null

                saksbehandlingTransport.mottatteKall.size shouldBe 0
                dokarkivTransport.mottatteKall.size shouldBe 0
            }
        }
    }
}
