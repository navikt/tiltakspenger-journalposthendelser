package no.nav.tiltakspenger.journalposthendelser.journalpost

import arrow.core.left
import arrow.core.right
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import no.nav.tiltakspenger.journalposthendelser.journalpost.domene.Brevkode
import no.nav.tiltakspenger.journalposthendelser.journalpost.domene.JournalpostMetadata
import no.nav.tiltakspenger.journalposthendelser.journalpost.domene.JournalposthendelseIkkeBehandlet
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.dokarkiv.DokarkivClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.oppgave.FinnOppgaveResponse
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.oppgave.OppgaveClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.oppgave.OppgaveResponse
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.oppgave.OppgaveType
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.pdl.KanIkkeHenteIdent
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.pdl.PdlClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.saf.Bruker
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.saf.BrukerIdType
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.saf.KanIkkeHenteJournalpost
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.saf.SafJournalpostClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.saksbehandlingapi.SaksbehandlingApiClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.kafka.JournalføringshendelseFraKafka
import no.nav.tiltakspenger.journalposthendelser.journalpost.repository.JournalposthendelseDB
import no.nav.tiltakspenger.journalposthendelser.journalpost.repository.JournalposthendelseRepo
import no.nav.tiltakspenger.journalposthendelser.testutils.fnrGenerator
import no.nav.tiltakspenger.journalposthendelser.testutils.shouldBeCloseTo
import no.nav.tiltakspenger.journalposthendelser.testutils.tomHttpKlientMetadata
import no.nav.tiltakspenger.journalposthendelser.testutils.withMigratedDb
import no.nav.tiltakspenger.libs.common.JournalpostId
import no.nav.tiltakspenger.libs.common.TikkendeKlokke
import no.nav.tiltakspenger.libs.common.nå
import no.nav.tiltakspenger.libs.httpklient.HttpKlientError
import org.junit.jupiter.api.Test
import java.time.Clock
import java.time.LocalDateTime

// TODO jah: HTTP-klientene mockes her.
// Kunne vært ekte e2e ved å bruke reelle klienter med FakeHttpTransport (som klienttestene gjør), så hele flyten dekkes uten mockk.
class JournalposthendelseServiceTest {
    private val journalpostId = JournalpostId("4567")
    private val fnr = fnrGenerator.generer().verdi
    private val saksnummer = "34567"
    private val oppgaveId = 9876
    private val tittel = "Klage på tiltakspenger"

    private inner class TestKontekst {
        val safJournalpostClient = mockk<SafJournalpostClient>()
        val pdlClient = mockk<PdlClient>()
        val saksbehandlingApiClient = mockk<SaksbehandlingApiClient>()
        val dokarkivClient = mockk<DokarkivClient>(relaxed = true)
        val oppgaveClient = mockk<OppgaveClient>()
        val clock: Clock = TikkendeKlokke()

        init {
            coEvery { pdlClient.hentGjeldendeIdent(any()) } returns fnr.right()
            coEvery { saksbehandlingApiClient.hentEllerOpprettSaksnummer(any(), any()) } returns saksnummer.right()
            coEvery { oppgaveClient.finnOppgaver(any(), any(), any()) } returns FinnOppgaveResponse(
                antallTreffTotalt = 0,
                oppgaver = emptyList(),
            ).right()
            coEvery { oppgaveClient.opprettOppgave(any(), any()) } returns oppgaveId.right()
            coEvery { dokarkivClient.knyttSakTilJournalpost(any(), any(), any(), any()) } returns Unit.right()
            coEvery { dokarkivClient.ferdigstillJournalpost(any()) } returns Unit.right()
        }

        fun getJournalpostMetadata(
            journalpostId: JournalpostId = this@JournalposthendelseServiceTest.journalpostId,
            brukerId: String? = fnr,
            brukerIdType: BrukerIdType? = BrukerIdType.FNR,
            erJournalfort: Boolean = false,
            brevkode: Brevkode? = Brevkode.SØKNAD,
            datoOpprettet: LocalDateTime? = nå(clock).minusMinutes(2),
        ) = JournalpostMetadata(
            journalpostId = journalpostId,
            bruker = Bruker(
                id = brukerId,
                type = brukerIdType,
            ),
            erJournalfort = erJournalfort,
            datoOpprettet = datoOpprettet,
            brevkode = brevkode?.brevkode,
            tittel = tittel,
        )

        fun getJournalposthendelseService(journalposthendelseRepo: JournalposthendelseRepo) =
            JournalposthendelseService(
                safJournalpostClient = safJournalpostClient,
                journalposthendelseRepo = journalposthendelseRepo,
                pdlClient = pdlClient,
                journalpostService = JournalpostService(
                    saksbehandlingApiClient = saksbehandlingApiClient,
                    dokarkivClient = dokarkivClient,
                    journalposthendelseRepo = journalposthendelseRepo,
                    clock = clock,
                ),
                oppgaveService = OppgaveService(
                    oppgaveClient = oppgaveClient,
                    journalposthendelseRepo = journalposthendelseRepo,
                    clock = clock,
                ),
                clock = clock,
            )
    }

