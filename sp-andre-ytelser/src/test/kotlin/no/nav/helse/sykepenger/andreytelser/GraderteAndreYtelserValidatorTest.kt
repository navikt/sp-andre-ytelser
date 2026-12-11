package no.nav.helse.sykepenger.andreytelser

import no.nav.helse.sykepenger.andreytelser.GraderteAndreYtelserType.FORELDREPENGER
import no.nav.helse.sykepenger.andreytelser.GraderteAndreYtelserType.OMSORGSPENGER
import no.nav.helse.sykepenger.andreytelser.GraderteAndreYtelserValidator.Resultat
import no.nav.sykepenger.libs.testing.testdata.jan
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

class GraderteAndreYtelserValidatorTest {
    @Test
    fun `gyldige endringer`() {
        assertEquals(Resultat.OK, valider(endring(1 jan 2024, 2 jan 2024), endring(3 jan 2024, fordeling = fordeling(sykdomsgrad = 20, arbeidsgrad = 30, førFordeling = 70))))
    }

    @Test
    fun `mangler endringer`() {
        assertEquals(Resultat.ManglerEndringer, valider())
    }

    @Test
    fun `endring uten datoer`() {
        assertEquals(Resultat.ManglerEndringer, valider(endring(1 jan 2024), endring()))
    }

    @Test
    fun `samme dato i to endringer`() {
        assertEquals(Resultat.OverlappendeDatoer, valider(endring(1 jan 2024, 2 jan 2024), endring(2 jan 2024, fordeling = null)))
    }

    @Test
    fun `endring uten ytelsesfordeling fjerner ytelsene og er gyldig`() {
        assertEquals(Resultat.OK, valider(endring(1 jan 2024, fordeling = null)))
    }

    @Test
    fun `endring uten ytelsesfordeling må ha begrunnelse`() {
        assertEquals(Resultat.ManglerBegrunnelse, valider(endring(1 jan 2024, fordeling = null, begrunnelse = " ")))
    }

    @Test
    fun `ytelsesfordeling uten ytelser`() {
        assertEquals(Resultat.ManglerYtelser, valider(endring(1 jan 2024, fordeling = fordeling(ytelser = emptyMap(), sykdomsgrad = 80, arbeidsgrad = 20, førFordeling = 80))))
    }

    @Test
    fun `blank begrunnelse`() {
        assertEquals(Resultat.ManglerBegrunnelse, valider(endring(1 jan 2024), endring(2 jan 2024, begrunnelse = " ")))
    }

    @Test
    fun `ytelsen kan tas fra både sykdom og arbeid`() {
        assertEquals(Resultat.OK, valider(endring(1 jan 2024, fordeling = fordeling(ytelser = mapOf(FORELDREPENGER to 60), sykdomsgrad = 30, arbeidsgrad = 10, førFordeling = 50))))
    }

    @Test
    fun `alt kan tas fra arbeid`() {
        assertEquals(Resultat.OK, valider(endring(1 jan 2024, fordeling = fordeling(ytelser = mapOf(FORELDREPENGER to 50), sykdomsgrad = 50, arbeidsgrad = 0, førFordeling = 50))))
    }

    @Test
    fun `flere ytelser på samme dag`() {
        assertEquals(
            Resultat.OK,
            valider(endring(1 jan 2024, fordeling = fordeling(ytelser = mapOf(FORELDREPENGER to 30, OMSORGSPENGER to 20), sykdomsgrad = 50, arbeidsgrad = 0, førFordeling = 100))),
        )
    }

    @Test
    fun `sykdomsgrad før fordeling på grensene`() {
        assertEquals(Resultat.OK, valider(endring(1 jan 2024, fordeling = fordeling(ytelser = mapOf(FORELDREPENGER to 1), sykdomsgrad = 1, arbeidsgrad = 98, førFordeling = 2))))
        assertEquals(Resultat.OK, valider(endring(1 jan 2024, fordeling = fordeling(ytelser = mapOf(FORELDREPENGER to 99), sykdomsgrad = 1, arbeidsgrad = 0, førFordeling = 100))))
    }

