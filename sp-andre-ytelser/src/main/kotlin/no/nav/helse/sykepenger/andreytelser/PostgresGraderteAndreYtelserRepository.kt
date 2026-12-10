package no.nav.helse.sykepenger.andreytelser

import com.github.navikt.tbd_libs.personpseudoid.Identitetsnummer
import kotliquery.Row
import kotliquery.Session
import kotliquery.queryOf
import no.nav.sykepenger.libs.ktor.auth.NavIdent
import org.intellij.lang.annotations.Language
import tools.jackson.module.kotlin.jacksonObjectMapper
import tools.jackson.module.kotlin.readValue
import java.sql.SQLException
import java.time.LocalDate

internal class PostgresGraderteAndreYtelserRepository(
    private val session: Session,
) : GraderteAndreYtelserRepository {
    override fun finnAlle(identitetsnummer: Identitetsnummer): List<GraderteAndreYtelser> {
        @Language("PostgreSQL")
        val sql = """
            SELECT * FROM graderte_andre_ytelser_events
            WHERE fødselsnummer = :fodselsnummer
            ORDER BY sekvensnummer
        """
        return session
            .run(queryOf(sql, mapOf("fodselsnummer" to identitetsnummer.value)).map { it.tilEvent() }.asList)
            .groupBy { it.graderteAndreYtelserId }
            .map { (_, events) -> GraderteAndreYtelser.fraLagring(events) }
    }

    override fun finn(id: GraderteAndreYtelserId): GraderteAndreYtelser? {
        @Language("PostgreSQL")
        val sql = """
            SELECT * FROM graderte_andre_ytelser_events
            WHERE fødselsnummer = :fodselsnummer
              AND yrkesaktivitetstype = :yrkesaktivitetstype
              AND organisasjonsnummer IS NOT DISTINCT FROM :organisasjonsnummer
            ORDER BY sekvensnummer
        """
        return session
            .run(
                queryOf(
                    sql,
                    mapOf(
                        "fodselsnummer" to id.identitetsnummer.value,
                        "yrkesaktivitetstype" to id.yrkesaktivitet.tilDb().name,
                        "organisasjonsnummer" to id.organisasjonsnummer,
                    ),
                ).map { it.tilEvent() }.asList,
            ).takeUnless { it.isEmpty() }
            ?.let(GraderteAndreYtelser::fraLagring)
    }

    override fun finnForVersjon(versjonId: GraderteAndreYtelserVersjonId): GraderteAndreYtelser? {
        @Language("PostgreSQL")
        val sql = """
            SELECT alle.* FROM graderte_andre_ytelser_events alle
            JOIN graderte_andre_ytelser_events valgt
              ON valgt.fødselsnummer = alle.fødselsnummer
             AND valgt.yrkesaktivitetstype = alle.yrkesaktivitetstype
             AND valgt.organisasjonsnummer IS NOT DISTINCT FROM alle.organisasjonsnummer
            WHERE valgt.versjon_id = :versjon_id
              AND alle.sekvensnummer <= valgt.sekvensnummer
            ORDER BY alle.sekvensnummer
        """
        return session
            .run(queryOf(sql, mapOf("versjon_id" to versjonId.verdi)).map { it.tilEvent() }.asList)
            .takeUnless { it.isEmpty() }
            ?.let(GraderteAndreYtelser::fraLagring)
    }

    override fun lagre(graderteAndreYtelser: GraderteAndreYtelser) {
        @Language("PostgreSQL")
        val sql = """
            INSERT INTO graderte_andre_ytelser_events (
              versjon_id, handling_id, sekvensnummer, fødselsnummer, yrkesaktivitetstype, organisasjonsnummer,
              tidspunkt, utført_av_saksbehandler_ident, data_json
            )
            VALUES (
              :versjon_id, :handling_id, :sekvensnummer, :fodselsnummer, :yrkesaktivitetstype, :organisasjonsnummer,
              :tidspunkt, :utfort_av_saksbehandler_ident, :data_json::jsonb
            )
            ON CONFLICT (versjon_id) DO NOTHING
        """
        graderteAndreYtelser.events.forEach { event ->
            val id = event.graderteAndreYtelserId
            try {
                session.run(
                    queryOf(
                        sql,
                        mapOf(
                            "versjon_id" to event.versjonId.verdi,
                            "handling_id" to event.handlingId.verdi,
                            "sekvensnummer" to event.sekvensnummer,
                            "fodselsnummer" to id.identitetsnummer.value,
                            "yrkesaktivitetstype" to id.yrkesaktivitet.tilDb().name,
                            "organisasjonsnummer" to id.organisasjonsnummer,
                            "tidspunkt" to event.tidspunkt,
                            "utfort_av_saksbehandler_ident" to event.utførtAvSaksbehandlerIdent.value,
                            "data_json" to objectMapper.writeValueAsString(DbEventData(event.endringer.map { it.tilDb() })),
                        ),
                    ).asUpdate,
                )
            } catch (e: SQLException) {
                if (e.sqlState == UNIQUE_VIOLATION) throw SamtidigEndringException(e)
                throw e
            }
        }
    }

    private fun Row.tilEvent(): SaksbehandlerEndretGraderteAndreYtelserEvent {
        val data = objectMapper.readValue<DbEventData>(string("data_json"))
        return SaksbehandlerEndretGraderteAndreYtelserEvent(
            graderteAndreYtelserId =
                GraderteAndreYtelserId(
                    identitetsnummer = Identitetsnummer(string("fødselsnummer")),
                    yrkesaktivitet = DbYrkesaktivitetstype.valueOf(string("yrkesaktivitetstype")).tilDomene(),
                    organisasjonsnummer = stringOrNull("organisasjonsnummer"),
                ),
            sekvensnummer = long("sekvensnummer"),
            versjonId = GraderteAndreYtelserVersjonId(uuid("versjon_id")),
            handlingId = HandlingId(uuid("handling_id")),
            tidspunkt = instant("tidspunkt"),
            utførtAvSaksbehandlerIdent = NavIdent(string("utført_av_saksbehandler_ident")),
            endringer = data.endringer.map { it.tilDomene() },
        )
    }

    private fun Endring.tilDb() =
        DbEndring(
            datoer = datoer.sorted(),
            ytelsesfordeling =
                ytelsesfordeling?.let {
                    DbYtelsesfordeling(
                        andreYtelserGrader = it.andreYtelserGrader.mapKeys { (type, _) -> type.tilDb() },
                        sykdomsgrad = it.sykdomsgrad,
                        arbeidsgrad = it.arbeidsgrad,
                        sykdomsgradFørFordeling = it.sykdomsgradFørFordeling,
                    )
                },
            begrunnelse = begrunnelse,
        )

    private fun DbEndring.tilDomene() =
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

    private fun GraderteAndreYtelserType.tilDb() =
        when (this) {
            GraderteAndreYtelserType.FORELDREPENGER -> DbYtelsestype.FORELDREPENGER
            GraderteAndreYtelserType.SVANGERSKAPSPENGER -> DbYtelsestype.SVANGERSKAPSPENGER
            GraderteAndreYtelserType.OMSORGSPENGER -> DbYtelsestype.OMSORGSPENGER
            GraderteAndreYtelserType.PLEIEPENGER -> DbYtelsestype.PLEIEPENGER
            GraderteAndreYtelserType.OPPLARINGSPENGER -> DbYtelsestype.OPPLARINGSPENGER
        }

    private fun DbYtelsestype.tilDomene() =
        when (this) {
            DbYtelsestype.FORELDREPENGER -> GraderteAndreYtelserType.FORELDREPENGER
            DbYtelsestype.SVANGERSKAPSPENGER -> GraderteAndreYtelserType.SVANGERSKAPSPENGER
            DbYtelsestype.OMSORGSPENGER -> GraderteAndreYtelserType.OMSORGSPENGER
            DbYtelsestype.PLEIEPENGER -> GraderteAndreYtelserType.PLEIEPENGER
            DbYtelsestype.OPPLARINGSPENGER -> GraderteAndreYtelserType.OPPLARINGSPENGER
        }

    private fun Yrkesaktivitetstype.tilDb() =
        when (this) {
            Yrkesaktivitetstype.ARBEIDSTAKER -> DbYrkesaktivitetstype.ARBEIDSTAKER
            Yrkesaktivitetstype.FRILANS -> DbYrkesaktivitetstype.FRILANS
            Yrkesaktivitetstype.ARBEIDSLEDIG -> DbYrkesaktivitetstype.ARBEIDSLEDIG
            Yrkesaktivitetstype.SELVSTENDIG -> DbYrkesaktivitetstype.SELVSTENDIG
        }

    private fun DbYrkesaktivitetstype.tilDomene() =
        when (this) {
            DbYrkesaktivitetstype.ARBEIDSTAKER -> Yrkesaktivitetstype.ARBEIDSTAKER
            DbYrkesaktivitetstype.FRILANS -> Yrkesaktivitetstype.FRILANS
            DbYrkesaktivitetstype.ARBEIDSLEDIG -> Yrkesaktivitetstype.ARBEIDSLEDIG
            DbYrkesaktivitetstype.SELVSTENDIG -> Yrkesaktivitetstype.SELVSTENDIG
        }

    // Egne enums for det som lagres, så et navnebytte i domenet ikke ødelegger eksisterende rader
    private enum class DbYtelsestype { FORELDREPENGER, SVANGERSKAPSPENGER, OMSORGSPENGER, PLEIEPENGER, OPPLARINGSPENGER }

    private enum class DbYrkesaktivitetstype { ARBEIDSTAKER, FRILANS, ARBEIDSLEDIG, SELVSTENDIG }

    private data class DbEventData(
        val endringer: List<DbEndring>,
    )

    private data class DbEndring(
        val datoer: List<LocalDate>,
        val ytelsesfordeling: DbYtelsesfordeling?,
        val begrunnelse: String,
    )

    private data class DbYtelsesfordeling(
        val andreYtelserGrader: Map<DbYtelsestype, Int>,
        val sykdomsgrad: Int,
        val arbeidsgrad: Int,
        val sykdomsgradFørFordeling: Int,
    )

    private companion object {
        private const val UNIQUE_VIOLATION = "23505"
        private val objectMapper = jacksonObjectMapper()
    }
}
