package no.nav.helse.sykepenger.andreytelser

import com.github.navikt.tbd_libs.personpseudoid.Identitetsnummer

internal class InMemoryGraderteAndreYtelserRepository : GraderteAndreYtelserRepository {
    private val eventsPerId = mutableMapOf<GraderteAndreYtelserId, List<SaksbehandlerEndretGraderteAndreYtelserEvent>>()

    override fun finnAlle(identitetsnummer: Identitetsnummer): List<GraderteAndreYtelser> = eventsPerId.keys.filter { it.identitetsnummer == identitetsnummer }.mapNotNull(::finn)

    override fun finn(id: GraderteAndreYtelserId): GraderteAndreYtelser? = eventsPerId[id]?.let(GraderteAndreYtelser::fraLagring)

    override fun finnForVersjon(versjonId: GraderteAndreYtelserVersjonId): GraderteAndreYtelser? =
        eventsPerId.entries
            .firstOrNull { (_, events) -> events.any { it.versjonId == versjonId } }
            ?.let { (_, events) -> GraderteAndreYtelser.fraLagring(events).tilstandVedVersjon(versjonId) }

    override fun lagre(graderteAndreYtelser: GraderteAndreYtelser) {
        val lagrede = eventsPerId[graderteAndreYtelser.id].orEmpty()
        val nye = graderteAndreYtelser.events.filter { event -> lagrede.none { it.versjonId == event.versjonId } }
        if (nye.any { event -> lagrede.any { it.sekvensnummer == event.sekvensnummer } }) throw SamtidigEndringException()
        eventsPerId[graderteAndreYtelser.id] = lagrede + nye
    }
}
