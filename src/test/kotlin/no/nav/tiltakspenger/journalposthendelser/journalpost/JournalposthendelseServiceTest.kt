package no.nav.tiltakspenger.journalposthendelser.journalpost

import arrow.core.left
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import kotlinx.coroutines.test.runTest
import no.nav.tiltakspenger.journalposthendelser.journalpost.domene.Brevkode
import no.nav.tiltakspenger.journalposthendelser.journalpost.domene.JournalposthendelseIkkeBehandlet
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.dokarkiv.DokarkivClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.dokarkiv.OppdaterJournalpostRequest
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.oppgave.FinnOppgaveResponse
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.oppgave.OppgaveClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.oppgave.OppgaveResponse
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.oppgave.OppgaveType
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.oppgave.OpprettOppgaveRequest
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.pdl.PdlClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.saf.BrukerIdType
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.saf.SafJournalpostClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.saksbehandlingapi.FnrDTO
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.saksbehandlingapi.SaksbehandlingApiClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.saksbehandlingapi.SaksnummerResponse
import no.nav.tiltakspenger.journalposthendelser.journalpost.kafka.JournalføringshendelseFraKafka
import no.nav.tiltakspenger.journalposthendelser.journalpost.repository.JournalposthendelseDB
import no.nav.tiltakspenger.journalposthendelser.journalpost.repository.JournalposthendelseRepo
import no.nav.tiltakspenger.journalposthendelser.testutils.fnrGenerator
import no.nav.tiltakspenger.journalposthendelser.testutils.nesteJournalpostId
import no.nav.tiltakspenger.journalposthendelser.testutils.shouldBeCloseTo
import no.nav.tiltakspenger.journalposthendelser.testutils.testTokenProvider
import no.nav.tiltakspenger.journalposthendelser.testutils.withMigratedDb
import no.nav.tiltakspenger.libs.common.TikkendeKlokke
import no.nav.tiltakspenger.libs.common.fixedClock
import no.nav.tiltakspenger.libs.common.nå
import no.nav.tiltakspenger.libs.httpklient.infra.transport.FakeHttpTransport
import no.nav.tiltakspenger.libs.json.objectMapper
import org.junit.jupiter.api.Test
import tools.jackson.module.kotlin.readValue
import java.time.Clock
import java.time.LocalDateTime

class JournalposthendelseServiceTest {
    private val saksnummer = "34567"
    private val oppgaveId = 9876
    private val tittel = "Klage på tiltakspenger"

