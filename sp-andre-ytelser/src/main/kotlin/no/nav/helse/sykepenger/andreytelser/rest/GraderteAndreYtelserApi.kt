@file:UseContextualSerialization(UUID::class, LocalDate::class, LocalDateTime::class)

package no.nav.helse.sykepenger.andreytelser.rest

import com.github.navikt.tbd_libs.personpseudoid.Identitetsnummer
import io.github.smiley4.ktoropenapi.get
import io.github.smiley4.ktoropenapi.post
import io.ktor.http.HttpStatusCode
import io.ktor.server.auth.principal
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseContextualSerialization
import no.nav.helse.sykepenger.andreytelser.Endring
import no.nav.helse.sykepenger.andreytelser.GraderteAndreYtelser
import no.nav.helse.sykepenger.andreytelser.GraderteAndreYtelserEndretDag
import no.nav.helse.sykepenger.andreytelser.GraderteAndreYtelserId
import no.nav.helse.sykepenger.andreytelser.GraderteAndreYtelserType
import no.nav.helse.sykepenger.andreytelser.GraderteAndreYtelserValidator
import no.nav.helse.sykepenger.andreytelser.GraderteAndreYtelserVersjonId
import no.nav.helse.sykepenger.andreytelser.HandlingType
import no.nav.helse.sykepenger.andreytelser.Kobling
import no.nav.helse.sykepenger.andreytelser.SaksbehandlerEndretGraderteAndreYtelserEvent
import no.nav.helse.sykepenger.andreytelser.SamtidigEndringException
import no.nav.helse.sykepenger.andreytelser.TransaksjonProvider
import no.nav.helse.sykepenger.andreytelser.Transaksjonskontekst
import no.nav.helse.sykepenger.andreytelser.Yrkesaktivitetstype
import no.nav.helse.sykepenger.andreytelser.Ytelsesfordeling
import no.nav.helse.sykepenger.andreytelser.graderteAndreYtelserEndret
import no.nav.helse.sykepenger.andreytelser.rammeverk.openapi.feilsvar
import no.nav.helse.sykepenger.andreytelser.rammeverk.openapi.uuidStiparameter
import no.nav.helse.sykepenger.andreytelser.saksbehandlerhandling
import no.nav.sykepenger.libs.ktor.auth.NavIdent
import no.nav.sykepenger.libs.ktor.auth.SaksbehandlerPrincipal
import no.nav.sykepenger.libs.ktor.auth.Tilgang
import no.nav.sykepenger.libs.logging.MdcKey
import no.nav.sykepenger.libs.logging.medMdc
import no.nav.sykepenger.libs.logging.navngittLogger
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID

private val logger = navngittLogger("no.nav.helse.sykepenger.andreytelser.rest.GraderteAndreYtelserApi")

