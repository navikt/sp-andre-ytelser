package no.nav.helse.sykepenger.andreytelser

import com.github.navikt.tbd_libs.personpseudoid.Identitetsnummer

internal interface GraderteAndreYtelserRepository {
    fun finnAlle(identitetsnummer: Identitetsnummer): List<GraderteAndreYtelser>

    fun finn(id: GraderteAndreYtelserId): GraderteAndreYtelser?

    fun finnForVersjon(versjonId: GraderteAndreYtelserVersjonId): GraderteAndreYtelser?

    fun lagre(graderteAndreYtelser: GraderteAndreYtelser)
}

internal class SamtidigEndringException(
    cause: Throwable? = null,
) : RuntimeException("Graderte andre ytelser ble endret av noen andre samtidig", cause)
