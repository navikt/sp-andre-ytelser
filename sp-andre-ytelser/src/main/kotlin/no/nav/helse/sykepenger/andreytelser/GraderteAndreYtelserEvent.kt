package no.nav.helse.sykepenger.andreytelser

import no.nav.sykepenger.libs.ktor.auth.NavIdent
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@JvmInline
value class GraderteAndreYtelserVersjonId(
    val verdi: UUID,
)

@JvmInline
value class HandlingId(
    val verdi: UUID,
)

data class SaksbehandlerEndretGraderteAndreYtelserEvent(
    val graderteAndreYtelserId: GraderteAndreYtelserId,
    val sekvensnummer: Long,
    val versjonId: GraderteAndreYtelserVersjonId,
    val handlingId: HandlingId,
    val tidspunkt: Instant,
    val utførtAvSaksbehandlerIdent: NavIdent,
    val endringer: List<Endring>,
)

data class Endring(
    val datoer: Set<LocalDate>,
    val ytelsesfordeling: Ytelsesfordeling?,
    val begrunnelse: String,
)

data class GraderteAndreYtelserEndretDag(
    val dato: LocalDate,
    val til: Ytelsesfordeling?,
    val fra: Ytelsesfordeling?,
    val begrunnelse: String,
) {
    val tilUtfylt: Ytelsesfordeling get() = til ?: requireNotNull(fra).utenFordeling()
    val fraUtfylt: Ytelsesfordeling get() = fra ?: requireNotNull(til).utenFordeling()
}