internal fun Route.graderteAndreYtelserApi(
    transaksjonProvider: TransaksjonProvider<Transaksjonskontekst>,
    personTilgang: PersonTilgang,
) {
    get("/api/personer/{personPseudoId}/graderte-andre-ytelser", {
        operationId = "getGraderteAndreYtelser"
        tags("graderte-andre-ytelser")
        request { uuidStiparameter("personPseudoId") }
        response { code(HttpStatusCode.OK) { body<List<ApiGraderteAndreYtelser>>() } }
        feilsvar(HttpStatusCode.Forbidden, HttpStatusCode.NotFound)
    }) {
        val ident = personTilgang.identMedTilgang(call, Tilgang.Les) ?: return@get
        val graderteAndreYtelser =
            transaksjonProvider.transaksjon { it.graderteAndreYtelser.finnAlle(ident) }
        call.respond(
            graderteAndreYtelser
                .map { it.tilApi() }
                .sortedWith(compareBy(nullsLast()) { ytelser -> ytelser.dager.minOfOrNull { it.dato } }),
        )
    }

    get("/api/personer/{personPseudoId}/graderte-andre-ytelser/versjoner/{versjon}", {
        operationId = "getGraderteAndreYtelserVersjon"
        tags("graderte-andre-ytelser")
        request {
            uuidStiparameter("personPseudoId")
            uuidStiparameter("versjon")
        }
        response { code(HttpStatusCode.OK) { body<ApiGraderteAndreYtelser>() } }
        feilsvar(HttpStatusCode.Forbidden, HttpStatusCode.NotFound)
    }) {
        val ident = personTilgang.identMedTilgang(call, Tilgang.Les) ?: return@get
        val graderteAndreYtelser =
            transaksjonProvider.finnForVersjon(ident, call.parameters["versjon"]) { tilstandVedVersjon(GraderteAndreYtelserVersjonId(it)) }
        if (graderteAndreYtelser == null) {
            call.respondProblem(HttpStatusCode.NotFound, "Fant ikke versjonen")
            return@get
        }
        call.respond(graderteAndreYtelser.tilApi())
    }

    post("/api/personer/{personPseudoId}/graderte-andre-ytelser", {
        operationId = "postGraderteAndreYtelser"
        tags("graderte-andre-ytelser")
        request {
            uuidStiparameter("personPseudoId")
            body<ApiEndreGraderteAndreYtelserRequest>()
        }
        response { code(HttpStatusCode.NoContent) { description = "Endringene er lagret, eller de hadde ingen virkning" } }
        feilsvar(HttpStatusCode.BadRequest, HttpStatusCode.Forbidden, HttpStatusCode.NotFound, HttpStatusCode.Conflict)
    }) {
        val ident = personTilgang.identMedTilgang(call, Tilgang.Skriv) ?: return@post
        val saksbehandlerIdent = call.principal<SaksbehandlerPrincipal>()!!.saksbehandler.navIdent
        val forespørsel = lesForespørsel(call.receive<JsonNode>())

        valideringsfeil(GraderteAndreYtelserValidator.validerEndringer(forespørsel.endringer))?.let { feil ->
            call.respondProblem(HttpStatusCode.BadRequest, feil.title, feil.name)
            return@post
        }

        val id = GraderteAndreYtelserId(ident, forespørsel.yrkesaktivitet.tilDomene(), forespørsel.organisasjonsnummer)
        val resultat =
            medMdc(MdcKey.IDENTITETSNUMMER to ident.value) {
                try {
                    transaksjonProvider.transaksjon { kontekst ->
                        lagreEndring(
                            kontekst,
                            id,
                            forespørsel.versjonsnummer,
                            forespørsel.vedtaksperiodeId,
                            forespørsel.endringer,
                            saksbehandlerIdent,
                        )
                    }
                } catch (_: SamtidigEndringException) {
                    logger.info("En annen lagret graderte andre ytelser samtidig, avviser endringen")
                    EndringResultat.UtdatertTilstand
                }
            }
        when (resultat) {
            EndringResultat.Lagret, EndringResultat.IngenEndringer -> call.respond(HttpStatusCode.NoContent)
            EndringResultat.UtdatertTilstand ->
                ApiPostGraderteAndreYtelserFeil.UTDATERT_TILSTAND.let { call.respondProblem(HttpStatusCode.Conflict, it.title, it.name) }
        }
    }
}

// Ugyldig versjon og versjon som tilhører en annen person gir null som ukjent versjon, så svaret ikke avslører noe
internal fun <T : Any> TransaksjonProvider<Transaksjonskontekst>.finnForVersjon(
    ident: Identitetsnummer,
    versjon: String?,
    finn: GraderteAndreYtelser.(UUID) -> T?,
): T? {
    val gyldigVersjon = versjon?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: return null
    return transaksjon { kontekst ->
        kontekst.graderteAndreYtelser.finnAlle(ident).firstNotNullOfOrNull { it.finn(gyldigVersjon) }
    }
}

private val objectMapper = jacksonObjectMapper()

private class Forespørsel(
    val yrkesaktivitet: ApiYrkesaktivitetstype,
    val organisasjonsnummer: String?,
    val versjonsnummer: Long?,
    val vedtaksperiodeId: UUID,
    val endringer: List<Endring>,
)

// Speil sendte versjonsnummeret i feltet versjon før navikt/sas-issues#621. Vi tar imot begge navnene til Speil sender versjonsnummer.
private class VersjonFørOvergangen(
    val versjon: Long?,
)

private fun lesForespørsel(body: JsonNode): Forespørsel =
    try {
        val request = objectMapper.treeToValue(body, ApiEndreGraderteAndreYtelserRequest::class.java)
        Forespørsel(
            yrkesaktivitet = request.yrkesaktivitet,
            organisasjonsnummer = request.organisasjonsnummer,
            versjonsnummer =
                if (body.has("versjonsnummer")) {
                    request.versjonsnummer
                } else {
                    objectMapper.treeToValue(body, VersjonFørOvergangen::class.java).versjon
                },
            vedtaksperiodeId = request.vedtaksperiodeId,
            endringer = request.endringer.map { it.tilDomene() },
        )
    } catch (feil: JacksonException) {
        throw BadRequestException("Ugyldig request-body", feil)
    }

private sealed interface EndringResultat {
    data object Lagret : EndringResultat

    data object IngenEndringer : EndringResultat

    data object UtdatertTilstand : EndringResultat
}

