package no.nav.tiltakspenger.journalposthendelser.journalpost

import arrow.core.left
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.test.runTest
import no.nav.tiltakspenger.journalposthendelser.journalpost.domene.Brevkode
import no.nav.tiltakspenger.journalposthendelser.journalpost.domene.JournalposthendelseIkkeBehandlet
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.oppgave.FinnOppgaveResponse
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.oppgave.OppgaveClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.oppgave.OppgaveResponse
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.oppgave.OppgaveType
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.oppgave.OpprettOppgaveRequest
import no.nav.tiltakspenger.journalposthendelser.journalpost.repository.JournalposthendelseDB
import no.nav.tiltakspenger.journalposthendelser.testutils.fnrGenerator
import no.nav.tiltakspenger.journalposthendelser.testutils.nesteJournalpostId
import no.nav.tiltakspenger.journalposthendelser.testutils.testTokenProvider
import no.nav.tiltakspenger.journalposthendelser.testutils.withMigratedDb
import no.nav.tiltakspenger.libs.common.CorrelationId
import no.nav.tiltakspenger.libs.common.TikkendeKlokke
import no.nav.tiltakspenger.libs.common.nå
import no.nav.tiltakspenger.libs.httpklient.infra.transport.FakeHttpTransport
import no.nav.tiltakspenger.libs.json.objectMapper
import org.junit.jupiter.api.Test
import tools.jackson.module.kotlin.readValue
import java.time.Clock

class OppgaveServiceTest {
    private val saksnummer = "34567"
    private val oppgaveId = 9876
    private val tittel = "Klage på tiltakspenger"

    private class TestKontekst {
        val journalpostId = nesteJournalpostId()
        val fnr = fnrGenerator.generer().verdi
        val clock: Clock = TikkendeKlokke()
        val oppgaveTransport = FakeHttpTransport()
        val oppgaveClient = OppgaveClient(
            baseUrl = "http://oppgave",
            clock = clock,
            authTokenProvider = testTokenProvider,
            transport = oppgaveTransport,
        )

        fun køIngenÅpneOppgaver() {
            oppgaveTransport.leggIKøJson(FinnOppgaveResponse(antallTreffTotalt = 0, oppgaver = emptyList()))
        }

        fun køOpprettOppgave(id: Int) {
            oppgaveTransport.leggIKøJson(OppgaveResponse(id), statusCode = 201)
        }

        fun opprettOppgaveKall(): List<OpprettOppgaveRequest> = oppgaveTransport.mottatteKall
            .filter { it.metode == "POST" }
            .map { objectMapper.readValue<OpprettOppgaveRequest>(it.bodyTekst) }
    }

    private fun medKontekst(block: TestKontekst.() -> Unit) = TestKontekst().block()

    @Test
    fun `finnesApenOppgave - oppgavekallet feiler - returnerer JournalposthendelseIkkeBehandlet`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                oppgaveTransport.leggIKøStatusForAlleForsøk(500, body = "{}")
                val oppgaveService = OppgaveService(oppgaveClient, testDataHelper.journalposthendelseRepo, clock)

