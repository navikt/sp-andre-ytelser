package no.nav.helse.sykepenger.andreytelser

import java.time.DayOfWeek
import java.time.LocalDate

data class GraderteAndreYtelserPeriode(
    val fom: LocalDate,
    val tom: LocalDate,
    val ytelser: List<YtelseMedGrad>,
)

data class YtelseMedGrad(
    val type: GraderteAndreYtelserType,
    val grad: Grad,
)

fun GraderteAndreYtelser.perioderMedTrekk(
    fom: LocalDate,
    tom: LocalDate,
): List<GraderteAndreYtelserPeriode> =
    dager
        .filter { (dato, fordeling) -> dato in fom..tom && fordeling.trekkFraSykdomsgrad > 0 }
        .toSortedMap()
        .entries
        .fold(emptyList()) { perioder, (dato, fordeling) ->
            val forrige = perioder.lastOrNull()
            val ytelser =
                fordeling.andreYtelserGrader
                    .map { (type, grad) -> YtelseMedGrad(type, grad) }
                    .sortedWith(compareByDescending<YtelseMedGrad> { it.grad }.thenBy { it.type })
            if (forrige != null && forrige.tom.hengerSammenMed(dato) && forrige.ytelser == ytelser) {
                perioder.dropLast(1) + forrige.copy(tom = dato)
            } else {
                perioder + GraderteAndreYtelserPeriode(dato, dato, ytelser)
            }
        }

// Dagene mellom er ikke med i periodene. Er alle helgedager, deler de ikke perioden.
private fun LocalDate.hengerSammenMed(neste: LocalDate) =
    plusDays(1)
        .datesUntil(neste)
        .allMatch { it.dayOfWeek == DayOfWeek.SATURDAY || it.dayOfWeek == DayOfWeek.SUNDAY }