    private fun medKontekst(block: TestKontekst.() -> Unit) = TestKontekst().block()

    fun journalføringshendelseFraKafka(
        journalpostStatus: String = "MOTTATT",
    ) = JournalføringshendelseFraKafka(
        hendelsesId = "hendelseId",
        versjon = 1,
        hendelsesType = "JournalpostMottatt",
        journalpostId = journalpostId.toString(),
        journalpostStatus = journalpostStatus,
        temaGammelt = null,
        temaNytt = "IND",
        mottaksKanal = "NAV_NO",
        kanalReferanseId = null,
        behandlingstema = null,
    )

    @Test
    fun `behandleJournalpostHendelse - saf-klient feiler - returnerer JournalposthendelseIkkeBehandlet`() = medKontekst {
        withMigratedDb(runIsolated = true) { testDataHelper ->
            runTest {
                coEvery { safJournalpostClient.getJournalpostMetadata(any()) } returns
                    KanIkkeHenteJournalpost.UfullstendigJournalpost(tomHttpKlientMetadata()).left()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalposthendelseService = getJournalposthendelseService(journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(
                    journalføringshendelseFraKafka(),
                ) shouldBe JournalposthendelseIkkeBehandlet.left()
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - saf-kallet feiler - returnerer JournalposthendelseIkkeBehandlet`() = medKontekst {
        withMigratedDb(runIsolated = true) { testDataHelper ->
            runTest {
                coEvery { safJournalpostClient.getJournalpostMetadata(any()) } returns
                    KanIkkeHenteJournalpost.KallFeilet(uventetStatus()).left()
                val journalposthendelseService = getJournalposthendelseService(testDataHelper.journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(
                    journalføringshendelseFraKafka(),
                ) shouldBe JournalposthendelseIkkeBehandlet.left()
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - saf svarer med graphql-feil - returnerer JournalposthendelseIkkeBehandlet`() = medKontekst {
        withMigratedDb(runIsolated = true) { testDataHelper ->
            runTest {
                coEvery { safJournalpostClient.getJournalpostMetadata(any()) } returns
                    KanIkkeHenteJournalpost.GraphQLFeil(
                        feilkoder = listOf("server_error"),
                        httpKlientMetadata = tomHttpKlientMetadata(),
                    ).left()
                val journalposthendelseService = getJournalposthendelseService(testDataHelper.journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(
                    journalføringshendelseFraKafka(),
                ) shouldBe JournalposthendelseIkkeBehandlet.left()
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - pdl-kallet feiler - returnerer JournalposthendelseIkkeBehandlet`() = medKontekst {
        withMigratedDb(runIsolated = true) { testDataHelper ->
            runTest {
                coEvery { safJournalpostClient.getJournalpostMetadata(any()) } returns getJournalpostMetadata().right()
                coEvery { pdlClient.hentGjeldendeIdent(any()) } returns
                    KanIkkeHenteIdent.KallFeilet(uventetStatus()).left()
                val journalposthendelseService = getJournalposthendelseService(testDataHelper.journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(
                    journalføringshendelseFraKafka(),
                ) shouldBe JournalposthendelseIkkeBehandlet.left()

                coVerify(exactly = 0) { oppgaveClient.opprettOppgave(any(), any()) }
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - pdl svarer med graphql-feil - returnerer JournalposthendelseIkkeBehandlet`() = medKontekst {
        withMigratedDb(runIsolated = true) { testDataHelper ->
            runTest {
                coEvery { safJournalpostClient.getJournalpostMetadata(any()) } returns getJournalpostMetadata().right()
                coEvery { pdlClient.hentGjeldendeIdent(any()) } returns
                    KanIkkeHenteIdent.GraphQLFeil(
                        feilkoder = listOf("server_error"),
                        httpKlientMetadata = tomHttpKlientMetadata(),
                    ).left()
                val journalposthendelseService = getJournalposthendelseService(testDataHelper.journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(
                    journalføringshendelseFraKafka(),
                ) shouldBe JournalposthendelseIkkeBehandlet.left()

                coVerify(exactly = 0) { oppgaveClient.opprettOppgave(any(), any()) }
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - mangler datoOpprettet og brevkode - behandler og oppretter journalforingsoppgave`() = medKontekst {
        withMigratedDb(runIsolated = true) { testDataHelper ->
            runTest {
                coEvery { safJournalpostClient.getJournalpostMetadata(any()) } returns getJournalpostMetadata(
                    brevkode = null,
                    datoOpprettet = null,
                ).right()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalposthendelseService = getJournalposthendelseService(journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(journalføringshendelseFraKafka())

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalpostId)
                journalposthendelseFraDB shouldNotBe null
                journalposthendelseFraDB?.brevkode shouldBe null
                journalposthendelseFraDB?.oppgavetype shouldBe OppgaveType.JOURNALFORING

                coVerify(exactly = 1) { oppgaveClient.opprettOppgave(match { it.oppgavetype == OppgaveType.JOURNALFORING.kode && it.personident == fnr }, any()) }
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - meldekort - behandler og oppretter journalforingsoppgave`() = medKontekst {
        withMigratedDb(runIsolated = true) { testDataHelper ->
            runTest {
                coEvery { safJournalpostClient.getJournalpostMetadata(any()) } returns getJournalpostMetadata(
                    brevkode = Brevkode.MELDEKORT,
                ).right()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalposthendelseService = getJournalposthendelseService(journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(journalføringshendelseFraKafka())

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalpostId)
                journalposthendelseFraDB shouldNotBe null
                journalposthendelseFraDB?.brevkode shouldBe Brevkode.MELDEKORT.brevkode
                journalposthendelseFraDB?.oppgavetype shouldBe OppgaveType.JOURNALFORING

                coVerify(exactly = 1) { oppgaveClient.opprettOppgave(match { it.oppgavetype == OppgaveType.JOURNALFORING.kode && it.personident == fnr }, any()) }
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - journalpost er journalfort, ingen oppgave, finnes ikke i db - ignorerer journalposthendelse`() = medKontekst {
        withMigratedDb(runIsolated = true) { testDataHelper ->
            runTest {
                coEvery { safJournalpostClient.getJournalpostMetadata(any()) } returns getJournalpostMetadata(
                    erJournalfort = true,
                ).right()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalposthendelseService = getJournalposthendelseService(journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(
                    journalføringshendelseFraKafka(
                        journalpostStatus = "JOURNALFOERT",
                    ),
                )

                journalposthendelseRepo.hent(journalpostId) shouldBe null

                coVerify(exactly = 0) { pdlClient.hentGjeldendeIdent(any()) }
                coVerify(exactly = 0) { saksbehandlingApiClient.hentEllerOpprettSaksnummer(any(), any()) }
                coVerify(exactly = 0) { dokarkivClient.knyttSakTilJournalpost(any(), any(), any(), any()) }
                coVerify(exactly = 0) { dokarkivClient.ferdigstillJournalpost(any()) }
                coVerify(exactly = 0) { oppgaveClient.opprettOppgave(any(), any()) }
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - journalpost er journalfort, ingen oppgave, ferdig behandlet i db - ignorerer journalposthendelse`() = medKontekst {
        withMigratedDb(runIsolated = true) { testDataHelper ->
            runTest {
                coEvery { safJournalpostClient.getJournalpostMetadata(any()) } returns getJournalpostMetadata(
                    erJournalfort = true,
                ).right()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalposthendelseService = getJournalposthendelseService(journalposthendelseRepo)
                val journalposthendelseDB = JournalposthendelseDB(
                    journalpostId = journalpostId,
                    fnr = fnr,
                    saksnummer = saksnummer,
                    brevkode = Brevkode.SØKNAD.brevkode,
                    journalpostOppdatertTidspunkt = nå(clock).minusMinutes(2),
                    journalpostFerdigstiltTidspunkt = nå(clock).minusMinutes(2),
                    oppgaveId = oppgaveId.toString(),
                    oppgavetype = OppgaveType.BEHANDLE_SAK,
                    oppgaveOpprettetTidspunkt = nå(clock).minusMinutes(1),
                    opprettet = nå(clock).minusMinutes(2),
                    sistEndret = nå(clock).minusMinutes(1),
                )
                journalposthendelseRepo.lagre(journalposthendelseDB)

                journalposthendelseService.behandleJournalpostHendelse(
                    journalføringshendelseFraKafka(
                        journalpostStatus = "JOURNALFOERT",
                    ),
                )

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalpostId)
                journalposthendelseFraDB shouldNotBe null
                journalposthendelseFraDB?.sistEndret shouldBeCloseTo journalposthendelseDB.sistEndret

                coVerify(exactly = 0) { pdlClient.hentGjeldendeIdent(any()) }
                coVerify(exactly = 0) { saksbehandlingApiClient.hentEllerOpprettSaksnummer(any(), any()) }
                coVerify(exactly = 0) { dokarkivClient.knyttSakTilJournalpost(any(), any(), any(), any()) }
                coVerify(exactly = 0) { dokarkivClient.ferdigstillJournalpost(any()) }
                coVerify(exactly = 0) { oppgaveClient.opprettOppgave(any(), any()) }
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - journalpost er ikke journalfort, har oppgave, finnes ikke i db - ignorerer journalposthendelse`() = medKontekst {
        withMigratedDb(runIsolated = true) { testDataHelper ->
            runTest {
                coEvery { safJournalpostClient.getJournalpostMetadata(any()) } returns getJournalpostMetadata().right()
                coEvery { oppgaveClient.finnOppgaver(any(), any(), any()) } returns FinnOppgaveResponse(
                    antallTreffTotalt = 1,
                    oppgaver = listOf(OppgaveResponse(oppgaveId)),
                ).right()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalposthendelseService = getJournalposthendelseService(journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(journalføringshendelseFraKafka())

                journalposthendelseRepo.hent(journalpostId) shouldBe null

                coVerify(exactly = 0) { pdlClient.hentGjeldendeIdent(any()) }
                coVerify(exactly = 0) { saksbehandlingApiClient.hentEllerOpprettSaksnummer(any(), any()) }
                coVerify(exactly = 0) { dokarkivClient.knyttSakTilJournalpost(any(), any(), any(), any()) }
                coVerify(exactly = 0) { dokarkivClient.ferdigstillJournalpost(any()) }
                coVerify(exactly = 0) { oppgaveClient.opprettOppgave(any(), any()) }
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - journalpost er journalfort, ingen oppgave og ikke ferdig behandlet i db - behandler journalposthendelse`() = medKontekst {
        withMigratedDb(runIsolated = true) { testDataHelper ->
            runTest {
                coEvery { safJournalpostClient.getJournalpostMetadata(any()) } returns getJournalpostMetadata(
                    erJournalfort = true,
                ).right()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalposthendelseService = getJournalposthendelseService(journalposthendelseRepo)
                val journalposthendelseDB = JournalposthendelseDB(
                    journalpostId = journalpostId,
                    fnr = fnr,
                    saksnummer = saksnummer,
                    brevkode = Brevkode.SØKNAD.brevkode,
                    journalpostOppdatertTidspunkt = nå(clock).minusMinutes(2),
                    journalpostFerdigstiltTidspunkt = nå(clock).minusMinutes(2),
                    opprettet = nå(clock).minusMinutes(2),
                    sistEndret = nå(clock).minusMinutes(2),
                )
                journalposthendelseRepo.lagre(journalposthendelseDB)

                journalposthendelseService.behandleJournalpostHendelse(journalføringshendelseFraKafka())

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalpostId)
                journalposthendelseFraDB shouldNotBe null
                journalposthendelseFraDB?.oppgaveId shouldBe oppgaveId.toString()
                journalposthendelseFraDB?.oppgavetype shouldBe OppgaveType.BEHANDLE_SAK
                journalposthendelseFraDB?.oppgaveOpprettetTidspunkt shouldBeCloseTo nå(clock)
                journalposthendelseFraDB?.sistEndret shouldBeCloseTo nå(clock)

                coVerify(exactly = 1) { pdlClient.hentGjeldendeIdent(fnr) }
                coVerify(exactly = 0) { saksbehandlingApiClient.hentEllerOpprettSaksnummer(any(), any()) }
                coVerify(exactly = 0) { dokarkivClient.knyttSakTilJournalpost(any(), any(), any(), any()) }
                coVerify(exactly = 0) { dokarkivClient.ferdigstillJournalpost(any()) }
                coVerify(exactly = 1) { oppgaveClient.opprettOppgave(match { it.oppgavetype == OppgaveType.BEHANDLE_SAK.kode && it.personident == fnr }, any()) }
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - ikke behandlet, mangler bruker - oppretter fordelingsoppgave`() = medKontekst {
        withMigratedDb(runIsolated = true) { testDataHelper ->
            runTest {
                coEvery { safJournalpostClient.getJournalpostMetadata(any()) } returns getJournalpostMetadata(brukerId = null).right()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalposthendelseService = getJournalposthendelseService(journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(journalføringshendelseFraKafka())

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalpostId)
                journalposthendelseFraDB shouldNotBe null
                journalposthendelseFraDB?.fnr shouldBe null
                journalposthendelseFraDB?.saksnummer shouldBe null
                journalposthendelseFraDB?.brevkode shouldBe Brevkode.SØKNAD.brevkode
                journalposthendelseFraDB?.journalpostOppdatertTidspunkt shouldBe null
                journalposthendelseFraDB?.journalpostFerdigstiltTidspunkt shouldBe null
                journalposthendelseFraDB?.oppgaveId shouldBe oppgaveId.toString()
                journalposthendelseFraDB?.oppgavetype shouldBe OppgaveType.FORDELING
                journalposthendelseFraDB?.oppgaveOpprettetTidspunkt shouldBeCloseTo nå(clock)
                journalposthendelseFraDB?.sistEndret shouldBeCloseTo nå(clock)

                coVerify(exactly = 0) { pdlClient.hentGjeldendeIdent(any()) }
                coVerify(exactly = 0) { saksbehandlingApiClient.hentEllerOpprettSaksnummer(any(), any()) }
                coVerify(exactly = 0) { dokarkivClient.knyttSakTilJournalpost(any(), any(), any(), any()) }
                coVerify(exactly = 0) { dokarkivClient.ferdigstillJournalpost(any()) }
                coVerify(exactly = 1) { oppgaveClient.opprettOppgave(match { it.oppgavetype == OppgaveType.FORDELING.kode && it.personident == null }, any()) }
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - ikke behandlet, klage - oppretter journalforingsoppgave`() = medKontekst {
        withMigratedDb(runIsolated = true) { testDataHelper ->
            runTest {
                val aktorId = "2345432"
                coEvery { safJournalpostClient.getJournalpostMetadata(any()) } returns getJournalpostMetadata(
                    brukerId = aktorId,
                    brukerIdType = BrukerIdType.AKTOERID,
                    brevkode = Brevkode.KLAGE,
                ).right()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalposthendelseService = getJournalposthendelseService(journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(journalføringshendelseFraKafka())

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalpostId)
                journalposthendelseFraDB shouldNotBe null
                journalposthendelseFraDB?.fnr shouldBe fnr
                journalposthendelseFraDB?.saksnummer shouldBe saksnummer
                journalposthendelseFraDB?.brevkode shouldBe Brevkode.KLAGE.brevkode
                journalposthendelseFraDB?.journalpostOppdatertTidspunkt shouldBeCloseTo nå(clock)
                journalposthendelseFraDB?.journalpostFerdigstiltTidspunkt shouldBe null
                journalposthendelseFraDB?.oppgaveId shouldBe oppgaveId.toString()
                journalposthendelseFraDB?.oppgavetype shouldBe OppgaveType.JOURNALFORING
                journalposthendelseFraDB?.oppgaveOpprettetTidspunkt shouldBeCloseTo nå(clock)
                journalposthendelseFraDB?.sistEndret shouldBeCloseTo nå(clock)

                coVerify(exactly = 1) { pdlClient.hentGjeldendeIdent(aktorId) }
                coVerify(exactly = 1) { saksbehandlingApiClient.hentEllerOpprettSaksnummer(fnr, any()) }
                coVerify(exactly = 1) {
                    dokarkivClient.knyttSakTilJournalpost(
                        journalpostId,
                        saksnummer,
                        fnr,
                        false,
                    )
                }
                coVerify(exactly = 0) { dokarkivClient.ferdigstillJournalpost(any()) }
                coVerify(exactly = 1) { oppgaveClient.opprettOppgave(match { it.oppgavetype == OppgaveType.JOURNALFORING.kode && it.personident == fnr && it.beskrivelse == tittel }, any()) }
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - ikke behandlet, papirsoknad - journalforer og oppretter behandle sak-oppgave`() = medKontekst {
        withMigratedDb(runIsolated = true) { testDataHelper ->
            runTest {
                coEvery { safJournalpostClient.getJournalpostMetadata(any()) } returns getJournalpostMetadata().right()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalposthendelseService = getJournalposthendelseService(journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(journalføringshendelseFraKafka())

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalpostId)
                journalposthendelseFraDB shouldNotBe null
                journalposthendelseFraDB?.fnr shouldBe fnr
                journalposthendelseFraDB?.saksnummer shouldBe saksnummer
                journalposthendelseFraDB?.brevkode shouldBe Brevkode.SØKNAD.brevkode
                journalposthendelseFraDB?.journalpostOppdatertTidspunkt shouldBeCloseTo nå(clock)
                journalposthendelseFraDB?.journalpostFerdigstiltTidspunkt shouldBeCloseTo nå(clock)
                journalposthendelseFraDB?.oppgaveId shouldBe oppgaveId.toString()
                journalposthendelseFraDB?.oppgavetype shouldBe OppgaveType.BEHANDLE_SAK
                journalposthendelseFraDB?.oppgaveOpprettetTidspunkt shouldBeCloseTo nå(clock)
                journalposthendelseFraDB?.sistEndret shouldBeCloseTo nå(clock)

                coVerify(exactly = 1) { pdlClient.hentGjeldendeIdent(fnr) }
                coVerify(exactly = 1) { saksbehandlingApiClient.hentEllerOpprettSaksnummer(fnr, any()) }
                coVerify(exactly = 1) {
                    dokarkivClient.knyttSakTilJournalpost(
                        journalpostId,
                        saksnummer,
                        fnr,
                        true,
                    )
                }
                coVerify(exactly = 1) { dokarkivClient.ferdigstillJournalpost(journalpostId) }
                coVerify(exactly = 1) { oppgaveClient.opprettOppgave(match { it.oppgavetype == OppgaveType.BEHANDLE_SAK.kode && it.personident == fnr }, any()) }
            }
        }
    }

    private fun uventetStatus() = HttpKlientError.UventetStatus(
        statusCode = 500,
        body = "{}",
        metadata = tomHttpKlientMetadata(500),
    )
}
