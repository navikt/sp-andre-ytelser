package no.nav.helse.sykepenger.andreytelser

import no.nav.helse.sykepenger.andreytelser.GraderteAndreYtelserType.FORELDREPENGER
import no.nav.sykepenger.libs.ktor.auth.NavIdent
import java.time.LocalDate
import java.util.UUID

internal fun lagYtelsesfordeling(
    andreYtelserGrader: Map<GraderteAndreYtelserType, Grad> = mapOf(FORELDREPENGER to 50),
    sykdomsgrad: Grad = 30,
    arbeidsgrad: Grad = 20,
    sykdomsgradFørFordeling: Grad = sykdomsgrad + andreYtelserGrader.values.sum(),
) = Ytelsesfordeling(
    andreYtelserGrader = andreYtelserGrader,
    sykdomsgrad = sykdomsgrad,
    arbeidsgrad = arbeidsgrad,
    sykdomsgradFørFordeling = sykdomsgradFørFordeling,
)

internal fun lagEndring(
    ytelsesfordeling: Ytelsesfordeling? = lagYtelsesfordeling(),
    vararg datoer: LocalDate,
    begrunnelse: String = "en begrunnelse",
) = Endring(datoer = datoer.toSortedSet(), ytelsesfordeling = ytelsesfordeling, begrunnelse = begrunnelse)

internal fun lagDag(
    dato: LocalDate,
    andreYtelserGrader: Map<GraderteAndreYtelserType, Grad> = mapOf(FORELDREPENGER to 50),
    sykdomsgrad: Grad = 30,
    arbeidsgrad: Grad = 20,
    sykdomsgradFørFordeling: Grad = sykdomsgrad + andreYtelserGrader.values.sum(),
    begrunnelse: String = "en begrunnelse",
) = GraderteAndreYtelserDag(
    dato = dato,
    andreYtelserGrader = andreYtelserGrader,
    sykdomsgrad = sykdomsgrad,
    arbeidsgrad = arbeidsgrad,
    sykdomsgradFørFordeling = sykdomsgradFørFordeling,
    begrunnelse = begrunnelse,
)

internal fun lagGraderteAndreYtelser(
    id: GraderteAndreYtelserId,
    dager: List<GraderteAndreYtelserDag>,
    saksbehandlerIdent: NavIdent,
) = requireNotNull(GraderteAndreYtelser.ny(id, endringerFraDager(dager), saksbehandlerIdent)) { "Dagene må gi minst én endring" }

internal val GraderteAndreYtelser.gjeldendeVersjonId: UUID
    get() = versjonId.verdi
