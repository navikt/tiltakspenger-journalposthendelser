package no.nav.tiltakspenger.journalposthendelser

import io.github.oshai.kotlinlogging.KLogger
import io.github.oshai.kotlinlogging.KotlinLogging
import no.nav.tiltakspenger.journalposthendelser.context.ApplicationContext
import no.nav.tiltakspenger.journalposthendelser.routes.setupRoutes
import no.nav.tiltakspenger.libs.ktor.common.oppstart.Bakgrunnsprosessoppsett
import no.nav.tiltakspenger.libs.ktor.common.oppstart.KafkaConsumerOppsett
import no.nav.tiltakspenger.libs.ktor.common.oppstart.prometheusMeterRegistry
import no.nav.tiltakspenger.libs.ktor.common.oppstart.startApp
import no.nav.tiltakspenger.libs.logging.maskert
import no.nav.tiltakspenger.libs.tid.zoneIdOslo
import java.time.Clock

fun main() {
    System.setProperty("logback.configurationFile", Configuration.logbackConfigurationFile)
    System.setProperty("org.apache.avro.SERIALIZABLE_PACKAGES", Configuration.avroSerializablePackages)

    val log = KotlinLogging.logger {}

    start(log = log, clock = Clock.system(zoneIdOslo))
}

fun start(
    log: KLogger,
    clock: Clock,
    port: Int = Configuration.httpPort,
    host: String = "0.0.0.0",
    isNais: Boolean = Configuration.isNais(),
    applicationContext: ApplicationContext = ApplicationContext(clock, prometheusMeterRegistry()),
) {
    Thread.setDefaultUncaughtExceptionHandler { _, e ->
        log.error(e.maskert()) { "Uhåndtert feil i tråd. ${applicationContext.sikkerlogg.seSikkerlogg}" }
        applicationContext.sikkerlogg.error(e) { "Uhåndtert feil i tråd: ${e.message}" }
    }
    log.info { "starting server" }

    startApp(
        log = log,
        port = port,
        host = host,
        isNais = isNais,
        oppsett = Bakgrunnsprosessoppsett(
            kafkaConsumers = if (isNais) {
                listOf(
                    KafkaConsumerOppsett(
                        navn = "journalposthendelse-consumer",
                        start = { applicationContext.journalposthendelseConsumer.run() },
                        stopp = { applicationContext.journalposthendelseConsumer.stop() },
                    ),
                )
            } else {
                emptyList()
            },
        ),
    ) { readiness ->
        setupRoutes(readiness = readiness, meterRegistry = applicationContext.meterRegistry)
    }
}
