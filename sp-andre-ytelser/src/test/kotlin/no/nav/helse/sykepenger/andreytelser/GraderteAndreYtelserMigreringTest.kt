package no.nav.helse.sykepenger.andreytelser

import com.github.navikt.tbd_libs.personpseudoid.Identitetsnummer
import kotliquery.queryOf
import kotliquery.sessionOf
import no.nav.sykepenger.libs.ktor.auth.NavIdent
import no.nav.sykepenger.libs.postgres.TestDatabase
import no.nav.sykepenger.libs.testing.assertions.assertEqualsByMicrosecond
import no.nav.sykepenger.libs.testing.testdata.jan
import no.nav.sykepenger.libs.testing.testdata.lagIdentitetsnummer
import no.nav.sykepenger.libs.testing.testdata.lagNavIdent
import no.nav.sykepenger.libs.testing.testdata.lagOrganisasjonsnummer
import org.flywaydb.core.Flyway
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class GraderteAndreYtelserMigreringTest {
    private val testDatabase = TestDatabase.start()

    @AfterAll
    fun stoppDatabasen() {
        testDatabase.stop()
    }

    @Test
    fun `eksisterende hendelser med dager blir hendelser med endringer`() {
        Flyway
            .configure()
            .dataSource(testDatabase.dataSource)
            .locations("classpath:db/migration")
            .target("7")
            .load()
            .migrate()
        val identitetsnummer = Identitetsnummer(lagIdentitetsnummer())
        val arbeidstaker = GraderteAndreYtelserId(identitetsnummer, Yrkesaktivitetstype.ARBEIDSTAKER, lagOrganisasjonsnummer())
        val frilans = GraderteAndreYtelserId(identitetsnummer, Yrkesaktivitetstype.FRILANS, null)
        val ident = NavIdent(lagNavIdent())
        val tidspunkt = Instant.now()
        // UUIDv7-er sorteres etter tid, så den gamle avspillingsrekkefølgen var versjon
        val første = UUID.fromString("01900000-0000-7000-8000-000000000001")
        val andre = UUID.fromString("01900000-0000-7000-8000-000000000002")
        val frilansVersjon = UUID.fromString("01900000-0000-7000-8000-000000000003")
        settInnGammelHendelse(
            andre,
            arbeidstaker,
            tidspunkt,
            ident,
            """[
              ${gammelDag("2024-01-02", "{}", 80, 20, 80, "fjernet", fra = """{"FORELDREPENGER":50}""")},
              ${gammelDag("2024-01-03", """{"FORELDREPENGER":50}""", 30, 20, 80, "endret")}
            ]""",
        )
        settInnGammelHendelse(
            første,
            arbeidstaker,
            tidspunkt,
            ident,
            """[
              ${gammelDag("2024-01-01", """{"FORELDREPENGER":50}""", 30, 20, 80, "første")},
              ${gammelDag("2024-01-02", """{"FORELDREPENGER":50}""", 30, 20, 80, "første")},
              ${gammelDag("2024-01-04", """{"FORELDREPENGER":50}""", 30, 20, 80, "første")},
              ${gammelDag("2024-01-03", """{"FORELDREPENGER":40}""", 40, 20, 80, "første")}
            ]""",
        )
        settInnGammelHendelse(
            frilansVersjon,
            frilans,
            tidspunkt,
            ident,
            """[
              ${gammelDag("2024-01-01", """{"PLEIEPENGER":100}""", 0, 0, 100, "frilans")},
              ${gammelDag("2024-01-01", """{"PLEIEPENGER":60}""", 40, 0, 100, "siste vinner")}
            ]""",
        )

        testDatabase.migrer()

        val hentet = sessionOf(testDatabase.dataSource).use { PostgresGraderteAndreYtelserRepository(it).finn(arbeidstaker) }
        assertNotNull(hentet)
        assertEquals(listOf(1L, 2L), hentet.events.map { it.sekvensnummer })
        assertEquals(listOf(første, andre), hentet.events.map { it.versjonId.verdi })
        assertEquals(listOf(første, andre), hentet.events.map { it.handlingId.verdi })
        hentet.events.forEach { assertEqualsByMicrosecond(tidspunkt, it.tidspunkt) }
        assertEquals(listOf(ident, ident), hentet.events.map { it.utførtAvSaksbehandlerIdent })
        val foreldrepenger50 = lagYtelsesfordeling(sykdomsgrad = 30, arbeidsgrad = 20)
        val foreldrepenger40 = lagYtelsesfordeling(mapOf(GraderteAndreYtelserType.FORELDREPENGER to 40), sykdomsgrad = 40, arbeidsgrad = 20)
        assertEquals(
            listOf(
                lagEndring(foreldrepenger50, 1 jan 2024, 2 jan 2024, 4 jan 2024, begrunnelse = "første"),
                lagEndring(foreldrepenger40, 3 jan 2024, begrunnelse = "første"),
            ),
            hentet.events[0].endringer,
        )
        assertEquals(
            listOf(
                lagEndring(null, 2 jan 2024, begrunnelse = "fjernet"),
                lagEndring(foreldrepenger50, 3 jan 2024, begrunnelse = "endret"),
            ),
            hentet.events[1].endringer,
        )
        assertEquals(
            mapOf(1 jan 2024 to foreldrepenger50, 3 jan 2024 to foreldrepenger50, 4 jan 2024 to foreldrepenger50),
            hentet.dager,
        )

        val hentetFrilans = sessionOf(testDatabase.dataSource).use { PostgresGraderteAndreYtelserRepository(it).finn(frilans) }
        assertNotNull(hentetFrilans)
        assertEquals(listOf(1L), hentetFrilans.events.map { it.sekvensnummer })
        assertEquals(
            frilansVersjon,
            hentetFrilans.events
                .single()
                .handlingId.verdi,
        )
        assertEquals(
            listOf(lagEndring(lagYtelsesfordeling(mapOf(GraderteAndreYtelserType.PLEIEPENGER to 60), sykdomsgrad = 40, arbeidsgrad = 0), 1 jan 2024, begrunnelse = "siste vinner")),
            hentetFrilans.events.single().endringer,
        )
    }

    private fun settInnGammelHendelse(
        versjon: UUID,
        id: GraderteAndreYtelserId,
        tidspunkt: Instant,
        ident: NavIdent,
        dager: String,
    ) {
        @Language("PostgreSQL")
        val sql = """
            INSERT INTO graderte_andre_ytelser_events (
              versjon, fødselsnummer, yrkesaktivitetstype, organisasjonsnummer, tidspunkt, utført_av_saksbehandler_ident, data_json
            )
            VALUES (:versjon, :fodselsnummer, :yrkesaktivitetstype, :organisasjonsnummer, :tidspunkt, :ident, :data_json::jsonb)
        """
        sessionOf(testDatabase.dataSource).use { session ->
            session.run(
                queryOf(
                    sql,
                    mapOf(
                        "versjon" to versjon,
                        "fodselsnummer" to id.identitetsnummer.value,
                        "yrkesaktivitetstype" to id.yrkesaktivitet.name,
                        "organisasjonsnummer" to id.organisasjonsnummer,
                        "tidspunkt" to tidspunkt,
                        "ident" to ident.value,
                        "data_json" to """{"dager":$dager}""",
                    ),
                ).asUpdate,
            )
        }
    }

    private fun gammelDag(
        dato: String,
        andreYtelserGrader: String,
        sykdomsgrad: Int,
        arbeidsgrad: Int,
        sykdomsgradFørFordeling: Int,
        begrunnelse: String,
        fra: String? = null,
    ) = """
        {
          "dato": "$dato",
          "andreYtelserGrader": $andreYtelserGrader,
          "sykdomsgrad": $sykdomsgrad,
          "arbeidsgrad": $arbeidsgrad,
          "sykdomsgradFørFordeling": $sykdomsgradFørFordeling,
          "begrunnelse": "$begrunnelse",
          "fraAndreYtelserGrader": $fra,
          "fraSykdomsgrad": ${fra?.let { 30 }},
          "fraArbeidsgrad": ${fra?.let { 20 }},
          "fraSykdomsgradFørFordeling": ${fra?.let { 80 }},
          "vurdering": {
            "vilkårskode": "GRADERT_ANNEN_YTELSE_REDUSERER_UTMÅLING",
            "lovreferanse": { "lov": "folketrygdloven", "paragraf": "8-13", "avsnitt": 2, "setning": null, "bokstav": null, "iKraftFra": "1997-05-01" },
            "vurdertTidspunkt": "2024-01-01T00:00:00Z"
          }
        }
    """
}
