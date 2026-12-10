package no.nav.helse.sykepenger.andreytelser

import com.github.navikt.tbd_libs.personpseudoid.Identitetsnummer
import no.nav.helse.sykepenger.andreytelser.GraderteAndreYtelserType.OMSORGSPENGER
import no.nav.sykepenger.libs.ktor.auth.NavIdent
import no.nav.sykepenger.libs.testing.testdata.jan
import no.nav.sykepenger.libs.testing.testdata.lagIdentitetsnummer
import no.nav.sykepenger.libs.testing.testdata.lagNavIdent
import no.nav.sykepenger.libs.testing.testdata.lagOrganisasjonsnummer
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class GraderteAndreYtelserTest {
    private val id =
        GraderteAndreYtelserId(
            identitetsnummer = Identitetsnummer(lagIdentitetsnummer()),
            yrkesaktivitet = Yrkesaktivitetstype.ARBEIDSTAKER,
            organisasjonsnummer = lagOrganisasjonsnummer(),
        )
    private val saksbehandlerIdent = NavIdent(lagNavIdent())
    private val foreldrepenger = lagYtelsesfordeling()
    private val omsorgspenger = lagYtelsesfordeling(mapOf(OMSORGSPENGER to 40), sykdomsgrad = 40, arbeidsgrad = 20, sykdomsgradFørFordeling = 80)

    @Test
    fun `endringene spilles av til en fordeling per dato`() {
        val graderteAndreYtelser = lag(lagEndring(foreldrepenger, 1 jan 2024, 2 jan 2024, 3 jan 2024))

        graderteAndreYtelser.endre(listOf(lagEndring(omsorgspenger, 2 jan 2024)), saksbehandlerIdent)

        assertEquals(mapOf(1 jan 2024 to foreldrepenger, 2 jan 2024 to omsorgspenger, 3 jan 2024 to foreldrepenger), graderteAndreYtelser.dager)
        assertEquals(2L, graderteAndreYtelser.versjonsnummer)
        assertEquals(listOf(1L, 2L), graderteAndreYtelser.events.map { it.sekvensnummer })
    }

    @Test
    fun `ny gir første versjon`() {
        val graderteAndreYtelser = lag(lagEndring(foreldrepenger, 1 jan 2024))

        assertEquals(1L, graderteAndreYtelser.versjonsnummer)
        assertEquals(graderteAndreYtelser.events.single().versjonId, graderteAndreYtelser.versjonId)
    }

    @Test
    fun `ny uten endringer med virkning gir ingen graderte andre ytelser`() {
        assertNull(GraderteAndreYtelser.ny(id, listOf(lagEndring(null, 1 jan 2024, begrunnelse = "ingenting å fjerne")), saksbehandlerIdent))
        assertNull(GraderteAndreYtelser.ny(id, emptyList(), saksbehandlerIdent))
    }

    @Test
    fun `alle hendelsene må tilhøre de samme graderte andre ytelsene`() {
        val annenId = id.copy(organisasjonsnummer = lagOrganisasjonsnummer())

        assertEquals(id, lag(lagEndring(foreldrepenger, 1 jan 2024)).id)
        assertFailsWith<IllegalArgumentException> {
            GraderteAndreYtelser.fraLagring(listOf(hendelse(1, lagEndring(foreldrepenger, 1 jan 2024)), hendelse(2, lagEndring(omsorgspenger, 1 jan 2024)).copy(graderteAndreYtelserId = annenId)))
        }
    }

    @Test
    fun `graderte andre ytelser kan ikke gjenopprettes uten hendelser`() {
        assertFailsWith<IllegalArgumentException> { GraderteAndreYtelser.fraLagring(emptyList()) }
    }

    @Test
    fun `en endring uten ytelsesfordeling fjerner datoene`() {
        val graderteAndreYtelser = lag(lagEndring(foreldrepenger, 1 jan 2024, 2 jan 2024))

        graderteAndreYtelser.endre(listOf(lagEndring(null, 2 jan 2024, begrunnelse = "feil dag")), saksbehandlerIdent)

        assertEquals(mapOf(1 jan 2024 to foreldrepenger), graderteAndreYtelser.dager)
        assertEquals(2L, graderteAndreYtelser.versjonsnummer)
    }

    @Test
    fun `en hendelse der to endringer har samme dato avvises`() {
        val graderteAndreYtelser = lag(lagEndring(foreldrepenger, 5 jan 2024))

        assertFailsWith<IllegalArgumentException> {
            GraderteAndreYtelser.ny(
                id,
                listOf(lagEndring(foreldrepenger, 1 jan 2024, 2 jan 2024), lagEndring(omsorgspenger, 2 jan 2024)),
                saksbehandlerIdent,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            graderteAndreYtelser.endre(
                listOf(lagEndring(foreldrepenger, 1 jan 2024, 2 jan 2024), lagEndring(omsorgspenger, 2 jan 2024)),
                saksbehandlerIdent,
            )
        }
        assertFailsWith<IllegalArgumentException> {
            GraderteAndreYtelser.fraLagring(
                listOf(hendelse(1, lagEndring(foreldrepenger, 1 jan 2024), lagEndring(null, 1 jan 2024))),
            )
        }
        assertEquals(1, graderteAndreYtelser.events.size)
    }

    @Test
    fun `datoene som ikke endrer noe tas ikke med i hendelsen`() {
        val graderteAndreYtelser = lag(lagEndring(foreldrepenger, 1 jan 2024, 2 jan 2024))

        val hendelse =
            graderteAndreYtelser.endre(
                listOf(
                    lagEndring(omsorgspenger, 1 jan 2024, 2 jan 2024, 3 jan 2024),
                    lagEndring(foreldrepenger, 4 jan 2024),
                    lagEndring(null, 5 jan 2024, begrunnelse = "ingenting å fjerne"),
                ),
                saksbehandlerIdent,
            )

        assertEquals(
            listOf(lagEndring(omsorgspenger, 1 jan 2024, 2 jan 2024, 3 jan 2024), lagEndring(foreldrepenger, 4 jan 2024)),
            hendelse?.endringer,
        )
    }

    @Test
    fun `lik fordeling med samme begrunnelse endrer ingenting`() {
        val graderteAndreYtelser = lag(lagEndring(foreldrepenger, 1 jan 2024, 2 jan 2024))

        val hendelse =
            graderteAndreYtelser.endre(
                listOf(lagEndring(foreldrepenger, 2 jan 2024), lagEndring(null, 3 jan 2024, begrunnelse = "ingenting å fjerne")),
                saksbehandlerIdent,
            )

        assertNull(hendelse)
        assertEquals(1, graderteAndreYtelser.events.size)
        assertEquals(1L, graderteAndreYtelser.versjonsnummer)
    }

    @Test
    fun `ny begrunnelse med lik fordeling er en endring`() {
        val graderteAndreYtelser = lag(lagEndring(foreldrepenger, 1 jan 2024, 2 jan 2024))

        val hendelse = graderteAndreYtelser.endre(listOf(lagEndring(foreldrepenger, 2 jan 2024, begrunnelse = "ny begrunnelse")), saksbehandlerIdent)

        assertEquals(listOf(lagEndring(foreldrepenger, 2 jan 2024, begrunnelse = "ny begrunnelse")), hendelse?.endringer)
        assertEquals("en begrunnelse", graderteAndreYtelser.begrunnelse(1 jan 2024))
        assertEquals("ny begrunnelse", graderteAndreYtelser.begrunnelse(2 jan 2024))
    }

    @Test
    fun `nye hendelser får neste sekvensnummer og egne ID-er for versjonen og handlingen`() {
        val graderteAndreYtelser = lag(lagEndring(foreldrepenger, 1 jan 2024))

        val hendelse = graderteAndreYtelser.endre(listOf(lagEndring(omsorgspenger, 1 jan 2024)), saksbehandlerIdent)!!

        assertEquals(2L, hendelse.sekvensnummer)
        assertEquals(saksbehandlerIdent, hendelse.utførtAvSaksbehandlerIdent)
        assertNotEquals(hendelse.versjonId.verdi, hendelse.handlingId.verdi)
        assertNotEquals(graderteAndreYtelser.events.first().versjonId, hendelse.versjonId)
        assertEquals(hendelse.versjonId, graderteAndreYtelser.versjonId)
    }

    @Test
    fun `hendelser som ikke følger sekvensnummeret avvises`() {
        assertFailsWith<IllegalArgumentException> {
            GraderteAndreYtelser.fraLagring(listOf(hendelse(1, lagEndring(foreldrepenger, 1 jan 2024)), hendelse(3, lagEndring(omsorgspenger, 1 jan 2024))))
        }
    }

    @Test
    fun `fraLagring spiller av hendelsene i rekkefølgen til sekvensnummeret`() {
        val første = hendelse(1, lagEndring(foreldrepenger, 1 jan 2024))
        val andre = hendelse(2, lagEndring(omsorgspenger, 1 jan 2024))

        val graderteAndreYtelser = GraderteAndreYtelser.fraLagring(listOf(andre, første))

        assertEquals(mapOf(1 jan 2024 to omsorgspenger), graderteAndreYtelser.dager)
        assertEquals(listOf(første, andre), graderteAndreYtelser.events)
        assertEquals(andre.versjonId, graderteAndreYtelser.versjonId)
    }

    @Test
    fun `tilstandVedVersjon gir tilstanden slik den var i versjonen`() {
        val graderteAndreYtelser = lag(lagEndring(foreldrepenger, 1 jan 2024, 2 jan 2024))
        val andre = graderteAndreYtelser.endre(listOf(lagEndring(omsorgspenger, 2 jan 2024)), saksbehandlerIdent)!!
        graderteAndreYtelser.endre(listOf(lagEndring(null, 1 jan 2024, 2 jan 2024)), saksbehandlerIdent)

        val tilstand = graderteAndreYtelser.tilstandVedVersjon(andre.versjonId)!!

        assertEquals(mapOf(1 jan 2024 to foreldrepenger, 2 jan 2024 to omsorgspenger), tilstand.dager)
        assertEquals(2L, tilstand.versjonsnummer)
        assertEquals(andre.versjonId, tilstand.versjonId)
        assertNull(graderteAndreYtelser.tilstandVedVersjon(GraderteAndreYtelserVersjonId(UUID.randomUUID())))
    }

    @Test
    fun `finnHendelse finner hendelsen med handlingId`() {
        val graderteAndreYtelser = lag(lagEndring(foreldrepenger, 1 jan 2024))
        val hendelse = graderteAndreYtelser.events.single()

        assertEquals(hendelse, graderteAndreYtelser.finnHendelse(hendelse.handlingId))
        assertNull(graderteAndreYtelser.finnHendelse(HandlingId(hendelse.versjonId.verdi)))
    }

    @Test
    fun `endrede dager har fordelingen dagen hadde før hendelsen`() {
        val graderteAndreYtelser = lag(lagEndring(foreldrepenger, 1 jan 2024))
        val hendelse =
            graderteAndreYtelser.endre(
                listOf(lagEndring(omsorgspenger, 1 jan 2024, 2 jan 2024), lagEndring(null, 3 jan 2024)),
                saksbehandlerIdent,
            )
        val fjerning = graderteAndreYtelser.endre(listOf(lagEndring(null, 1 jan 2024, begrunnelse = "fjernet")), saksbehandlerIdent)!!

        assertEquals(
            listOf(
                GraderteAndreYtelserEndretDag(1 jan 2024, til = omsorgspenger, fra = foreldrepenger, begrunnelse = "en begrunnelse"),
                GraderteAndreYtelserEndretDag(2 jan 2024, til = omsorgspenger, fra = null, begrunnelse = "en begrunnelse"),
            ),
            graderteAndreYtelser.endredeDager(hendelse!!),
        )
        assertEquals(
            listOf(GraderteAndreYtelserEndretDag(1 jan 2024, til = null, fra = omsorgspenger, begrunnelse = "fjernet")),
            graderteAndreYtelser.endredeDager(fjerning),
        )
    }

    @Test
    fun `dager fra Speil med lik fordeling og begrunnelse blir én endring også når datoene har hull`() {
        val endringer =
            endringerFraDager(
                listOf(
                    lagDag(3 jan 2024),
                    lagDag(1 jan 2024),
                    lagDag(2 jan 2024),
                    lagDag(4 jan 2024, begrunnelse = "annen begrunnelse"),
                    lagDag(6 jan 2024),
                    lagDag(7 jan 2024, andreYtelserGrader = emptyMap(), sykdomsgrad = 80, arbeidsgrad = 20),
                ),
            )

        assertEquals(
            listOf(
                lagEndring(foreldrepenger, 1 jan 2024, 2 jan 2024, 3 jan 2024, 6 jan 2024),
                lagEndring(foreldrepenger, 4 jan 2024, begrunnelse = "annen begrunnelse"),
                lagEndring(null, 7 jan 2024),
            ),
            endringer,
        )
    }

    private fun lag(vararg endringer: Endring) = requireNotNull(GraderteAndreYtelser.ny(id, endringer.toList(), saksbehandlerIdent))

    private fun hendelse(
        sekvensnummer: Long,
        vararg endringer: Endring,
    ) = SaksbehandlerEndretGraderteAndreYtelserEvent(
        graderteAndreYtelserId = id,
        sekvensnummer = sekvensnummer,
        versjonId = GraderteAndreYtelserVersjonId(UUID.randomUUID()),
        handlingId = HandlingId(UUID.randomUUID()),
        tidspunkt = Instant.now(),
        utførtAvSaksbehandlerIdent = saksbehandlerIdent,
        endringer = endringer.toList(),
    )
}