private fun lagreEndring(
    kontekst: Transaksjonskontekst,
    id: GraderteAndreYtelserId,
    versjonsnummer: Long?,
    vedtaksperiodeId: UUID,
    endringer: List<Endring>,
    saksbehandlerIdent: NavIdent,
): EndringResultat {
    val eksisterende = kontekst.graderteAndreYtelser.finn(id)
    if (versjonsnummer != eksisterende?.versjonsnummer) {
        logger.info(
            "Versjonsnummeret i forespørselen matcher ikke gjeldende versjon av graderte andre ytelser",
            "forespurtVersjonsnummer" to versjonsnummer?.toString(),
            "gjeldendeVersjonsnummer" to eksisterende?.versjonsnummer?.toString(),
        )
        return EndringResultat.UtdatertTilstand
    }

    val graderteAndreYtelser =
        if (eksisterende == null) {
            GraderteAndreYtelser.ny(id, endringer, saksbehandlerIdent)
        } else {
            eksisterende.takeIf { it.endre(endringer, saksbehandlerIdent) != null }
        }
    if (graderteAndreYtelser == null) {
        logger.info(
            "Endringene har ingen virkning på graderte andre ytelser, lagrer ingenting",
            "versjonsnummer" to eksisterende?.versjonsnummer?.toString(),
        )
        return EndringResultat.IngenEndringer
    }
    val event = graderteAndreYtelser.events.last()

    kontekst.graderteAndreYtelser.lagre(graderteAndreYtelser)
    kontekst.outbox.leggTil(
        id.identitetsnummer,
        saksbehandlerhandling(
            identitetsnummer = id.identitetsnummer,
            saksbehandlerIdent = event.utførtAvSaksbehandlerIdent.value,
            handlingId = event.handlingId.verdi,
            handlingType = HandlingType.GRADERTE_ANDRE_YTELSER_ENDRET,
            kreverTotrinnsvurdering = true,
            tidspunkt = event.tidspunkt,
            kobling = Kobling.Vedtaksperiode(vedtaksperiodeId),
        ),
    )
    kontekst.outbox.leggTil(
        id.identitetsnummer,
        graderteAndreYtelserEndret(
            identitetsnummer = id.identitetsnummer,
            fom = event.endringer.minOf { it.datoer.min() },
            yrkesaktivitetstype = id.yrkesaktivitet,
            organisasjonsnummer = id.organisasjonsnummer,
        ),
    )
    logger.info(
        "Lagret ny versjon av graderte andre ytelser",
        "versjonId" to event.versjonId.verdi.toString(),
        "sekvensnummer" to event.sekvensnummer.toString(),
        "yrkesaktivitetstype" to id.yrkesaktivitet.name,
        "antallDager" to event.endringer.sumOf { it.datoer.size }.toString(),
    )
    return EndringResultat.Lagret
}

private fun valideringsfeil(resultat: GraderteAndreYtelserValidator.Resultat) =
    when (resultat) {
        GraderteAndreYtelserValidator.Resultat.OK -> null
        GraderteAndreYtelserValidator.Resultat.ManglerEndringer -> ApiPostGraderteAndreYtelserFeil.MANGLER_ENDRINGER
        GraderteAndreYtelserValidator.Resultat.GradUtenforGrenser -> ApiPostGraderteAndreYtelserFeil.GRAD_UTENFOR_GRENSER
        GraderteAndreYtelserValidator.Resultat.SumErIkke100 -> ApiPostGraderteAndreYtelserFeil.SUM_ER_IKKE_100
        GraderteAndreYtelserValidator.Resultat.ArbeidsgradOker -> ApiPostGraderteAndreYtelserFeil.ARBEIDSGRAD_OKER
        GraderteAndreYtelserValidator.Resultat.ManglerYtelser -> ApiPostGraderteAndreYtelserFeil.MANGLER_YTELSER
        GraderteAndreYtelserValidator.Resultat.ManglerBegrunnelse -> ApiPostGraderteAndreYtelserFeil.MANGLER_BEGRUNNELSE
        GraderteAndreYtelserValidator.Resultat.OverlappendeDatoer -> ApiPostGraderteAndreYtelserFeil.OVERLAPPENDE_DATOER
    }