    @Test
    fun `sykdomsgrad før fordeling utenfor 1 til 100`() {
        assertEquals(Resultat.GradUtenforGrenser, valider(endring(1 jan 2024, fordeling = fordeling(sykdomsgrad = 0, arbeidsgrad = 50, førFordeling = 0))))
        assertEquals(Resultat.GradUtenforGrenser, valider(endring(1 jan 2024, fordeling = fordeling(førFordeling = 101))))
    }

    @Test
    fun `ytelsesgrad utenfor 1 til 99`() {
        assertEquals(Resultat.GradUtenforGrenser, valider(endring(1 jan 2024, fordeling = fordeling(ytelser = mapOf(FORELDREPENGER to 0), sykdomsgrad = 50, arbeidsgrad = 50, førFordeling = 50))))
        assertEquals(Resultat.GradUtenforGrenser, valider(endring(1 jan 2024, fordeling = fordeling(ytelser = mapOf(FORELDREPENGER to 100), sykdomsgrad = 0, arbeidsgrad = 0, førFordeling = 100))))
    }

    @Test
    fun `sykdomsgrad utenfor 1 til sykdomsgrad før fordeling`() {
        assertEquals(Resultat.GradUtenforGrenser, valider(endring(1 jan 2024, fordeling = fordeling(ytelser = mapOf(FORELDREPENGER to 99), sykdomsgrad = 0, arbeidsgrad = 1, førFordeling = 99))))
        assertEquals(Resultat.GradUtenforGrenser, valider(endring(1 jan 2024, fordeling = fordeling(ytelser = mapOf(FORELDREPENGER to 10), sykdomsgrad = 60, arbeidsgrad = 30, førFordeling = 50))))
    }

    @Test
    fun `negativ arbeidsgrad`() {
        assertEquals(Resultat.GradUtenforGrenser, valider(endring(1 jan 2024, fordeling = fordeling(ytelser = mapOf(FORELDREPENGER to 60), sykdomsgrad = 50, arbeidsgrad = -10, førFordeling = 50))))
    }

    @Test
    fun `grader som ikke summerer til 100`() {
        assertEquals(Resultat.SumErIkke100, valider(endring(1 jan 2024, fordeling = fordeling(sykdomsgrad = 30, arbeidsgrad = 21, førFordeling = 80))))
        assertEquals(Resultat.SumErIkke100, valider(endring(1 jan 2024, fordeling = fordeling(sykdomsgrad = 30, arbeidsgrad = 19, førFordeling = 80))))
    }

    @Test
    fun `arbeidsgraden kan ikke øke`() {
        assertEquals(Resultat.OK, valider(endring(1 jan 2024, fordeling = fordeling(ytelser = mapOf(FORELDREPENGER to 30), sykdomsgrad = 40, arbeidsgrad = 30, førFordeling = 70))))
        assertEquals(Resultat.ArbeidsgradOker, valider(endring(1 jan 2024, fordeling = fordeling(ytelser = mapOf(FORELDREPENGER to 30), sykdomsgrad = 39, arbeidsgrad = 31, førFordeling = 70))))
    }

    @Test
    fun `første ugyldige endring avgjør feilen`() {
        assertEquals(
            Resultat.SumErIkke100,
            valider(
                endring(1 jan 2024),
                endring(2 jan 2024, fordeling = fordeling(sykdomsgrad = 30, arbeidsgrad = 21, førFordeling = 80)),
                endring(3 jan 2024, fordeling = fordeling(førFordeling = 101)),
            ),
        )
    }

    private fun valider(vararg endringer: Endring) = GraderteAndreYtelserValidator.validerEndringer(endringer.toList())

    private fun endring(
        vararg datoer: LocalDate,
        fordeling: Ytelsesfordeling? = fordeling(),
        begrunnelse: String = "en begrunnelse",
    ) = Endring(datoer.toSortedSet(), fordeling, begrunnelse)

    private fun fordeling(
        ytelser: Map<GraderteAndreYtelserType, Grad> = mapOf(FORELDREPENGER to 50),
        sykdomsgrad: Grad = 30,
        arbeidsgrad: Grad = 20,
        førFordeling: Grad = 80,
    ) = Ytelsesfordeling(
        andreYtelserGrader = ytelser,
        sykdomsgrad = sykdomsgrad,
        arbeidsgrad = arbeidsgrad,
        sykdomsgradFørFordeling = førFordeling,
    )
}
