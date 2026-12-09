package no.nav.tiltakspenger.journalposthendelser.testutils

import io.github.oshai.kotlinlogging.KotlinLogging
import no.nav.tiltakspenger.journalposthendelser.journalpost.repository.JournalposthendelseRepo
import no.nav.tiltakspenger.libs.common.JournalpostId
import no.nav.tiltakspenger.libs.common.TikkendeKlokke
import no.nav.tiltakspenger.libs.persistering.infra.PostgresSessionFactory
import no.nav.tiltakspenger.libs.persistering.infra.SessionCounter
import java.io.PrintWriter
import java.sql.Connection
import java.time.Clock
import java.util.concurrent.ThreadLocalRandom
import java.util.logging.Logger
import javax.sql.DataSource

class TestDataHelper(
    dataSource: DataSource,
    val clock: Clock,
) {
    private val log = KotlinLogging.logger {}
    private val sessionCounter = SessionCounter(log)
    val sessionFactory = PostgresSessionFactory(dataSource, sessionCounter)
    val journalposthendelseRepo = JournalposthendelseRepo(sessionFactory)
}

private val dbManager = TestDatabaseManager()

/** Gir en ny, unik [JournalpostId] slik at parallelle tester på delt database ikke kolliderer. */
fun nesteJournalpostId(): JournalpostId =
    JournalpostId(ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_999_999_999L).toString())

/**
 * Repo som feiler umiddelbart dersom databasen røres.
 * Brukes i tester som konstruerer `JournalposthendelseService` uten å trenge database.
 */
fun journalposthendelseRepoUtenDb(): JournalposthendelseRepo {
    val log = KotlinLogging.logger {}
    val ubruktDataSource = object : DataSource {
        override fun getConnection(): Connection = throw UnsupportedOperationException("Skal ikke kalle database i denne testen")
        override fun getConnection(username: String?, password: String?): Connection = throw UnsupportedOperationException("Skal ikke kalle database i denne testen")
        override fun getLogWriter(): PrintWriter? = null
        override fun setLogWriter(out: PrintWriter?) = Unit
        override fun setLoginTimeout(seconds: Int) = Unit
        override fun getLoginTimeout(): Int = 0
        override fun getParentLogger(): Logger = Logger.getGlobal()
        override fun <T : Any?> unwrap(iface: Class<T>?): T = throw UnsupportedOperationException()
        override fun isWrapperFor(iface: Class<*>?): Boolean = false
    }
    return JournalposthendelseRepo(PostgresSessionFactory(ubruktDataSource, SessionCounter(log)))
}

/**
 * @param runIsolated Tømmer databasen før denne testen for kjøre i isolasjon.
 * Brukes når man gjør operasjoner på tvers av saker.
 */
fun withMigratedDb(
    runIsolated: Boolean = false,
    clock: Clock = TikkendeKlokke(),
    test: (TestDataHelper) -> Unit,
) {
    dbManager.withMigratedDbTestDataHelper(runIsolated = runIsolated, test = test, clock = clock)
}