internal enum class ApiPostGraderteAndreYtelserFeil(
    val title: String,
) {
    MANGLER_ENDRINGER("Mangler endringer"),
    GRAD_UTENFOR_GRENSER("En grad er utenfor tillatte grenser"),
    SUM_ER_IKKE_100("Sykdomsgrad, arbeidsgrad og andre ytelser må til sammen bli 100"),
    ARBEIDSGRAD_OKER("Arbeidsgraden kan ikke øke ved fordeling av andre ytelser"),
    MANGLER_YTELSER("En ytelsesfordeling må ha minst én annen ytelse"),
    MANGLER_BEGRUNNELSE("Hver endring må ha en begrunnelse"),
    OVERLAPPENDE_DATOER("Samme dato kan bare være med i én endring"),
    UTDATERT_TILSTAND("Graderte andre ytelser er endret siden de ble hentet"),
}

@Serializable
internal data class ApiEndreGraderteAndreYtelserRequest(
    val yrkesaktivitet: ApiYrkesaktivitetstype,
    val organisasjonsnummer: String?,
    val versjonsnummer: Long?,
    val vedtaksperiodeId: UUID,
    val endringer: List<ApiGraderteAndreYtelserEndring>,
)

@Serializable
internal data class ApiGraderteAndreYtelserEndring(
    val datoer: List<LocalDate>,
    val ytelsesfordeling: ApiYtelsesfordeling?,
    val begrunnelse: String,
)

@Serializable
internal data class ApiYtelsesfordeling(
    val andreYtelserGrader: Map<ApiGraderteAndreYtelserType, Int>,
    val sykdomsgrad: Int,
    val arbeidsgrad: Int,
    val sykdomsgradFørFordeling: Int,
)

@Serializable
internal enum class ApiGraderteAndreYtelserType {
    FORELDREPENGER,
    SVANGERSKAPSPENGER,
    OMSORGSPENGER,
    PLEIEPENGER,
    OPPLARINGSPENGER,
}

@Serializable
internal enum class ApiYrkesaktivitetstype {
    ARBEIDSTAKER,
    FRILANS,
    ARBEIDSLEDIG,
    SELVSTENDIG,
}

@Serializable
internal data class ApiGraderteAndreYtelser(
    val yrkesaktivitet: ApiYrkesaktivitetstype,
    val organisasjonsnummer: String?,
    val versjonsnummer: Long,
    val versjonId: UUID,
    val dager: List<ApiGraderteAndreYtelserDag>,
    val events: List<ApiGraderteAndreYtelserEvent>,
)

@Serializable
internal data class ApiGraderteAndreYtelserDag(
    val dato: LocalDate,
    val andreYtelserGrader: Map<ApiGraderteAndreYtelserType, Int>,
    val sykdomsgrad: Int,
    val arbeidsgrad: Int,
    val sykdomsgradFørFordeling: Int,
    val begrunnelse: String,
)

@Serializable
internal data class ApiGraderteAndreYtelserEvent(
    val versjonsnummer: Long,
    val versjonId: UUID,
    val tidspunkt: LocalDateTime,
    val utfortAvSaksbehandlerIdent: String,
    val dager: List<ApiGraderteAndreYtelserEndretDag>,
)

@Serializable
internal data class ApiGraderteAndreYtelserEndretDag(
    val dato: LocalDate,
    val andreYtelserGrader: Map<ApiGraderteAndreYtelserType, Int>,
    val sykdomsgrad: Int,
    val arbeidsgrad: Int,
    val sykdomsgradFørFordeling: Int,
    val begrunnelse: String,
    val fraAndreYtelserGrader: Map<ApiGraderteAndreYtelserType, Int>?,
    val fraSykdomsgrad: Int?,
    val fraArbeidsgrad: Int?,
    val fraSykdomsgradFørFordeling: Int?,
)

private fun GraderteAndreYtelser.tilApi() =
    ApiGraderteAndreYtelser(
        yrkesaktivitet = id.yrkesaktivitet.tilApi(),
        organisasjonsnummer = id.organisasjonsnummer,
        versjonsnummer = versjonsnummer,
        versjonId = versjonId.verdi,
        dager =
            dager.toSortedMap().map { (dato, fordeling) ->
                ApiGraderteAndreYtelserDag(
                    dato = dato,
                    andreYtelserGrader = fordeling.andreYtelserGrader.mapKeys { it.key.tilApi() },
                    sykdomsgrad = fordeling.sykdomsgrad,
                    arbeidsgrad = fordeling.arbeidsgrad,
                    sykdomsgradFørFordeling = fordeling.sykdomsgradFørFordeling,
                    begrunnelse = begrunnelse(dato).orEmpty(),
                )
            },
        events = events.map { event -> event.tilApi(endredeDager(event)) },
    )

