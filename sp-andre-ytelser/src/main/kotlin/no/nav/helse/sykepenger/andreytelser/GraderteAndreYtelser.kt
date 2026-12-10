package no.nav.helse.sykepenger.andreytelser

import com.github.navikt.tbd_libs.personpseudoid.Identitetsnummer
import no.nav.sykepenger.libs.ktor.auth.NavIdent
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlin.uuid.toJavaUuid

data class GraderteAndreYtelserId(
    val identitetsnummer: Identitetsnummer,
    val yrkesaktivitet: Yrkesaktivitetstype,
    val organisasjonsnummer: String?,
)

class GraderteAndreYtelser private constructor(
    førsteHendelse: SaksbehandlerEndretGraderteAndreYtelserEvent,
) {
    val id: GraderteAndreYtelserId = førsteHendelse.graderteAndreYtelserId

    val events: List<SaksbehandlerEndretGraderteAndreYtelserEvent>
        field = mutableListOf()

    val dager: Map<LocalDate, Ytelsesfordeling>
        field = mutableMapOf()

    private val begrunnelser = mutableMapOf<LocalDate, String>()
    private val endredeDagerPerHendelse = mutableMapOf<Long, List<GraderteAndreYtelserEndretDag>>()

    init {
        apply(førsteHendelse)
    }

    val versjonsnummer: Long get() = events.last().sekvensnummer
    val versjonId: GraderteAndreYtelserVersjonId get() = events.last().versjonId

    fun begrunnelse(dato: LocalDate): String? = begrunnelser[dato]

    fun endredeDager(hendelse: SaksbehandlerEndretGraderteAndreYtelserEvent): List<GraderteAndreYtelserEndretDag> = endredeDagerPerHendelse[hendelse.sekvensnummer].orEmpty()

    fun endre(
        endringer: List<Endring>,
        saksbehandlerIdent: NavIdent,
    ): SaksbehandlerEndretGraderteAndreYtelserEvent? {
        val endringerMedVirkning = medVirkning(endringer, ::endrer)
        if (endringerMedVirkning.isEmpty()) return null
        return nyHendelse(id, versjonsnummer + 1, endringerMedVirkning, saksbehandlerIdent).also(::apply)
    }

    fun finnHendelse(handlingId: HandlingId): SaksbehandlerEndretGraderteAndreYtelserEvent? = events.find { it.handlingId == handlingId }

    fun tilstandVedVersjon(versjonId: GraderteAndreYtelserVersjonId): GraderteAndreYtelser? =
        events
            .indexOfFirst { it.versjonId == versjonId }
            .takeIf { it >= 0 }
            ?.let { index -> fraLagring(events.take(index + 1)) }

    private fun endrer(
        dato: LocalDate,
        endring: Endring,
    ): Boolean =
        if (endring.ytelsesfordeling == null) {
            dato in dager
        } else {
            dager[dato] != endring.ytelsesfordeling || begrunnelser[dato] != endring.begrunnelse
        }

    private fun apply(event: SaksbehandlerEndretGraderteAndreYtelserEvent) {
        require(event.graderteAndreYtelserId == id) { "Hendelsen tilhører andre graderte andre ytelser" }
        val nesteVersjonsnummer = (events.lastOrNull()?.sekvensnummer ?: 0) + 1
        require(event.sekvensnummer == nesteVersjonsnummer) {
            "Hendelsen har sekvensnummer ${event.sekvensnummer}, men neste versjonsnummer er $nesteVersjonsnummer"
        }
        validerIngenOverlapp(event.endringer)
        val endredeDager =
            event.endringer.flatMap { endring ->
                endring.datoer.mapNotNull { dato ->
                    val fra = dager[dato]
                    GraderteAndreYtelserEndretDag(dato, endring.ytelsesfordeling, fra, endring.begrunnelse)
                        .takeUnless { fra == null && endring.ytelsesfordeling == null }
                }
            }
        event.endringer.forEach { endring ->
            if (endring.ytelsesfordeling == null) {
                dager.keys.removeAll(endring.datoer)
            } else {
                dager.putAll(endring.datoer.associateWith { endring.ytelsesfordeling })
            }
            begrunnelser.putAll(endring.datoer.associateWith { endring.begrunnelse })
        }
        endredeDagerPerHendelse[event.sekvensnummer] = endredeDager.sortedBy { it.dato }
        events.add(event)
    }

    companion object {
        fun ny(
            id: GraderteAndreYtelserId,
            endringer: List<Endring>,
            saksbehandlerIdent: NavIdent,
        ): GraderteAndreYtelser? =
            medVirkning(endringer) { _, endring -> endring.ytelsesfordeling != null }
                .takeIf { it.isNotEmpty() }
                ?.let { GraderteAndreYtelser(nyHendelse(id, 1, it, saksbehandlerIdent)) }

        fun fraLagring(events: List<SaksbehandlerEndretGraderteAndreYtelserEvent>): GraderteAndreYtelser {
            val sortert = events.sortedBy { it.sekvensnummer }
            require(sortert.isNotEmpty()) { "Graderte andre ytelser må ha minst én hendelse" }
            return GraderteAndreYtelser(sortert.first()).also { graderteAndreYtelser ->
                sortert.drop(1).forEach(graderteAndreYtelser::apply)
            }
        }

        private fun medVirkning(
            endringer: List<Endring>,
            endrer: (LocalDate, Endring) -> Boolean,
        ): List<Endring> {
            validerIngenOverlapp(endringer)
            return endringer.mapNotNull { endring ->
                endring
                    .copy(datoer = endring.datoer.filter { endrer(it, endring) }.toSortedSet())
                    .takeIf { it.datoer.isNotEmpty() }
            }
        }

        private fun nyHendelse(
            id: GraderteAndreYtelserId,
            versjonsnummer: Long,
            endringer: List<Endring>,
            saksbehandlerIdent: NavIdent,
        ) = SaksbehandlerEndretGraderteAndreYtelserEvent(
            graderteAndreYtelserId = id,
            sekvensnummer = versjonsnummer,
            versjonId = GraderteAndreYtelserVersjonId(nyUuid()),
            handlingId = HandlingId(nyUuid()),
            tidspunkt = Instant.now(),
            utførtAvSaksbehandlerIdent = saksbehandlerIdent,
            endringer = endringer,
        )

        private fun validerIngenOverlapp(endringer: List<Endring>) {
            val datoer = endringer.flatMap { it.datoer }
            require(datoer.size == datoer.toSet().size) { "To endringer i samme hendelse kan ikke ha samme dato" }
        }

        @OptIn(ExperimentalUuidApi::class)
        private fun nyUuid(): UUID = Uuid.generateV7().toJavaUuid()
    }
}

enum class GraderteAndreYtelserType {
    FORELDREPENGER,
    SVANGERSKAPSPENGER,
    OMSORGSPENGER,
    PLEIEPENGER,
    OPPLARINGSPENGER,
}
