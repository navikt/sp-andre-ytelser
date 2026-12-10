package no.nav.helse.sykepenger.andreytelser

import java.time.LocalDate

typealias Grad = Int

data class Ytelsesfordeling(
    val andreYtelserGrader: Map<GraderteAndreYtelserType, Grad>,
    val sykdomsgrad: Grad,
    val arbeidsgrad: Grad,
    val sykdomsgradFørFordeling: Grad,
) {
    val trekkFraSykdomsgrad: Grad get() = sykdomsgradFørFordeling - sykdomsgrad

    fun utenFordeling() =
        Ytelsesfordeling(
            andreYtelserGrader = emptyMap(),
            sykdomsgrad = sykdomsgradFørFordeling,
            arbeidsgrad = 100 - sykdomsgradFørFordeling,
            sykdomsgradFørFordeling = sykdomsgradFørFordeling,
        )
}

data class GraderteAndreYtelserDag(
    val dato: LocalDate,
    val andreYtelserGrader: Map<GraderteAndreYtelserType, Grad>,
    val sykdomsgrad: Grad,
    val arbeidsgrad: Grad,
    val sykdomsgradFørFordeling: Grad,
    val begrunnelse: String,
) {
    val ytelsesfordeling: Ytelsesfordeling?
        get() =
            if (andreYtelserGrader.isEmpty()) {
                null
            } else {
                Ytelsesfordeling(andreYtelserGrader, sykdomsgrad, arbeidsgrad, sykdomsgradFørFordeling)
            }
}

fun endringerFraDager(dager: List<GraderteAndreYtelserDag>): List<Endring> =
    dager
        .sortedBy { it.dato }
        .groupBy { it.ytelsesfordeling to it.begrunnelse }
        .map { (fordelingOgBegrunnelse, likeDager) ->
            val (ytelsesfordeling, begrunnelse) = fordelingOgBegrunnelse
            Endring(likeDager.map { it.dato }.toSortedSet(), ytelsesfordeling, begrunnelse)
        }