private fun SaksbehandlerEndretGraderteAndreYtelserEvent.tilApi(endredeDager: List<GraderteAndreYtelserEndretDag>) =
    ApiGraderteAndreYtelserEvent(
        versjonsnummer = sekvensnummer,
        versjonId = versjonId.verdi,
        tidspunkt = tidspunkt.atZone(ZoneId.of("Europe/Oslo")).toLocalDateTime(),
        utfortAvSaksbehandlerIdent = utførtAvSaksbehandlerIdent.value,
        dager = endredeDager.map { it.tilApi() },
    )

private fun GraderteAndreYtelserEndretDag.tilApi(): ApiGraderteAndreYtelserEndretDag {
    val nyFordeling = tilUtfylt
    return ApiGraderteAndreYtelserEndretDag(
        dato = dato,
        andreYtelserGrader = nyFordeling.andreYtelserGrader.mapKeys { it.key.tilApi() },
        sykdomsgrad = nyFordeling.sykdomsgrad,
        arbeidsgrad = nyFordeling.arbeidsgrad,
        sykdomsgradFørFordeling = nyFordeling.sykdomsgradFørFordeling,
        begrunnelse = begrunnelse,
        fraAndreYtelserGrader = fra?.andreYtelserGrader?.mapKeys { it.key.tilApi() },
        fraSykdomsgrad = fra?.sykdomsgrad,
        fraArbeidsgrad = fra?.arbeidsgrad,
        fraSykdomsgradFørFordeling = fra?.sykdomsgradFørFordeling,
    )
}

internal fun GraderteAndreYtelserType.tilApi() =
    when (this) {
        GraderteAndreYtelserType.FORELDREPENGER -> ApiGraderteAndreYtelserType.FORELDREPENGER
        GraderteAndreYtelserType.SVANGERSKAPSPENGER -> ApiGraderteAndreYtelserType.SVANGERSKAPSPENGER
        GraderteAndreYtelserType.OMSORGSPENGER -> ApiGraderteAndreYtelserType.OMSORGSPENGER
        GraderteAndreYtelserType.PLEIEPENGER -> ApiGraderteAndreYtelserType.PLEIEPENGER
        GraderteAndreYtelserType.OPPLARINGSPENGER -> ApiGraderteAndreYtelserType.OPPLARINGSPENGER
    }

private fun Yrkesaktivitetstype.tilApi() =
    when (this) {
        Yrkesaktivitetstype.ARBEIDSTAKER -> ApiYrkesaktivitetstype.ARBEIDSTAKER
        Yrkesaktivitetstype.FRILANS -> ApiYrkesaktivitetstype.FRILANS
        Yrkesaktivitetstype.ARBEIDSLEDIG -> ApiYrkesaktivitetstype.ARBEIDSLEDIG
        Yrkesaktivitetstype.SELVSTENDIG -> ApiYrkesaktivitetstype.SELVSTENDIG
    }

private fun ApiGraderteAndreYtelserEndring.tilDomene() =
    Endring(
        datoer = datoer.toSortedSet(),
        ytelsesfordeling =
            ytelsesfordeling?.let {
                Ytelsesfordeling(
                    andreYtelserGrader = it.andreYtelserGrader.mapKeys { (type, _) -> type.tilDomene() },
                    sykdomsgrad = it.sykdomsgrad,
                    arbeidsgrad = it.arbeidsgrad,
                    sykdomsgradFørFordeling = it.sykdomsgradFørFordeling,
                )
            },
        begrunnelse = begrunnelse,
    )

private fun ApiGraderteAndreYtelserType.tilDomene() =
    when (this) {
        ApiGraderteAndreYtelserType.FORELDREPENGER -> GraderteAndreYtelserType.FORELDREPENGER
        ApiGraderteAndreYtelserType.SVANGERSKAPSPENGER -> GraderteAndreYtelserType.SVANGERSKAPSPENGER
        ApiGraderteAndreYtelserType.OMSORGSPENGER -> GraderteAndreYtelserType.OMSORGSPENGER
        ApiGraderteAndreYtelserType.PLEIEPENGER -> GraderteAndreYtelserType.PLEIEPENGER
        ApiGraderteAndreYtelserType.OPPLARINGSPENGER -> GraderteAndreYtelserType.OPPLARINGSPENGER
    }

private fun ApiYrkesaktivitetstype.tilDomene() =
    when (this) {
        ApiYrkesaktivitetstype.ARBEIDSTAKER -> Yrkesaktivitetstype.ARBEIDSTAKER
        ApiYrkesaktivitetstype.FRILANS -> Yrkesaktivitetstype.FRILANS
        ApiYrkesaktivitetstype.ARBEIDSLEDIG -> Yrkesaktivitetstype.ARBEIDSLEDIG
        ApiYrkesaktivitetstype.SELVSTENDIG -> Yrkesaktivitetstype.SELVSTENDIG
    }
