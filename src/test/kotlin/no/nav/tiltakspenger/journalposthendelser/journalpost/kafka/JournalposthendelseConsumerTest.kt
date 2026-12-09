package no.nav.tiltakspenger.journalposthendelser.journalpost.kafka

import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.test.runTest
import no.nav.joarkjournalfoeringhendelser.JournalfoeringHendelseRecord
import no.nav.tiltakspenger.journalposthendelser.journalpost.JournalpostService
import no.nav.tiltakspenger.journalposthendelser.journalpost.JournalposthendelseService
import no.nav.tiltakspenger.journalposthendelser.journalpost.OppgaveService
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.dokarkiv.DokarkivClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.oppgave.FinnOppgaveResponse
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.oppgave.OppgaveClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.pdl.PdlClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.saf.SafJournalpostClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.http.saksbehandlingapi.SaksbehandlingApiClient
import no.nav.tiltakspenger.journalposthendelser.journalpost.repository.JournalposthendelseRepo
import no.nav.tiltakspenger.journalposthendelser.testutils.journalposthendelseRepoUtenDb
import no.nav.tiltakspenger.journalposthendelser.testutils.lokalAvroKafkaConfig
import no.nav.tiltakspenger.journalposthendelser.testutils.nesteJournalpostId
import no.nav.tiltakspenger.journalposthendelser.testutils.testTokenProvider
import no.nav.tiltakspenger.journalposthendelser.testutils.withMigratedDb
import no.nav.tiltakspenger.libs.common.JournalpostId
import no.nav.tiltakspenger.libs.common.fixedClock
import no.nav.tiltakspenger.libs.httpklient.infra.transport.FakeHttpTransport
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class JournalposthendelseConsumerTest {
    private class TestKontekst(
        repo: JournalposthendelseRepo = journalposthendelseRepoUtenDb(),
    ) {
        val safTransport = FakeHttpTransport()
        val pdlTransport = FakeHttpTransport()
        val saksbehandlingTransport = FakeHttpTransport()
        val dokarkivTransport = FakeHttpTransport()
        val oppgaveTransport = FakeHttpTransport()

        val journalposthendelseService = JournalposthendelseService(
            safJournalpostClient = SafJournalpostClient("http://saf", fixedClock, testTokenProvider, transport = safTransport),
            journalposthendelseRepo = repo,
            pdlClient = PdlClient("http://pdl", fixedClock, testTokenProvider, transport = pdlTransport),
            journalpostService = JournalpostService(
                saksbehandlingApiClient = SaksbehandlingApiClient("http://saksbehandling-api", fixedClock, testTokenProvider, transport = saksbehandlingTransport),
                dokarkivClient = DokarkivClient("http://dokarkiv", fixedClock, testTokenProvider, transport = dokarkivTransport),
                journalposthendelseRepo = repo,
                clock = fixedClock,
            ),
            oppgaveService = OppgaveService(
                oppgaveClient = OppgaveClient("http://oppgave", fixedClock, testTokenProvider, transport = oppgaveTransport),
                journalposthendelseRepo = repo,
                clock = fixedClock,
            ),
            clock = fixedClock,
        )

        val consumer = JournalposthendelseConsumer(
            topic = "test-topic",
            avroKafkaConfig = lokalAvroKafkaConfig,
            journalposthendelseService = journalposthendelseService,
            clock = fixedClock,
            meterRegistry = SimpleMeterRegistry(),
        )

        fun køJournalførtJournalpost() {
            safTransport.leggIKøJson(
                """
                {
                  "data": {
                    "journalpost": {
                      "avsenderMottaker": null,
                      "bruker": null,
                      "datoOpprettet": "2024-01-02T03:04:05",
                      "dokumenter": [],
                      "journalposttype": "I",
                      "journalstatus": "JOURNALFOERT",
                      "kanal": null,
                      "kanalnavn": null,
                      "opprettetAvNavn": null,
                      "sak": null,
                      "skjerming": null,
                      "tema": "IND",
                      "temanavn": null,
                      "tittel": "Test"
                    }
                  },
                  "errors": null
                }
                """.trimIndent(),
            )
            oppgaveTransport.leggIKøJson(FinnOppgaveResponse(antallTreffTotalt = 0, oppgaver = emptyList()))
        }
    }

    @Test
    fun `prosesserer JournalpostMottatt-hendelser for tiltakspenger`() {
        withMigratedDb { testDataHelper ->
            runTest {
                val journalpostId = nesteJournalpostId()
                val kontekst = TestKontekst(testDataHelper.journalposthendelseRepo)
                kontekst.køJournalførtJournalpost()
                val hendelseRecord = lagJournalfoeringHendelseRecord(
                    hendelsesType = "JournalpostMottatt",
                    temaNytt = "IND",
                    journalpostId = journalpostId,
                )

                kontekst.consumer.consume("key", hendelseRecord)

                kontekst.safTransport.mottatteKall.size shouldBe 1
                kontekst.safTransport.mottatteKall.single().bodyTekst shouldContain journalpostId.toString()
            }
        }
    }

    @Test
    fun `prosesserer TemaEndret-hendelser for tiltakspenger`() {
        withMigratedDb { testDataHelper ->
            runTest {
                val journalpostId = nesteJournalpostId()
                val kontekst = TestKontekst(testDataHelper.journalposthendelseRepo)
                kontekst.køJournalførtJournalpost()
                val hendelseRecord = lagJournalfoeringHendelseRecord(
                    hendelsesType = "TemaEndret",
                    temaNytt = "IND",
                    journalpostId = journalpostId,
                )

                kontekst.consumer.consume("key", hendelseRecord)

                kontekst.safTransport.mottatteKall.size shouldBe 1
                kontekst.safTransport.mottatteKall.single().bodyTekst shouldContain journalpostId.toString()
            }
        }
    }

    @Test
    fun `kaster nar behandlingen feiler, slik at hendelsen forsokes pa nytt`() = runTest {
        val kontekst = TestKontekst()
        kontekst.safTransport.leggIKøJson("""{"data": {"journalpost": null}, "errors": null}""")
        val hendelseRecord = lagJournalfoeringHendelseRecord(
            hendelsesType = "JournalpostMottatt",
            temaNytt = "IND",
        )

        shouldThrow<IllegalStateException> {
            kontekst.consumer.consume("key", hendelseRecord)
        }
    }

    @Test
    fun `run starter og stop stopper consumeren uten kjorende broker`() {
        val consumerUtenBroker = JournalposthendelseConsumer(
            topic = "test-topic-run-stop",
            avroKafkaConfig = lokalAvroKafkaConfig,
            journalposthendelseService = TestKontekst().journalposthendelseService,
            clock = fixedClock,
            meterRegistry = SimpleMeterRegistry(),
        )

        val job = consumerUtenBroker.run()
        consumerUtenBroker.stop()

        job.isCompleted shouldBe true
    }

    @Test
    fun `default kafka-config utenfor Nais konstrueres uten miljølesing`() {
        // Utelatt avroKafkaConfig-parameter evaluerer defaulten (lokal AvroKafkaConfig utenfor Nais) ved konstruksjon.
        shouldNotThrowAny {
            JournalposthendelseConsumer(
                topic = "test-topic-default-config",
                journalposthendelseService = TestKontekst().journalposthendelseService,
                clock = fixedClock,
                meterRegistry = SimpleMeterRegistry(),
            )
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["EndeligJournalført", "JournalpostUtgått"])
    fun `prosesserer ikke andre typer hendelser`(hendelsesType: String) = runTest {
        val kontekst = TestKontekst()
        val hendelseRecord = lagJournalfoeringHendelseRecord(
            hendelsesType = hendelsesType,
            temaNytt = "IND",
        )

        kontekst.consumer.consume("key", hendelseRecord)

        kontekst.safTransport.mottatteKall.size shouldBe 0
    }

    @ParameterizedTest
    @ValueSource(strings = ["AAP", "DAG", "SYM"])
    fun `prosesserer ikke andre temaer enn tiltakspenger`(temaNytt: String) = runTest {
        val kontekst = TestKontekst()
        val hendelseRecord = lagJournalfoeringHendelseRecord(
            hendelsesType = "JournalpostMottatt",
            temaNytt = temaNytt,
        )

        kontekst.consumer.consume("key", hendelseRecord)

        kontekst.safTransport.mottatteKall.size shouldBe 0
    }

    private fun lagJournalfoeringHendelseRecord(
        hendelsesType: String,
        temaNytt: String,
        journalpostId: JournalpostId = nesteJournalpostId(),
    ): JournalfoeringHendelseRecord = JournalfoeringHendelseRecord(
        "hendelseId",
        1,
        hendelsesType,
        journalpostId.toString().toLong(),
        "MOTTATT",
        "",
        temaNytt,
        "NAV_NO",
        "",
        "",
    )
}
