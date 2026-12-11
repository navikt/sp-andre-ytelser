package no.nav.helse.sykepenger.andreytelser

object GraderteAndreYtelserValidator {
    fun validerEndringer(endringer: List<Endring>): Resultat {
        if (endringer.isEmpty() || endringer.any { it.datoer.isEmpty() }) {
            return Resultat.ManglerEndringer
        }
        val datoer = endringer.flatMap { it.datoer }
        if (datoer.toSet().size != datoer.size) {
            return Resultat.OverlappendeDatoer
        }
        return endringer.firstNotNullOfOrNull(::validerEndring) ?: Resultat.OK
    }

    private fun validerEndring(endring: Endring): Resultat? =
        if (endring.begrunnelse.isBlank()) {
            Resultat.ManglerBegrunnelse
        } else {
            endring.ytelsesfordeling?.let(::validerYtelsesfordeling)
        }

    private fun validerYtelsesfordeling(fordeling: Ytelsesfordeling): Resultat? {
        val førFordeling = fordeling.sykdomsgradFørFordeling
        val ytelser = fordeling.andreYtelserGrader.values
        return when {
            ytelser.isEmpty() -> Resultat.ManglerYtelser

            førFordeling !in 1..100 ||
                ytelser.any { it !in 1..99 } ||
                fordeling.sykdomsgrad !in 1..førFordeling ||
                fordeling.arbeidsgrad < 0 -> Resultat.GradUtenforGrenser

            fordeling.sykdomsgrad + fordeling.arbeidsgrad + ytelser.sum() != 100 -> Resultat.SumErIkke100

            // Arbeidsgraden før fordeling er 100 - sykdomsgradFørFordeling, og ytelsene kan bare trekke den ned
            fordeling.arbeidsgrad > 100 - førFordeling -> Resultat.ArbeidsgradOker

            else -> null
        }
    }

    sealed interface Resultat {
        data object OK : Resultat

        data object ManglerEndringer : Resultat

        data object GradUtenforGrenser : Resultat

        data object SumErIkke100 : Resultat

        data object ArbeidsgradOker : Resultat

        data object ManglerYtelser : Resultat

        data object ManglerBegrunnelse : Resultat

        data object OverlappendeDatoer : Resultat
    }
}