                oppgaveService.finnesApenOppgave(
                    journalpostId,
                    CorrelationId.generate(),
                ) shouldBe JournalposthendelseIkkeBehandlet.left()
            }
        }
    }

    @Test
    fun `opprettFordelingsoppgave - duplikatsjekken feiler - returnerer JournalposthendelseIkkeBehandlet`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                oppgaveTransport.leggIKøStatusForAlleForsøk(500, body = "{}")
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val oppgaveService = OppgaveService(oppgaveClient, journalposthendelseRepo, clock)
                val journalposthendelseDB = JournalposthendelseDB(
                    journalpostId = journalpostId,
                    brevkode = Brevkode.KLAGE.brevkode,
                    opprettet = nå(clock),
                    sistEndret = nå(clock),
                )
                journalposthendelseRepo.lagre(journalposthendelseDB)

                oppgaveService.opprettFordelingsoppgave(
                    journalposthendelseDB,
                    CorrelationId.generate(),
                ) shouldBe JournalposthendelseIkkeBehandlet.left()

                opprettOppgaveKall().size shouldBe 0
            }
        }
    }

    @Test
    fun `opprettFordelingsoppgave - apen oppgave finnes fra for - gjenbruker oppgave-iden`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                oppgaveTransport.leggIKøJson(
                    FinnOppgaveResponse(
                        antallTreffTotalt = 1,
                        oppgaver = listOf(OppgaveResponse(oppgaveId)),
                    ),
                )
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val oppgaveService = OppgaveService(oppgaveClient, journalposthendelseRepo, clock)
                val journalposthendelseDB = JournalposthendelseDB(
                    journalpostId = journalpostId,
                    brevkode = Brevkode.KLAGE.brevkode,
                    opprettet = nå(clock),
                    sistEndret = nå(clock),
                )
                journalposthendelseRepo.lagre(journalposthendelseDB)

                oppgaveService.opprettFordelingsoppgave(
                    journalposthendelseDB,
                    CorrelationId.generate(),
                )

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalposthendelseDB.journalpostId)
                journalposthendelseFraDB?.oppgaveId shouldBe oppgaveId.toString()
                journalposthendelseFraDB?.oppgavetype shouldBe OppgaveType.FORDELING

                opprettOppgaveKall().size shouldBe 0
            }
        }
    }

    @Test
    fun `opprettJournalforingsoppgave - opprettelsen feiler - returnerer JournalposthendelseIkkeBehandlet`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køIngenÅpneOppgaver()
                oppgaveTransport.leggIKøStatusForAlleForsøk(500, body = "{}")
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val oppgaveService = OppgaveService(oppgaveClient, journalposthendelseRepo, clock)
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

                oppgaveService.opprettJournalforingsoppgave(
                    journalposthendelseDB,
                    tittel,
                    CorrelationId.generate(),
                ) shouldBe JournalposthendelseIkkeBehandlet.left()
            }
        }
    }

    @Test
    fun `opprettOppgaveForPapirsoknad - papirsoknad - oppretter oppgave`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køIngenÅpneOppgaver()
                køOpprettOppgave(oppgaveId)
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val oppgaveService = OppgaveService(oppgaveClient, journalposthendelseRepo, clock)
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

                oppgaveService.opprettOppgaveForPapirsoknad(
                    journalposthendelseDB,
                    CorrelationId.generate(),
                )

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalposthendelseDB.journalpostId)
                journalposthendelseFraDB?.oppgaveId shouldBe oppgaveId.toString()
                journalposthendelseFraDB?.oppgavetype shouldBe OppgaveType.BEHANDLE_SAK
                journalposthendelseFraDB?.oppgaveOpprettetTidspunkt shouldNotBe null

                val request = opprettOppgaveKall().single()
                request.oppgavetype shouldBe OppgaveType.BEHANDLE_SAK.kode
                request.personident shouldBe fnr
                request.journalpostId shouldBe journalpostId.toString()
            }
        }
    }

    @Test
    fun `opprettOppgaveForPapirsoknad - papirsoknad, har opprettet oppgave - oppretter ingenting`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val oppgaveService = OppgaveService(oppgaveClient, journalposthendelseRepo, clock)
                val journalposthendelseDB = JournalposthendelseDB(
                    journalpostId = journalpostId,
                    fnr = fnr,
                    brevkode = Brevkode.SØKNAD.brevkode,
                    saksnummer = saksnummer,
                    journalpostOppdatertTidspunkt = nå(clock),
                    journalpostFerdigstiltTidspunkt = nå(clock),
                    oppgaveId = oppgaveId.toString(),
                    oppgavetype = OppgaveType.BEHANDLE_SAK,
                    oppgaveOpprettetTidspunkt = nå(clock),
                    opprettet = nå(clock),
                    sistEndret = nå(clock),
                )
                journalposthendelseRepo.lagre(journalposthendelseDB)

                oppgaveService.opprettOppgaveForPapirsoknad(
                    journalposthendelseDB,
                    CorrelationId.generate(),
                )

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalposthendelseDB.journalpostId)
                journalposthendelseFraDB?.oppgaveId shouldBe oppgaveId.toString()
                journalposthendelseFraDB?.oppgavetype shouldBe OppgaveType.BEHANDLE_SAK
                journalposthendelseFraDB?.oppgaveOpprettetTidspunkt shouldNotBe null

                opprettOppgaveKall().size shouldBe 0
            }
        }
    }

    @Test
    fun `opprettJournalforingsoppgave - klage - oppretter oppgave`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køIngenÅpneOppgaver()
                køOpprettOppgave(oppgaveId)
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val oppgaveService = OppgaveService(oppgaveClient, journalposthendelseRepo, clock)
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

                oppgaveService.opprettJournalforingsoppgave(
                    journalposthendelseDB,
                    tittel,
                    CorrelationId.generate(),
                )

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalposthendelseDB.journalpostId)
                journalposthendelseFraDB?.oppgaveId shouldBe oppgaveId.toString()
                journalposthendelseFraDB?.oppgavetype shouldBe OppgaveType.JOURNALFORING
                journalposthendelseFraDB?.oppgaveOpprettetTidspunkt shouldNotBe null

                val request = opprettOppgaveKall().single()
                request.oppgavetype shouldBe OppgaveType.JOURNALFORING.kode
                request.personident shouldBe fnr
                request.beskrivelse shouldBe tittel
            }
        }
    }

    @Test
    fun `opprettJournalforingsoppgave - klage, har opprettet oppgave - oppretter ingenting`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val oppgaveService = OppgaveService(oppgaveClient, journalposthendelseRepo, clock)
                val journalposthendelseDB = JournalposthendelseDB(
                    journalpostId = journalpostId,
                    fnr = fnr,
                    brevkode = Brevkode.KLAGE.brevkode,
                    saksnummer = saksnummer,
                    journalpostOppdatertTidspunkt = nå(clock),
                    oppgaveId = oppgaveId.toString(),
                    oppgavetype = OppgaveType.JOURNALFORING,
                    oppgaveOpprettetTidspunkt = nå(clock),
                    opprettet = nå(clock),
                    sistEndret = nå(clock),
                )
                journalposthendelseRepo.lagre(journalposthendelseDB)

                oppgaveService.opprettJournalforingsoppgave(
                    journalposthendelseDB,
                    tittel,
                    CorrelationId.generate(),
                )

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalposthendelseDB.journalpostId)
                journalposthendelseFraDB?.oppgaveId shouldBe oppgaveId.toString()
                journalposthendelseFraDB?.oppgavetype shouldBe OppgaveType.JOURNALFORING
                journalposthendelseFraDB?.oppgaveOpprettetTidspunkt shouldNotBe null

                opprettOppgaveKall().size shouldBe 0
            }
        }
    }

    @Test
    fun `opprettFordelingsoppgave - klage - oppretter oppgave`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køIngenÅpneOppgaver()
                køOpprettOppgave(oppgaveId)
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val oppgaveService = OppgaveService(oppgaveClient, journalposthendelseRepo, clock)
                val journalposthendelseDB = JournalposthendelseDB(
                    journalpostId = journalpostId,
                    brevkode = Brevkode.KLAGE.brevkode,
                    opprettet = nå(clock),
                    sistEndret = nå(clock),
                )
                journalposthendelseRepo.lagre(journalposthendelseDB)

                oppgaveService.opprettFordelingsoppgave(
                    journalposthendelseDB,
                    CorrelationId.generate(),
                )

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalposthendelseDB.journalpostId)
                journalposthendelseFraDB?.oppgaveId shouldBe oppgaveId.toString()
                journalposthendelseFraDB?.oppgavetype shouldBe OppgaveType.FORDELING
                journalposthendelseFraDB?.oppgaveOpprettetTidspunkt shouldNotBe null

                val request = opprettOppgaveKall().single()
                request.oppgavetype shouldBe OppgaveType.FORDELING.kode
                request.personident shouldBe null
                request.journalpostId shouldBe journalpostId.toString()
            }
        }
    }

    @Test
    fun `opprettFordelingsoppgave - klage, har opprettet oppgave - oppretter ingenting`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val oppgaveService = OppgaveService(oppgaveClient, journalposthendelseRepo, clock)
                val journalposthendelseDB = JournalposthendelseDB(
                    journalpostId = journalpostId,
                    brevkode = Brevkode.KLAGE.brevkode,
                    oppgaveId = oppgaveId.toString(),
                    oppgavetype = OppgaveType.FORDELING,
                    oppgaveOpprettetTidspunkt = nå(clock),
                    opprettet = nå(clock),
                    sistEndret = nå(clock),
                )
                journalposthendelseRepo.lagre(journalposthendelseDB)

                oppgaveService.opprettFordelingsoppgave(
                    journalposthendelseDB,
                    CorrelationId.generate(),
                )

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalposthendelseDB.journalpostId)
                journalposthendelseFraDB?.oppgaveId shouldBe oppgaveId.toString()
                journalposthendelseFraDB?.oppgavetype shouldBe OppgaveType.FORDELING
                journalposthendelseFraDB?.oppgaveOpprettetTidspunkt shouldNotBe null

                opprettOppgaveKall().size shouldBe 0
            }
        }
    }
}