    private inner class TestKontekst {
        val journalpostId = nesteJournalpostId()
        val fnr = fnrGenerator.generer().verdi
        val clock: Clock = TikkendeKlokke()
        val safTransport = FakeHttpTransport()
        val pdlTransport = FakeHttpTransport()
        val saksbehandlingTransport = FakeHttpTransport()
        val dokarkivTransport = FakeHttpTransport()
        val oppgaveTransport = FakeHttpTransport()

        val safJournalpostClient = SafJournalpostClient("http://saf", fixedClock, testTokenProvider, transport = safTransport)
        val pdlClient = PdlClient("http://pdl", fixedClock, testTokenProvider, transport = pdlTransport)
        val saksbehandlingApiClient = SaksbehandlingApiClient("http://saksbehandling-api", fixedClock, testTokenProvider, transport = saksbehandlingTransport)
        val dokarkivClient = DokarkivClient("http://dokarkiv", fixedClock, testTokenProvider, transport = dokarkivTransport)
        val oppgaveClient = OppgaveClient("http://oppgave", fixedClock, testTokenProvider, transport = oppgaveTransport)

        fun køSafJournalpost(
            brukerId: String? = fnr,
            brukerIdType: BrukerIdType? = BrukerIdType.FNR,
            erJournalfort: Boolean = false,
            brevkode: Brevkode? = Brevkode.SØKNAD,
            datoOpprettet: LocalDateTime? = nå(clock).minusMinutes(2),
        ) {
            val brukerJson = """{"id": ${brukerId?.let { "\"$it\"" } ?: "null"}, "type": ${brukerIdType?.let { "\"${it.name}\"" } ?: "null"}}"""
            val dokumenterJson = brevkode?.let {
                """[{"brevkode": "${it.brevkode}", "dokumentInfoId": "1", "tittel": "$tittel", "dokumentvarianter": [{"variantformat": "ARKIV"}]}]"""
            } ?: "[]"
            val datoJson = datoOpprettet?.let { "\"$it\"" } ?: "null"
            val status = if (erJournalfort) "JOURNALFOERT" else "MOTTATT"
            safTransport.leggIKøJson(
                """
                {
                  "data": {
                    "journalpost": {
                      "avsenderMottaker": null,
                      "bruker": $brukerJson,
                      "datoOpprettet": $datoJson,
                      "dokumenter": $dokumenterJson,
                      "journalposttype": "I",
                      "journalstatus": "$status",
                      "kanal": null,
                      "kanalnavn": null,
                      "opprettetAvNavn": null,
                      "sak": null,
                      "skjerming": null,
                      "tema": "IND",
                      "temanavn": null,
                      "tittel": "$tittel"
                    }
                  },
                  "errors": null
                }
                """.trimIndent(),
            )
        }

        fun køPdlIdent(ident: String = fnr) {
            pdlTransport.leggIKøJson(
                """
                {
                  "data": {
                    "hentIdenter": {
                      "identer": [
                        {"gruppe": "FOLKEREGISTERIDENT", "ident": "$ident"}
                      ]
                    }
                  },
                  "errors": null
                }
                """.trimIndent(),
            )
        }

        fun køSaksnummer(saksnummer: String = this@JournalposthendelseServiceTest.saksnummer) {
            saksbehandlingTransport.leggIKøJson(SaksnummerResponse(saksnummer))
        }

        fun køDokarkivOk() {
            dokarkivTransport.leggIKøTomRespons(200)
        }

        fun køIngenÅpneOppgaver() {
            oppgaveTransport.leggIKøJson(FinnOppgaveResponse(antallTreffTotalt = 0, oppgaver = emptyList()))
        }

        fun køÅpenOppgave(id: Int = oppgaveId) {
            oppgaveTransport.leggIKøJson(FinnOppgaveResponse(antallTreffTotalt = 1, oppgaver = listOf(OppgaveResponse(id))))
        }

        fun køOpprettOppgave(id: Int = oppgaveId) {
            oppgaveTransport.leggIKøJson(OppgaveResponse(id), statusCode = 201)
        }

        fun opprettOppgaveKall(): List<OpprettOppgaveRequest> = oppgaveTransport.mottatteKall
            .filter { it.metode == "POST" }
            .map { objectMapper.readValue<OpprettOppgaveRequest>(it.bodyTekst) }

        fun knyttSakKall(): List<OppdaterJournalpostRequest> = dokarkivTransport.mottatteKall
            .filter { it.metode == "PUT" }
            .map { objectMapper.readValue<OppdaterJournalpostRequest>(it.bodyTekst) }

        fun ferdigstillKall() = dokarkivTransport.mottatteKall
            .filter { it.metode == "PATCH" }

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

    @Test
    fun `behandleJournalpostHendelse - saf-klient feiler - returnerer JournalposthendelseIkkeBehandlet`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                safTransport.leggIKøJson("""{"data": {"journalpost": null}, "errors": null}""")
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
        withMigratedDb { testDataHelper ->
            runTest {
                safTransport.leggIKøStatusForAlleForsøk(500, body = "{}")
                val journalposthendelseService = getJournalposthendelseService(testDataHelper.journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(
                    journalføringshendelseFraKafka(),
                ) shouldBe JournalposthendelseIkkeBehandlet.left()
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - saf svarer med graphql-feil - returnerer JournalposthendelseIkkeBehandlet`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                safTransport.leggIKøJson(
                    """
                    {
                      "data": null,
                      "errors": [
                        {
                          "message": "Serverfeil",
                          "locations": null,
                          "path": null,
                          "extensions": {"code": "server_error", "classification": null}
                        }
                      ]
                    }
                    """.trimIndent(),
                )
                val journalposthendelseService = getJournalposthendelseService(testDataHelper.journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(
                    journalføringshendelseFraKafka(),
                ) shouldBe JournalposthendelseIkkeBehandlet.left()
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - pdl-kallet feiler - returnerer JournalposthendelseIkkeBehandlet`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køSafJournalpost()
                køIngenÅpneOppgaver()
                pdlTransport.leggIKøStatusForAlleForsøk(500, body = "{}")
                val journalposthendelseService = getJournalposthendelseService(testDataHelper.journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(
                    journalføringshendelseFraKafka(),
                ) shouldBe JournalposthendelseIkkeBehandlet.left()

                opprettOppgaveKall().size shouldBe 0
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - pdl svarer med graphql-feil - returnerer JournalposthendelseIkkeBehandlet`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køSafJournalpost()
                køIngenÅpneOppgaver()
                pdlTransport.leggIKøJson(
                    """
                    {
                      "data": null,
                      "errors": [
                        {
                          "message": "Serverfeil",
                          "locations": null,
                          "path": null,
                          "extensions": {"code": "server_error", "classification": null}
                        }
                      ]
                    }
                    """.trimIndent(),
                )
                val journalposthendelseService = getJournalposthendelseService(testDataHelper.journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(
                    journalføringshendelseFraKafka(),
                ) shouldBe JournalposthendelseIkkeBehandlet.left()

                opprettOppgaveKall().size shouldBe 0
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - mangler datoOpprettet og brevkode - behandler og oppretter journalforingsoppgave`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køSafJournalpost(brevkode = null, datoOpprettet = null)
                køIngenÅpneOppgaver()
                køPdlIdent()
                køSaksnummer()
                køDokarkivOk()
                køIngenÅpneOppgaver()
                køOpprettOppgave()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalposthendelseService = getJournalposthendelseService(journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(journalføringshendelseFraKafka())

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalpostId)
                journalposthendelseFraDB shouldNotBe null
                journalposthendelseFraDB?.brevkode shouldBe null
                journalposthendelseFraDB?.oppgavetype shouldBe OppgaveType.JOURNALFORING

                val request = opprettOppgaveKall().single()
                request.oppgavetype shouldBe OppgaveType.JOURNALFORING.kode
                request.personident shouldBe fnr
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - meldekort - behandler og oppretter journalforingsoppgave`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køSafJournalpost(brevkode = Brevkode.MELDEKORT)
                køIngenÅpneOppgaver()
                køPdlIdent()
                køSaksnummer()
                køDokarkivOk()
                køIngenÅpneOppgaver()
                køOpprettOppgave()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalposthendelseService = getJournalposthendelseService(journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(journalføringshendelseFraKafka())

                val journalposthendelseFraDB = journalposthendelseRepo.hent(journalpostId)
                journalposthendelseFraDB shouldNotBe null
                journalposthendelseFraDB?.brevkode shouldBe Brevkode.MELDEKORT.brevkode
                journalposthendelseFraDB?.oppgavetype shouldBe OppgaveType.JOURNALFORING

                val request = opprettOppgaveKall().single()
                request.oppgavetype shouldBe OppgaveType.JOURNALFORING.kode
                request.personident shouldBe fnr
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - journalpost er journalfort, ingen oppgave, finnes ikke i db - ignorerer journalposthendelse`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køSafJournalpost(erJournalfort = true)
                køIngenÅpneOppgaver()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalposthendelseService = getJournalposthendelseService(journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(
                    journalføringshendelseFraKafka(
                        journalpostStatus = "JOURNALFOERT",
                    ),
                )

                journalposthendelseRepo.hent(journalpostId) shouldBe null

                pdlTransport.mottatteKall.size shouldBe 0
                saksbehandlingTransport.mottatteKall.size shouldBe 0
                dokarkivTransport.mottatteKall.size shouldBe 0
                opprettOppgaveKall().size shouldBe 0
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - journalpost er journalfort, ingen oppgave, ferdig behandlet i db - ignorerer journalposthendelse`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køSafJournalpost(erJournalfort = true)
                køIngenÅpneOppgaver()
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

                pdlTransport.mottatteKall.size shouldBe 0
                saksbehandlingTransport.mottatteKall.size shouldBe 0
                dokarkivTransport.mottatteKall.size shouldBe 0
                opprettOppgaveKall().size shouldBe 0
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - journalpost er ikke journalfort, har oppgave, finnes ikke i db - ignorerer journalposthendelse`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køSafJournalpost()
                køÅpenOppgave()
                val journalposthendelseRepo = testDataHelper.journalposthendelseRepo
                val journalposthendelseService = getJournalposthendelseService(journalposthendelseRepo)

                journalposthendelseService.behandleJournalpostHendelse(journalføringshendelseFraKafka())

                journalposthendelseRepo.hent(journalpostId) shouldBe null

                pdlTransport.mottatteKall.size shouldBe 0
                saksbehandlingTransport.mottatteKall.size shouldBe 0
                dokarkivTransport.mottatteKall.size shouldBe 0
                opprettOppgaveKall().size shouldBe 0
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - journalpost er journalfort, ingen oppgave og ikke ferdig behandlet i db - behandler journalposthendelse`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køSafJournalpost(erJournalfort = true)
                køIngenÅpneOppgaver()
                køPdlIdent()
                køIngenÅpneOppgaver()
                køOpprettOppgave()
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

                pdlTransport.mottatteKall.size shouldBe 1
                pdlTransport.mottatteKall.single().bodyTekst shouldContain fnr
                saksbehandlingTransport.mottatteKall.size shouldBe 0
                dokarkivTransport.mottatteKall.size shouldBe 0

                val request = opprettOppgaveKall().single()
                request.oppgavetype shouldBe OppgaveType.BEHANDLE_SAK.kode
                request.personident shouldBe fnr
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - ikke behandlet, mangler bruker - oppretter fordelingsoppgave`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køSafJournalpost(brukerId = null)
                køIngenÅpneOppgaver()
                køIngenÅpneOppgaver()
                køOpprettOppgave()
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

                pdlTransport.mottatteKall.size shouldBe 0
                saksbehandlingTransport.mottatteKall.size shouldBe 0
                dokarkivTransport.mottatteKall.size shouldBe 0

                val request = opprettOppgaveKall().single()
                request.oppgavetype shouldBe OppgaveType.FORDELING.kode
                request.personident shouldBe null
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - ikke behandlet, klage - oppretter journalforingsoppgave`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                val aktorId = "2345432"
                køSafJournalpost(
                    brukerId = aktorId,
                    brukerIdType = BrukerIdType.AKTOERID,
                    brevkode = Brevkode.KLAGE,
                )
                køIngenÅpneOppgaver()
                køPdlIdent()
                køSaksnummer()
                køDokarkivOk()
                køIngenÅpneOppgaver()
                køOpprettOppgave()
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

                pdlTransport.mottatteKall.size shouldBe 1
                pdlTransport.mottatteKall.single().bodyTekst shouldContain aktorId
                saksbehandlingTransport.mottatteKall.size shouldBe 1
                objectMapper.readValue<FnrDTO>(saksbehandlingTransport.mottatteKall.single().bodyTekst).fnr shouldBe fnr

                val oppdaterRequest = knyttSakKall().single()
                oppdaterRequest.sak.fagsakId shouldBe saksnummer
                oppdaterRequest.bruker.id shouldBe fnr
                oppdaterRequest.avsenderMottaker shouldBe null
                ferdigstillKall().size shouldBe 0

                val request = opprettOppgaveKall().single()
                request.oppgavetype shouldBe OppgaveType.JOURNALFORING.kode
                request.personident shouldBe fnr
                request.beskrivelse shouldBe tittel
            }
        }
    }

    @Test
    fun `behandleJournalpostHendelse - ikke behandlet, papirsoknad - journalforer og oppretter behandle sak-oppgave`() = medKontekst {
        withMigratedDb { testDataHelper ->
            runTest {
                køSafJournalpost()
                køIngenÅpneOppgaver()
                køPdlIdent()
                køSaksnummer()
                køDokarkivOk()
                køDokarkivOk()
                køIngenÅpneOppgaver()
                køOpprettOppgave()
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

                pdlTransport.mottatteKall.size shouldBe 1
                pdlTransport.mottatteKall.single().bodyTekst shouldContain fnr
                saksbehandlingTransport.mottatteKall.size shouldBe 1
                objectMapper.readValue<FnrDTO>(saksbehandlingTransport.mottatteKall.single().bodyTekst).fnr shouldBe fnr

                val oppdaterRequest = knyttSakKall().single()
                oppdaterRequest.sak.fagsakId shouldBe saksnummer
                oppdaterRequest.bruker.id shouldBe fnr
                oppdaterRequest.avsenderMottaker?.id shouldBe fnr
                ferdigstillKall().size shouldBe 1
                ferdigstillKall().single().uri.path shouldBe "/rest/journalpostapi/v1/journalpost/$journalpostId/ferdigstill"

                val request = opprettOppgaveKall().single()
                request.oppgavetype shouldBe OppgaveType.BEHANDLE_SAK.kode
                request.personident shouldBe fnr
            }
        }
    }
}
