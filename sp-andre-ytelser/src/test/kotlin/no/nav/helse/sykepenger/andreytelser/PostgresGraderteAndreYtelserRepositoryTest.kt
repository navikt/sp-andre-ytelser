package no.nav.helse.sykepenger.andreytelser

import com.github.navikt.tbd_libs.personpseudoid.Identitetsnummer
import kotliquery.sessionOf
import no.nav.sykepenger.libs.ktor.auth.NavIdent
import no.nav.sykepenger.libs.postgres.TestDatabase
import no.nav.sykepenger.libs.testing.assertions.assertEqualsByMicrosecond
import no.nav.sykepenger.libs.testing.testdata.jan
import no.nav.sykepenger.libs.testing.testdata.lagIdentitetsnummer
import no.nav.sykepenger.libs.testing.testdata.lagNavIdent
import no.nav.sykepenger.libs.testing.testdata.lagOrganisasjonsnummer
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class PostgresGraderteAndreYtelserRepositoryTest {
    private val testDatabase = TestDatabase.start().also { it.migrer() }
    private val saksbehandlerIdent = NavIdent(lagNavIdent())

    @BeforeEach
    fun tømDatabasen() {
        testDatabase.tøm("graderte_andre_ytelser_events")
    }

    @AfterAll
    fun stoppDatabasen() {
        testDatabase.stop()
    }

    @Test
    fun `kan lagre og hente graderte andre ytelser`() {
        val id = lagId()
        val pleiepenger = lagYtelsesfordeling(mapOf(GraderteAndreYtelserType.PLEIEPENGER to 50))
        val pleiepengerOgOmsorgspenger =
            lagYtelsesfordeling(
                mapOf(GraderteAndreYtelserType.PLEIEPENGER to 40, GraderteAndreYtelserType.OMSORGSPENGER to 20),
                sykdomsgrad = 40,
                arbeidsgrad = 0,
            )
        val graderteAndreYtelser =
            ny(
                id,
                lagEndring(pleiepenger, 1 jan 2024, begrunnelse = "pleiepenger fra vedtak"),
                lagEndring(pleiepengerOgOmsorgspenger, 2 jan 2024, 3 jan 2024, begrunnelse = "pleiepenger og omsorgspenger"),
            )

        medRepository { it.lagre(graderteAndreYtelser) }

        val hentet = medRepository { it.finn(id) }
        assertNotNull(hentet)
        assertEquals(id, hentet.id)
        assertEquals(graderteAndreYtelser.dager, hentet.dager)
        assertLikeHendelser(graderteAndreYtelser.events, hentet.events)
        assertEquals(saksbehandlerIdent, hentet.events.single().utførtAvSaksbehandlerIdent)
        assertEquals(listOf(id), medRepository { it.finnAlle(id.identitetsnummer) }.map { it.id })
    }

    @Test
    fun `endringer lagres som nye hendelser og spilles av etter sekvensnummer`() {
        val id = lagId()
        medRepository { it.lagre(ny(id, lagEndring(lagYtelsesfordeling(), 1 jan 2024, 2 jan 2024))) }

        val hentet = medRepository { it.finn(id) }!!
        hentet.endre(listOf(lagEndring(lagYtelsesfordeling(sykdomsgrad = 10), 2 jan 2024)), saksbehandlerIdent)
        hentet.endre(
            listOf(
                lagEndring(null, 1 jan 2024, begrunnelse = "feilregistrert"),
                lagEndring(lagYtelsesfordeling(sykdomsgrad = 20), 2 jan 2024, 3 jan 2024),
            ),
            saksbehandlerIdent,
        )
        medRepository { it.lagre(hentet) }

        val hentetIgjen = medRepository { it.finn(id) }
        assertNotNull(hentetIgjen)
        assertEquals(listOf(1L, 2L, 3L), hentetIgjen.events.map { it.sekvensnummer })
        assertLikeHendelser(hentet.events, hentetIgjen.events)
        assertEquals(
            mapOf(2 jan 2024 to lagYtelsesfordeling(sykdomsgrad = 20), 3 jan 2024 to lagYtelsesfordeling(sykdomsgrad = 20)),
            hentetIgjen.dager,
        )
        assertEquals(3, testDatabase.antallRader("graderte_andre_ytelser_events"))
    }

    @Test
    fun `kan lagre og hente graderte andre ytelser uten organisasjonsnummer`() {
        val id = lagId(yrkesaktivitet = Yrkesaktivitetstype.FRILANS, organisasjonsnummer = null)
        medRepository { it.lagre(ny(id, lagEndring(lagYtelsesfordeling(), 1 jan 2024))) }

        val hentet = medRepository { it.finn(id) }

        assertNotNull(hentet)
        assertEquals(id, hentet.id)
        assertNull(hentet.id.organisasjonsnummer)
    }

    @Test
    fun `strømmene holdes adskilt per yrkesaktivitet og organisasjonsnummer`() {
        val identitetsnummer = Identitetsnummer(lagIdentitetsnummer())
        val arbeidsgiver1 = lagId(identitetsnummer, organisasjonsnummer = lagOrganisasjonsnummer())
        val arbeidsgiver2 = lagId(identitetsnummer, organisasjonsnummer = lagOrganisasjonsnummer())
        val frilans = lagId(identitetsnummer, Yrkesaktivitetstype.FRILANS, organisasjonsnummer = null)
        medRepository { repository ->
            repository.lagre(ny(arbeidsgiver1, lagEndring(lagYtelsesfordeling(sykdomsgrad = 10), 1 jan 2024)))
            repository.lagre(ny(arbeidsgiver2, lagEndring(lagYtelsesfordeling(sykdomsgrad = 20), 1 jan 2024)))
            repository.lagre(ny(frilans, lagEndring(lagYtelsesfordeling(sykdomsgrad = 30), 1 jan 2024)))
        }

        medRepository { repository ->
            assertEquals(mapOf(1 jan 2024 to lagYtelsesfordeling(sykdomsgrad = 10)), repository.finn(arbeidsgiver1)?.dager)
            assertEquals(mapOf(1 jan 2024 to lagYtelsesfordeling(sykdomsgrad = 20)), repository.finn(arbeidsgiver2)?.dager)
            assertEquals(mapOf(1 jan 2024 to lagYtelsesfordeling(sykdomsgrad = 30)), repository.finn(frilans)?.dager)
            assertNull(repository.finn(lagId(identitetsnummer, Yrkesaktivitetstype.SELVSTENDIG, organisasjonsnummer = null)))
            assertEquals(
                setOf(arbeidsgiver1, arbeidsgiver2, frilans),
                repository.finnAlle(identitetsnummer).map { it.id }.toSet(),
            )
        }
    }

    @Test
    fun `lagre er idempotent for allerede lagrede hendelser`() {
        val graderteAndreYtelser = ny(lagId(), lagEndring(lagYtelsesfordeling(), 1 jan 2024))

        medRepository { it.lagre(graderteAndreYtelser) }
        medRepository { it.lagre(graderteAndreYtelser) }

        assertEquals(1, testDatabase.antallRader("graderte_andre_ytelser_events"))
    }

    @Test
    fun `samtidige lagringer med samme sekvensnummer gir SamtidigEndringException`() {
        val id = lagId()
        medRepository { it.lagre(ny(id, lagEndring(lagYtelsesfordeling(), 1 jan 2024))) }
        val første = medRepository { it.finn(id) }!!
        val andre = medRepository { it.finn(id) }!!
        første.endre(listOf(lagEndring(lagYtelsesfordeling(sykdomsgrad = 10), 1 jan 2024)), saksbehandlerIdent)
        andre.endre(listOf(lagEndring(lagYtelsesfordeling(sykdomsgrad = 20), 1 jan 2024)), saksbehandlerIdent)

        medRepository { it.lagre(første) }

        assertThrows<SamtidigEndringException> { medRepository { it.lagre(andre) } }
        assertLikeHendelser(første.events, medRepository { it.finn(id) }!!.events)
    }

    @Test
    fun `samtidige lagringer uten organisasjonsnummer gir også SamtidigEndringException`() {
        val id = lagId(yrkesaktivitet = Yrkesaktivitetstype.FRILANS, organisasjonsnummer = null)
        val første = ny(id, lagEndring(lagYtelsesfordeling(sykdomsgrad = 10), 1 jan 2024))
        val andre = ny(id, lagEndring(lagYtelsesfordeling(sykdomsgrad = 20), 1 jan 2024))

        medRepository { it.lagre(første) }

        assertThrows<SamtidigEndringException> { medRepository { it.lagre(andre) } }
    }

    @Test
    fun `finnForVersjon gir tilstanden slik den var ved versjonen`() {
        val graderteAndreYtelser = ny(lagId(), lagEndring(lagYtelsesfordeling(), 1 jan 2024))
        val førsteVersjon = graderteAndreYtelser.versjonId
        graderteAndreYtelser.endre(listOf(lagEndring(lagYtelsesfordeling(sykdomsgrad = 10), 1 jan 2024, 2 jan 2024)), saksbehandlerIdent)
        medRepository { repository ->
            repository.lagre(graderteAndreYtelser)
            repository.lagre(ny(lagId(), lagEndring(lagYtelsesfordeling(), 3 jan 2024)))
        }

        medRepository { repository ->
            assertEquals(mapOf(1 jan 2024 to lagYtelsesfordeling()), repository.finnForVersjon(førsteVersjon)?.dager)
            assertEquals(graderteAndreYtelser.dager, repository.finnForVersjon(graderteAndreYtelser.versjonId)?.dager)
            assertNull(repository.finnForVersjon(GraderteAndreYtelserVersjonId(UUID.randomUUID())))
        }
    }

    private fun assertLikeHendelser(
        forventet: List<SaksbehandlerEndretGraderteAndreYtelserEvent>,
        faktisk: List<SaksbehandlerEndretGraderteAndreYtelserEvent>,
    ) {
        assertEquals(forventet.map { it.copy(tidspunkt = Instant.EPOCH) }, faktisk.map { it.copy(tidspunkt = Instant.EPOCH) })
        forventet.zip(faktisk).forEach { (f, a) -> assertEqualsByMicrosecond(f.tidspunkt, a.tidspunkt) }
    }

    private fun <T> medRepository(block: (GraderteAndreYtelserRepository) -> T): T = sessionOf(testDatabase.dataSource).use { session -> block(PostgresGraderteAndreYtelserRepository(session)) }

    private fun lagId(
        identitetsnummer: Identitetsnummer = Identitetsnummer(lagIdentitetsnummer()),
        yrkesaktivitet: Yrkesaktivitetstype = Yrkesaktivitetstype.ARBEIDSTAKER,
        organisasjonsnummer: String? = lagOrganisasjonsnummer(),
    ) = GraderteAndreYtelserId(identitetsnummer, yrkesaktivitet, organisasjonsnummer)

    private fun ny(
        id: GraderteAndreYtelserId,
        vararg endringer: Endring,
    ) = requireNotNull(GraderteAndreYtelser.ny(id, endringer.toList(), saksbehandlerIdent))
}
