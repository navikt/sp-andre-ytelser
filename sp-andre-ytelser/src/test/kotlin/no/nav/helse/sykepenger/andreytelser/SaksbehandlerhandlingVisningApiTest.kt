package no.nav.helse.sykepenger.andreytelser

import com.github.navikt.tbd_libs.personpseudoid.Identitetsnummer
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.testApplication
import no.nav.helse.sykepenger.andreytelser.GraderteAndreYtelserType.OMSORGSPENGER
import no.nav.helse.sykepenger.andreytelser.GraderteAndreYtelserType.SVANGERSKAPSPENGER
import no.nav.helse.sykepenger.andreytelser.rest.configureRestApi
import no.nav.helse.sykepenger.andreytelser.rest.saksbehandlerhandlingVisningApi
import no.nav.security.mock.oauth2.MockOAuth2Server
import no.nav.sykepenger.libs.ktor.auth.AzureAdConfig
import no.nav.sykepenger.libs.ktor.auth.NavIdent
import no.nav.sykepenger.libs.ktor.auth.TilgangsgrupperTilTilganger
import no.nav.sykepenger.libs.ktor.auth.configureJwtAuthentication
import no.nav.sykepenger.libs.testing.assertions.assertJsonEquals
import no.nav.sykepenger.libs.testing.testdata.lagIdentitetsnummer
import no.nav.sykepenger.libs.testing.testdata.lagNavIdent
import no.nav.sykepenger.libs.testing.testdata.lagOrganisasjonsnummer
import no.nav.sykepenger.libs.testing.testdata.sep
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.LocalDate
import java.util.UUID
import kotlin.test.assertEquals

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class SaksbehandlerhandlingVisningApiTest {
    private val oauth = MockOAuth2Server().also { it.start() }
    private var transaksjonProvider = InMemoryTransaksjonProvider()
    private val personProvider = FakePersonProvider()
    private val identitetsnummer = Identitetsnummer(lagIdentitetsnummer())
    private val pseudoId = personProvider.nyPersonPseudoId(identitetsnummer).value
    private val saksbehandlerIdent = NavIdent(lagNavIdent())

    @BeforeEach
    fun nullstill() {
        transaksjonProvider = InMemoryTransaksjonProvider()
    }

    @AfterAll
    fun stopp() {
        oauth.shutdown()
    }

    @Test
    fun `viser endrede dager gruppert med begrunnelsen for hver gruppe`() {
        val graderteAndreYtelser =
            lagGraderteAndreYtelser(
                id = GraderteAndreYtelserId(identitetsnummer, Yrkesaktivitetstype.ARBEIDSTAKER, lagOrganisasjonsnummer()),
                dager = listOf(dag(23 sep 2024), dag(24 sep 2024), dag(25 sep 2024)),
                saksbehandlerIdent = saksbehandlerIdent,
            )
        val event =
            graderteAndreYtelser.endre(
                endringer =
                    endringerFraDager(
                        listOf(
                            dag(23 sep 2024, andreYtelserGrader = mapOf(SVANGERSKAPSPENGER to 30), sykdomsgrad = 70, begrunnelse = "ny dokumentasjon"),
                            dag(24 sep 2024, andreYtelserGrader = mapOf(SVANGERSKAPSPENGER to 30), sykdomsgrad = 70, begrunnelse = "ny dokumentasjon"),
                            dag(25 sep 2024, andreYtelserGrader = mapOf(OMSORGSPENGER to 50), begrunnelse = "byttet ytelse"),
                            dag(27 sep 2024, andreYtelserGrader = mapOf(SVANGERSKAPSPENGER to 20), sykdomsgrad = 80, begrunnelse = "ny periode"),
                            dag(28 sep 2024, andreYtelserGrader = mapOf(SVANGERSKAPSPENGER to 20), sykdomsgrad = 80, begrunnelse = "ny periode"),
                        ),
                    ),
                saksbehandlerIdent = saksbehandlerIdent,
            )!!
        lagre(graderteAndreYtelser)

        val svar = hent(event.handlingId.verdi.toString())

        assertEquals(HttpStatusCode.OK, svar.status)
        assertJsonEquals(
            """
            {
              "felter": [
                {
                  "type": "ENDRINGER",
                  "tittel": "Dager endret",
                  "grupper": [
                    {
                      "rader": [
                        { "navn": "Dato", "fra": null, "til": "23.09.2024 - 24.09.2024" },
                        { "navn": "Svangerskapspenger", "fra": "50 %", "til": "30 %" },
                        { "navn": "Sykdomsgrad", "fra": "50 %", "til": "70 %" },
                        { "navn": "Arbeidsgrad", "fra": null, "til": "0 %" },
                        { "navn": "Begrunnelse", "fra": null, "til": "ny dokumentasjon" }
                      ]
                    },
                    {
                      "rader": [
                        { "navn": "Dato", "fra": null, "til": "25.09.2024" },
                        { "navn": "Svangerskapspenger", "fra": "50 %", "til": "0 %" },
                        { "navn": "Omsorgspenger", "fra": "0 %", "til": "50 %" },
                        { "navn": "Sykdomsgrad", "fra": null, "til": "50 %" },
                        { "navn": "Arbeidsgrad", "fra": null, "til": "0 %" },
                        { "navn": "Begrunnelse", "fra": null, "til": "byttet ytelse" }
                      ]
                    },
                    {
                      "rader": [
                        { "navn": "Dato", "fra": null, "til": "27.09.2024 - 28.09.2024" },
                        { "navn": "Svangerskapspenger", "fra": "0 %", "til": "20 %" },
                        { "navn": "Sykdomsgrad", "fra": "100 %", "til": "80 %" },
                        { "navn": "Arbeidsgrad", "fra": null, "til": "0 %" },
                        { "navn": "Begrunnelse", "fra": null, "til": "ny periode" }
                      ]
                    }
                  ]
                }
              ]
            }
            """.trimIndent(),
            svar.body,
        )
    }

    @Test
    fun `viser første versjon`() {
        val graderteAndreYtelser = ny(identitetsnummer)
        lagre(graderteAndreYtelser)

        val svar =
            hent(
                graderteAndreYtelser.events
                    .last()
                    .handlingId.verdi
                    .toString(),
            )

        assertEquals(HttpStatusCode.OK, svar.status)
        val felter = jacksonObjectMapper().readTree(svar.body)["felter"]
        assertEquals(listOf("Dager endret"), felter.values().map { it["tittel"].asString() })
    }

    @Test
    fun `to klynger inntil hverandre med samme fordeling og ulik begrunnelse vises som to grupper`() {
        val graderteAndreYtelser =
            lagGraderteAndreYtelser(
                id = GraderteAndreYtelserId(identitetsnummer, Yrkesaktivitetstype.FRILANS, null),
                dager =
                    listOf(
                        dag(23 sep 2024, begrunnelse = "første klynge"),
                        dag(24 sep 2024, begrunnelse = "første klynge"),
                        dag(25 sep 2024, begrunnelse = "andre klynge"),
                    ),
                saksbehandlerIdent = saksbehandlerIdent,
            )
        lagre(graderteAndreYtelser)

        val svar =
            hent(
                graderteAndreYtelser.events
                    .last()
                    .handlingId.verdi
                    .toString(),
            )

        val grupper = jacksonObjectMapper().readTree(svar.body)["felter"][0]["grupper"]
        val datoOgBegrunnelse =
            grupper.values().map { gruppe ->
                val rader = gruppe["rader"].values().associate { it["navn"].asString() to it["til"].asString() }
                rader["Dato"] to rader["Begrunnelse"]
            }
        assertEquals(
            listOf("23.09.2024 - 24.09.2024" to "første klynge", "25.09.2024" to "andre klynge"),
            datoOgBegrunnelse,
        )
    }

    @Test
    fun `hver endring vises som egen gruppe, også når innholdet er likt`() {
        val graderteAndreYtelser =
            requireNotNull(
                GraderteAndreYtelser.ny(
                    id = GraderteAndreYtelserId(identitetsnummer, Yrkesaktivitetstype.FRILANS, null),
                    endringer =
                        listOf(
                            lagEndring(lagYtelsesfordeling(), 23 sep 2024, 24 sep 2024, begrunnelse = "lik"),
                            lagEndring(lagYtelsesfordeling(), 26 sep 2024, begrunnelse = "ulik"),
                            lagEndring(lagYtelsesfordeling(), 27 sep 2024, begrunnelse = "lik"),
                            lagEndring(lagYtelsesfordeling(), 30 sep 2024, begrunnelse = "lik"),
                        ),
                    saksbehandlerIdent = saksbehandlerIdent,
                ),
            )
        lagre(graderteAndreYtelser)

        val svar =
            hent(
                graderteAndreYtelser.events
                    .last()
                    .handlingId.verdi
                    .toString(),
            )

        val grupper = jacksonObjectMapper().readTree(svar.body)["felter"][0]["grupper"]
        val datoOgBegrunnelse =
            grupper.values().map { gruppe ->
                val rader = gruppe["rader"].values().associate { it["navn"].asString() to it["til"].asString() }
                rader["Dato"] to rader["Begrunnelse"]
            }
        assertEquals(
            listOf(
                "23.09.2024 - 24.09.2024" to "lik",
                "26.09.2024" to "ulik",
                "27.09.2024" to "lik",
                "30.09.2024" to "lik",
            ),
            datoOgBegrunnelse,
        )
    }

    @Test
    fun `én endring over dager med ulik fordeling før deles slik at hver fra-verdi vises`() {
        val graderteAndreYtelser =
            lagGraderteAndreYtelser(
                id = GraderteAndreYtelserId(identitetsnummer, Yrkesaktivitetstype.FRILANS, null),
                dager =
                    listOf(
                        dag(23 sep 2024, begrunnelse = "første"),
                        dag(24 sep 2024, begrunnelse = "første"),
                        dag(25 sep 2024, andreYtelserGrader = mapOf(OMSORGSPENGER to 50), begrunnelse = "første"),
                    ),
                saksbehandlerIdent = saksbehandlerIdent,
            )
        val event =
            graderteAndreYtelser.endre(
                listOf(
                    lagEndring(
                        Ytelsesfordeling(mapOf(SVANGERSKAPSPENGER to 30), sykdomsgrad = 70, arbeidsgrad = 0, sykdomsgradFørFordeling = 100),
                        23 sep 2024,
                        24 sep 2024,
                        25 sep 2024,
                        begrunnelse = "samlet endring",
                    ),
                ),
                saksbehandlerIdent,
            )!!
        lagre(graderteAndreYtelser)

        val svar = hent(event.handlingId.verdi.toString())

        val grupper = jacksonObjectMapper().readTree(svar.body)["felter"][0]["grupper"]
        val datoOgFra =
            grupper.values().map { gruppe ->
                val rader = gruppe["rader"].values().associateBy { it["navn"].asString() }
                Triple(
                    rader.getValue("Dato")["til"].asString(),
                    rader["Svangerskapspenger"]?.get("fra")?.asString(),
                    rader["Omsorgspenger"]?.get("fra")?.asString(),
                )
            }
        assertEquals(
            listOf(
                Triple("23.09.2024 - 24.09.2024", "50 %", null),
                Triple("25.09.2024", "0 %", "50 %"),
            ),
            datoOgFra,
        )
    }

    @Test
    fun `slår opp handlingen på handlingId, ikke versjonen`() {
        val graderteAndreYtelser = ny(identitetsnummer)
        lagre(graderteAndreYtelser)
        val hendelse = graderteAndreYtelser.events.single()

        val påHandlingId = hent(hendelse.handlingId.verdi.toString())
        val påVersjon = hent(hendelse.versjonId.verdi.toString())

        assertEquals(HttpStatusCode.OK, påHandlingId.status)
        assertEquals(HttpStatusCode.NotFound, påVersjon.status)
    }

    @Test
    fun `ukjent handlingId gir 404`() {
        lagre(ny(identitetsnummer))

        val svar = hent(UUID.randomUUID().toString())

        assertEquals(HttpStatusCode.NotFound, svar.status)
        assertEquals("Fant ikke detaljer", jacksonObjectMapper().readTree(svar.body)["title"].asString())
    }

    @Test
    fun `handling som tilhører en annen person gir samme svar som ukjent handlingId`() {
        val andres = ny(Identitetsnummer(lagIdentitetsnummer()))
        lagre(andres)

        val annenPerson =
            hent(
                andres.events
                    .last()
                    .handlingId.verdi
                    .toString(),
            )
        val ukjent = hent(UUID.randomUUID().toString())

        assertEquals(HttpStatusCode.NotFound, annenPerson.status)
        assertEquals(ukjent.status, annenPerson.status)
        assertEquals(ukjent.utenInstance(), annenPerson.utenInstance())
    }

    @Test
    fun `ugyldig handlingId gir samme svar som ukjent handlingId`() {
        val ugyldig = hent("ikke-en-uuid")
        val ukjent = hent(UUID.randomUUID().toString())

        assertEquals(HttpStatusCode.NotFound, ugyldig.status)
        assertEquals(ukjent.utenInstance(), ugyldig.utenInstance())
    }

    @Test
    fun `krever lesetilgang`() {
        val graderteAndreYtelser = ny(identitetsnummer)
        lagre(graderteAndreYtelser)

        val svar =
            hent(
                graderteAndreYtelser.events
                    .last()
                    .handlingId.verdi
                    .toString(),
                grupper = emptyList(),
            )

        assertEquals(HttpStatusCode.Forbidden, svar.status)
    }

    private data class Svar(
        val status: HttpStatusCode,
        val body: String,
    ) {
        fun utenInstance(): Map<String, String> =
            jacksonObjectMapper()
                .readTree(body)
                .properties()
                .filter { it.key != "instance" }
                .associate { it.key to it.value.toString() }
    }

    private fun hent(
        handlingId: String,
        grupper: List<String> = listOf("les"),
    ): Svar {
        lateinit var svar: Svar
        testApplication {
            application {
                configureJwtAuthentication(
                    AzureAdConfig("sp-andre-ytelser", oauth.issuerUrl("azure").toString(), oauth.jwksUrl("azure").toString()),
                    TilgangsgrupperTilTilganger.fraEnv(mapOf("TILGANG_LES" to "les", "TILGANG_SKRIV" to "skriv")),
                )
                configureRestApi(personProvider, FakeTilgangskontroll()) { personTilgang ->
                    saksbehandlerhandlingVisningApi(transaksjonProvider, personTilgang)
                }
            }
            val token =
                oauth
                    .issueToken(
                        issuerId = "azure",
                        audience = "sp-andre-ytelser",
                        claims = mapOf("NAVident" to saksbehandlerIdent.value, "oid" to UUID.randomUUID().toString(), "groups" to grupper),
                    ).serialize()
            val response = client.get("/api/personer/$pseudoId/saksbehandlerhandlinger/$handlingId/visning") { bearerAuth(token) }
            svar = Svar(response.status, response.bodyAsText())
        }
        return svar
    }

    private fun lagre(graderteAndreYtelser: GraderteAndreYtelser) {
        transaksjonProvider.graderteAndreYtelser.lagre(graderteAndreYtelser)
    }

    private fun ny(identitetsnummer: Identitetsnummer) =
        lagGraderteAndreYtelser(
            id = GraderteAndreYtelserId(identitetsnummer, Yrkesaktivitetstype.FRILANS, null),
            dager = listOf(dag(23 sep 2024)),
            saksbehandlerIdent = saksbehandlerIdent,
        )

    private fun dag(
        dato: LocalDate,
        andreYtelserGrader: Map<GraderteAndreYtelserType, Int> = mapOf(SVANGERSKAPSPENGER to 50),
        sykdomsgrad: Int = 50,
        begrunnelse: String = "en begrunnelse",
    ) = GraderteAndreYtelserDag(
        dato = dato,
        andreYtelserGrader = andreYtelserGrader,
        sykdomsgrad = sykdomsgrad,
        arbeidsgrad = 0,
        sykdomsgradFørFordeling = sykdomsgrad + andreYtelserGrader.values.sum(),
        begrunnelse = begrunnelse,
    )
}
