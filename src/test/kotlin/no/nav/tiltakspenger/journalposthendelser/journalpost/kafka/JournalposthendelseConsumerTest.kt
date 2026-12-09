package no.nav.tiltakspenger.journalposthendelser.journalpost.kafka

import arrow.core.left
import arrow.core.right
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import no.nav.joarkjournalfoeringhendelser.JournalfoeringHendelseRecord
import no.nav.tiltakspenger.journalposthendelser.journalpost.JournalposthendelseService
import no.nav.tiltakspenger.journalposthendelser.journalpost.domene.JournalposthendelseIkkeBehandlet
import no.nav.tiltakspenger.journalposthendelser.testutils.lokalAvroKafkaConfig
import no.nav.tiltakspenger.libs.common.fixedClock
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class JournalposthendelseConsumerTest {
    private class TestKontekst {
        val journalposthendelseService = mockk<JournalposthendelseService>()
        val consumer = JournalposthendelseConsumer(
            topic = "test-topic",
            avroKafkaConfig = lokalAvroKafkaConfig,
            journalposthendelseService = journalposthendelseService,
            clock = fixedClock,
            meterRegistry = SimpleMeterRegistry(),
        )
    }

    fun journalføringshendelseFraKafka(
        hendelsesType: String = "TemaEndret",
    ) = JournalføringshendelseFraKafka(
        hendelsesId = "hendelseId",
        versjon = 1,
        hendelsesType = hendelsesType,
        journalpostId = "12345",
        journalpostStatus = "MOTTATT",
        temaGammelt = null,
        temaNytt = "IND",
        mottaksKanal = "NAV_NO",
        kanalReferanseId = null,
        behandlingstema = null,
    )

    @Test
    fun `prosesserer JournalpostMottatt-hendelser for tiltakspenger`() = runTest {
        val kontekst = TestKontekst()
        val hendelseRecord = lagMockkJournalfoeringHendelseRecord(
            hendelsesType = "JournalpostMottatt",
            temaNytt = "IND",
        )

        coEvery { kontekst.journalposthendelseService.behandleJournalpostHendelse(any()) } returns Unit.right()

        kontekst.consumer.consume("key", hendelseRecord)

        coVerify { kontekst.journalposthendelseService.behandleJournalpostHendelse(journalføringshendelseFraKafka(hendelsesType = "JournalpostMottatt")) }
    }

    @Test
    fun `prosesserer TemaEndret-hendelser for tiltakspenger`() = runTest {
        val kontekst = TestKontekst()
        val hendelseRecord = lagMockkJournalfoeringHendelseRecord(
            hendelsesType = "TemaEndret",
            temaNytt = "IND",
        )

        coEvery { kontekst.journalposthendelseService.behandleJournalpostHendelse(any()) } returns Unit.right()

        kontekst.consumer.consume("key", hendelseRecord)

        coVerify { kontekst.journalposthendelseService.behandleJournalpostHendelse(journalføringshendelseFraKafka(hendelsesType = "TemaEndret")) }
    }

    @Test
    fun `kaster nar behandlingen feiler, slik at hendelsen forsokes pa nytt`() = runTest {
        val kontekst = TestKontekst()
        val hendelseRecord = lagMockkJournalfoeringHendelseRecord(
            hendelsesType = "JournalpostMottatt",
            temaNytt = "IND",
        )

        coEvery { kontekst.journalposthendelseService.behandleJournalpostHendelse(any()) } returns JournalposthendelseIkkeBehandlet.left()

        shouldThrow<IllegalStateException> {
            kontekst.consumer.consume("key", hendelseRecord)
        }
    }

    @Test
    fun `run starter og stop stopper consumeren uten kjorende broker`() {
        val consumerUtenBroker = JournalposthendelseConsumer(
            topic = "test-topic-run-stop",
            avroKafkaConfig = lokalAvroKafkaConfig,
            journalposthendelseService = mockk<JournalposthendelseService>(),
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
                journalposthendelseService = mockk<JournalposthendelseService>(),
                clock = fixedClock,
                meterRegistry = SimpleMeterRegistry(),
            )
        }
    }

    @ParameterizedTest
    @ValueSource(strings = ["EndeligJournalført", "JournalpostUtgått"])
    fun `prosesserer ikke andre typer hendelser`(hendelsesType: String) = runTest {
        val kontekst = TestKontekst()
        val hendelseRecord = lagMockkJournalfoeringHendelseRecord(
            hendelsesType = hendelsesType,
            temaNytt = "IND",
        )

        kontekst.consumer.consume("key", hendelseRecord)

        coVerify(exactly = 0) { kontekst.journalposthendelseService.behandleJournalpostHendelse(any()) }
    }

    @ParameterizedTest
    @ValueSource(strings = ["AAP", "DAG", "SYM"])
    fun `prosesserer ikke andre temaer enn tiltakspenger`(temaNytt: String) = runTest {
        val kontekst = TestKontekst()
        val hendelseRecord = lagMockkJournalfoeringHendelseRecord(
            hendelsesType = "JournalpostMottatt",
            temaNytt = temaNytt,
        )

        kontekst.consumer.consume("key", hendelseRecord)

        coVerify(exactly = 0) { kontekst.journalposthendelseService.behandleJournalpostHendelse(any()) }
    }

    fun lagMockkJournalfoeringHendelseRecord(
        hendelsesType: String,
        temaNytt: String,
    ): JournalfoeringHendelseRecord {
        val hendelseRecord = mockk<JournalfoeringHendelseRecord>(relaxed = true)
        every { hendelseRecord.hendelsesType } returns hendelsesType
        every { hendelseRecord.temaNytt } returns temaNytt
        every { hendelseRecord.journalpostId } returns (12345L)
        every { hendelseRecord.mottaksKanal } returns ("NAV_NO")
        every { hendelseRecord.hendelsesId } returns ("hendelseId")
        every { hendelseRecord.versjon } returns (1)
        every { hendelseRecord.temaGammelt } returns (null)
        every { hendelseRecord.kanalReferanseId } returns (null)
        every { hendelseRecord.behandlingstema } returns (null)
        every { hendelseRecord.journalpostStatus } returns ("MOTTATT")

        return hendelseRecord
    }
}
