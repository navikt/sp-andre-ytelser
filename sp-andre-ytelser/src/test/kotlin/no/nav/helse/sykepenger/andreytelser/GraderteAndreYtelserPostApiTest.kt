package no.nav.helse.sykepenger.andreytelser

import com.github.navikt.tbd_libs.personpseudoid.Identitetsnummer
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import no.nav.helse.sykepenger.andreytelser.GraderteAndreYtelserType.FORELDREPENGER
import no.nav.helse.sykepenger.andreytelser.rest.configureRestApi
import no.nav.helse.sykepenger.andreytelser.rest.graderteAndreYtelserApi
import no.nav.security.mock.oauth2.MockOAuth2Server
import no.nav.sykepenger.libs.ktor.auth.AzureAdConfig
import no.nav.sykepenger.libs.ktor.auth.NavIdent
import no.nav.sykepenger.libs.ktor.auth.TilgangsgrupperTilTilganger
import no.nav.sykepenger.libs.ktor.auth.configureJwtAuthentication
import no.nav.sykepenger.libs.testing.testdata.lagIdentitetsnummer
import no.nav.sykepenger.libs.testing.testdata.lagNavIdent
import no.nav.sykepenger.libs.testing.testdata.lagOrganisasjonsnummer
import no.nav.sykepenger.libs.testing.testdata.sep
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import tools.jackson.databind.JsonNode
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class GraderteAndreYtelserPostApiTest {
    private val oauth = MockOAuth2Server().also { it.start() }
    private val personProvider = FakePersonProvider()
    private val identitetsnummer = Identitetsnummer(lagIdentitetsnummer())
    private val pseudoId = personProvider.nyPersonPseudoId(identitetsnummer).value
    private val saksbehandlerIdent = lagNavIdent()
    private val organisasjonsnummer = lagOrganisasjonsnummer()
    private var transaksjonProvider = InMemoryTransaksjonProvider()

    @BeforeEach
    fun nullstill() {
        transaksjonProvider = InMemoryTransaksjonProvider()
    }

    @AfterAll
    fun stopp() {
        oauth.shutdown()
    }

    @Test
    fun `første lagring gir sekvensnummer 1 og legger endringsmelding i outboxen`() {
        val svar =
            send(
                request(
                    versjon = null,
                    endringer = listOf(endring(23 sep 2024, begrunnelse = "første sett med datoer"), endring(24 sep 2024, begrunnelse = "andre sett med datoer")),
                ),
            )

        assertEquals(HttpStatusCode.NoContent, svar.status)
        assertEquals("", svar.body)
        val lagret = assertNotNull(lagret())
        assertEquals(1, lagret.versjonsnummer)
        assertEquals(NavIdent(saksbehandlerIdent), lagret.events.single().utførtAvSaksbehandlerIdent)
        assertEquals(
            listOf("første sett med datoer", "andre sett med datoer"),
            listOf(23 sep 2024, 24 sep 2024).map { lagret.begrunnelse(it) },
        )
        assertEquals(listOf(23 sep 2024), endringsmeldinger().map { it.fom() })
        endringsmeldinger().single().also {
            assertEquals("ARBEIDSTAKER", it["yrkesaktivitetstype"].asString())
            assertEquals(organisasjonsnummer, it["organisasjonsnummer"].asString())
            assertEquals(identitetsnummer.value, it["fødselsnummer"].asString())
        }
        assertEquals(
            listOf(identitetsnummer, identitetsnummer),
            transaksjonProvider.outbox.meldinger.map { it.identitetsnummer },
        )
    }

    @Test
    fun `lagrer hver endring med sine datoer, sin ytelsesfordeling og sin begrunnelse`() {
        val første = endring(23 sep 2024, 24 sep 2024, begrunnelse = "første sett med datoer")
        val andre = endring(25 sep 2024, fordeling = fordeling(foreldrepenger = 20, sykdomsgrad = 60), begrunnelse = "andre sett med datoer")

        send(request(versjon = null, endringer = listOf(første, andre)))

        val lagret = assertNotNull(lagret())
        assertEquals(listOf(første.tilDomene(), andre.tilDomene()), lagret.events.single().endringer)
    }

    @Test
    fun `legger saksbehandlerhandling i outboxen før endringsmeldingen`() {
        val behandlingId = UUID.randomUUID()

        send(request(versjon = null, endringer = listOf(endring(23 sep 2024)), behandlingId = behandlingId, vedtaksperiodeId = null))

        val event = assertNotNull(lagret()).events.single()
        assertEquals(
            listOf("saksbehandlerhandling", "graderte_andre_ytelser_endret"),
            outboxmeldinger().map { it["@event_name"].asString() },
        )
        saksbehandlerhandlinger().single().also {
            assertEquals(saksbehandlerIdent, it["saksbehandlerIdent"].asString())
            assertEquals(event.handlingId.verdi, it.uuid("handlingId"))
            assertEquals("GRADERTE_ANDRE_YTELSER_ENDRET", it["handlingType"].asString())
            assertEquals(true, it["kreverTotrinnsvurdering"].asBoolean())
            assertEquals(event.tidspunkt, Instant.parse(it["tidspunkt"].asString()))
            assertEquals(behandlingId, it.uuid("behandlingId"))
            assertTrue(it.path("vedtaksperiodeId").isMissingNode)
        }
    }

    @Test
    fun `saksbehandlerhandling får vedtaksperiodeId når forespørselen har det`() {
        val vedtaksperiodeId = UUID.randomUUID()

        val svar = send(request(versjon = null, endringer = listOf(endring(23 sep 2024)), behandlingId = null, vedtaksperiodeId = vedtaksperiodeId))

        assertEquals(HttpStatusCode.NoContent, svar.status)
        saksbehandlerhandlinger().single().also {
            assertEquals(vedtaksperiodeId, it.uuid("vedtaksperiodeId"))
            assertTrue(it.path("behandlingId").isMissingNode)
        }
    }

    @Test
    fun `avviser forespørsel med både behandlingId og vedtaksperiodeId`() {
        val svar = send(request(versjon = null, endringer = listOf(endring(23 sep 2024)), behandlingId = UUID.randomUUID(), vedtaksperiodeId = UUID.randomUUID()))

        assertFeil(svar, "UGYLDIG_KOBLING")
        assertIngentingLagret()
    }

    @Test
    fun `avviser forespørsel uten behandlingId og vedtaksperiodeId`() {
        val svar = send(request(versjon = null, endringer = listOf(endring(23 sep 2024)), behandlingId = null, vedtaksperiodeId = null))

        assertFeil(svar, "UGYLDIG_KOBLING")
        assertIngentingLagret()
    }

    @Test
    fun `lagring med gjeldende sekvensnummer endrer bare datoene den inneholder og gir neste sekvensnummer`() {
        send(request(versjon = null, endringer = listOf(endring(23 sep 2024, 24 sep 2024))))

        val svar = send(request(versjon = 1, endringer = listOf(endring(24 sep 2024, fordeling = fordeling(sykdomsgrad = 10)))))

        assertEquals(HttpStatusCode.NoContent, svar.status)
        val lagret = assertNotNull(lagret())
        assertEquals(2, lagret.versjonsnummer)
        assertEquals(mapOf(23 sep 2024 to fordeling().tilDomene(), 24 sep 2024 to fordeling(sykdomsgrad = 10).tilDomene()), lagret.dager)
        assertEquals(listOf(23 sep 2024, 24 sep 2024), endringsmeldinger().map { it.fom() })
        assertEquals(lagret.events.map { it.handlingId.verdi }, saksbehandlerhandlinger().map { it.uuid("handlingId") })
    }

    @Test
    fun `lagring uten virkning gir 204 uten hendelse og uten meldinger`() {
        send(request(versjon = null, endringer = listOf(endring(23 sep 2024))))

        val svar = send(request(versjon = 1, endringer = listOf(endring(23 sep 2024), endring(24 sep 2024, fordeling = null))))

        assertEquals(HttpStatusCode.NoContent, svar.status)
        assertEquals(1, lagret()?.events?.size)
        assertEquals(1, endringsmeldinger().size)
        assertEquals(1, saksbehandlerhandlinger().size)
    }

    @Test
    fun `første lagring som bare fjerner ytelser, lagrer ingenting`() {
        val svar = send(request(versjon = null, endringer = listOf(endring(23 sep 2024, fordeling = null))))

        assertEquals(HttpStatusCode.NoContent, svar.status)
        assertIngentingLagret()
    }

    @Test
    fun `avviser utdatert sekvensnummer`() {
        send(request(versjon = null, endringer = listOf(endring(23 sep 2024))))
        send(request(versjon = 1, endringer = listOf(endring(23 sep 2024, fordeling = fordeling(sykdomsgrad = 10)))))

        val svar = send(request(versjon = 1, endringer = listOf(endring(23 sep 2024, fordeling = fordeling(sykdomsgrad = 20)))))

        assertFeil(svar, "UTDATERT_TILSTAND", HttpStatusCode.Conflict)
        assertEquals(2, lagret()?.events?.size)
        assertEquals(2, endringsmeldinger().size)
        assertEquals(2, saksbehandlerhandlinger().size)
    }

    @Test
    fun `avviser endring uten versjon når graderte andre ytelser finnes`() {
        send(request(versjon = null, endringer = listOf(endring(23 sep 2024))))

        val svar = send(request(versjon = null, endringer = listOf(endring(23 sep 2024, fordeling = fordeling(sykdomsgrad = 10)))))

        assertFeil(svar, "UTDATERT_TILSTAND", HttpStatusCode.Conflict)
        assertEquals(1, lagret()?.events?.size)
    }

    @Test
    fun `avviser versjon når graderte andre ytelser ikke finnes`() {
        val svar = send(request(versjon = 1, endringer = listOf(endring(23 sep 2024))))

        assertFeil(svar, "UTDATERT_TILSTAND", HttpStatusCode.Conflict)
        assertIngentingLagret()
    }

    @Test
    fun `svarer 409 når en annen har lagret samme versjon samtidig`() {
        send(request(versjon = null, endringer = listOf(endring(23 sep 2024))))
        val outboxFør = outboxmeldinger().size
        val samtidig =
            InMemoryTransaksjonProvider(
                graderteAndreYtelser =
                    object : GraderteAndreYtelserRepository by transaksjonProvider.graderteAndreYtelser {
                        override fun lagre(graderteAndreYtelser: GraderteAndreYtelser) = throw SamtidigEndringException()
                    },
                outbox = transaksjonProvider.outbox,
            )

        val svar = send(request(versjon = 1, endringer = listOf(endring(23 sep 2024, fordeling = fordeling(sykdomsgrad = 10)))), transaksjoner = samtidig)

        assertFeil(svar, "UTDATERT_TILSTAND", HttpStatusCode.Conflict)
        assertEquals(1, lagret()?.events?.size)
        assertEquals(outboxFør, outboxmeldinger().size)
    }

    @Test
    fun `ny begrunnelse alene gir ny versjon`() {
        send(request(versjon = null, endringer = listOf(endring(23 sep 2024))))

        send(request(versjon = 1, endringer = listOf(endring(23 sep 2024, begrunnelse = "ny dokumentasjon"))))

        val lagret = assertNotNull(lagret())
        assertEquals(2, lagret.events.size)
        assertEquals("ny dokumentasjon", lagret.begrunnelse(23 sep 2024))
    }

    @Test
    fun `endring uten ytelsesfordeling fjerner ytelsene`() {
        send(request(versjon = null, endringer = listOf(endring(23 sep 2024, 24 sep 2024))))

        val svar = send(request(versjon = 1, endringer = listOf(endring(24 sep 2024, fordeling = null, begrunnelse = "feilregistrert"))))

        assertEquals(HttpStatusCode.NoContent, svar.status)
        val lagret = assertNotNull(lagret())
        assertEquals(mapOf(23 sep 2024 to fordeling().tilDomene()), lagret.dager)
        assertEquals("feilregistrert", lagret.begrunnelse(24 sep 2024))
        assertEquals(listOf(23 sep 2024, 24 sep 2024), endringsmeldinger().map { it.fom() })
    }

    @Test
    fun `ulike organisasjonsnumre gir hver sin strøm`() {
        val annetOrganisasjonsnummer = lagOrganisasjonsnummer()

        send(request(versjon = null, endringer = listOf(endring(23 sep 2024))))
        val svar = send(request(versjon = null, endringer = listOf(endring(23 sep 2024)), organisasjonsnummer = annetOrganisasjonsnummer))

        assertEquals(HttpStatusCode.NoContent, svar.status)
        assertEquals(
            setOf(organisasjonsnummer, annetOrganisasjonsnummer),
            transaksjonProvider.graderteAndreYtelser
                .finnAlle(identitetsnummer)
                .map { it.id.organisasjonsnummer }
                .toSet(),
        )
    }

    @Test
    fun `godtar frilans uten organisasjonsnummer`() {
        val svar = send(request(versjon = null, endringer = listOf(endring(23 sep 2024)), yrkesaktivitet = "FRILANS", organisasjonsnummer = null))

        assertEquals(HttpStatusCode.NoContent, svar.status)
        assertNotNull(transaksjonProvider.graderteAndreYtelser.finn(GraderteAndreYtelserId(identitetsnummer, Yrkesaktivitetstype.FRILANS, null)))
    }

    @Test
    fun `lagrer helgedager som andre dager`() {
        val datoer = arrayOf(27 sep 2024, 28 sep 2024, 29 sep 2024, 30 sep 2024)

        send(request(versjon = null, endringer = listOf(endring(*datoer))))

        assertEquals(datoer.toSet(), lagret()?.dager?.keys)
    }

    @Test
    fun `avviser samme dato i to endringer`() {
        val svar = send(request(versjon = null, endringer = listOf(endring(23 sep 2024), endring(23 sep 2024, fordeling = fordeling(sykdomsgrad = 10)))))

        assertFeil(svar, "OVERLAPPENDE_DATOER")
        assertIngentingLagret()
    }

    @Test
    fun `avviser ytelsesfordeling uten ytelser`() {
        val svar = send(request(versjon = null, endringer = listOf(endring(23 sep 2024, fordeling = fordeling(foreldrepenger = null, sykdomsgrad = 80, arbeidsgrad = 20, sykdomsgradFørFordeling = 80)))))

        assertFeil(svar, "MANGLER_YTELSER")
        assertIngentingLagret()
    }

    @Test
    fun `avviser grad utenfor grensene`() {
        val svar = send(request(versjon = null, endringer = listOf(endring(23 sep 2024, fordeling = fordeling(sykdomsgradFørFordeling = 101)))))

        assertFeil(svar, "GRAD_UTENFOR_GRENSER")
        assertIngentingLagret()
    }

    @Test
    fun `avviser grader som ikke summerer til 100`() {
        val svar = send(request(versjon = null, endringer = listOf(endring(23 sep 2024, fordeling = fordeling(arbeidsgrad = 21)))))

        assertFeil(svar, "SUM_ER_IKKE_100")
        assertIngentingLagret()
    }

    @Test
    fun `avviser arbeidsgrad som øker`() {
        val svar = send(request(versjon = null, endringer = listOf(endring(23 sep 2024, fordeling = fordeling(foreldrepenger = 30, sykdomsgrad = 30, arbeidsgrad = 40, sykdomsgradFørFordeling = 70)))))

        assertFeil(svar, "ARBEIDSGRAD_OKER")
        assertIngentingLagret()
    }

    @Test
    fun `avviser endring med blank begrunnelse`() {
        val svar = send(request(versjon = null, endringer = listOf(endring(23 sep 2024), endring(24 sep 2024, fordeling = null, begrunnelse = " "))))

        assertFeil(svar, "MANGLER_BEGRUNNELSE")
        assertIngentingLagret()
    }

    @Test
    fun `avviser forespørsel uten endringer`() {
        val svar = send(request(versjon = null, endringer = emptyList()))

        assertFeil(svar, "MANGLER_ENDRINGER")
        assertIngentingLagret()
    }

    @Test
    fun `avviser endring uten datoer`() {
        val svar = send(request(versjon = null, endringer = listOf(endring(23 sep 2024), endring())))

        assertFeil(svar, "MANGLER_ENDRINGER")
        assertIngentingLagret()
    }

    @Test
    fun `avviser ytelsesfordeling uten sykdomsgrad før fordeling`() {
        val svar = send(request(versjon = null, endringer = listOf(endring(23 sep 2024, fordeling = fordeling(sykdomsgradFørFordeling = null)))))

        assertEquals(HttpStatusCode.BadRequest, svar.status)
        assertIngentingLagret()
    }

    @Test
    fun `validerer før versjonen sjekkes`() {
        val svar = send(request(versjon = 7, endringer = listOf(endring(23 sep 2024, fordeling = fordeling(sykdomsgradFørFordeling = 101)))))

        assertFeil(svar, "GRAD_UTENFOR_GRENSER")
        assertIngentingLagret()
    }

    @Test
    fun `avviser ugyldig request-body`() {
        val svar = send("""{ "yrkesaktivitet": "ARBEIDSTAKER" }""")

        assertEquals(HttpStatusCode.BadRequest, svar.status)
        assertIngentingLagret()
    }

    @Test
    fun `krever skrivetilgang`() {
        val svar = send(request(versjon = null, endringer = listOf(endring(23 sep 2024))), grupper = listOf("les"))

        assertEquals(HttpStatusCode.Forbidden, svar.status)
        assertIngentingLagret()
    }

    @Test
    fun `tar imot det gamle formatet med dager og UUID som versjon i overgangen`() {
        val første = send(requestMedDager(versjon = null, dager = listOf(dag(23 sep 2024), dag(24 sep 2024))))
        val førsteVersjon = assertNotNull(lagret()).gjeldendeVersjonId

        val andre = send(requestMedDager(versjon = førsteVersjon, dager = listOf(dagUtenYtelser(24 sep 2024))))

        assertEquals(HttpStatusCode.OK, første.status)
        assertEquals(førsteVersjon, første.json.uuid("versjon"))
        assertEquals(HttpStatusCode.OK, andre.status)
        val lagret = assertNotNull(lagret())
        assertEquals(lagret.gjeldendeVersjonId, andre.json.uuid("versjon"))
        assertEquals(2, lagret.versjonsnummer)
        assertEquals(setOf(23 sep 2024), lagret.dager.keys)
        assertEquals(2, saksbehandlerhandlinger().size)
    }

    @Test
    fun `svarer som før med MANGLER_ENDRINGER når det gamle formatet ikke har virkning`() {
        send(requestMedDager(versjon = null, dager = listOf(dag(23 sep 2024))))
        val versjon = assertNotNull(lagret()).gjeldendeVersjonId

        val svar = send(requestMedDager(versjon = versjon, dager = listOf(dag(23 sep 2024))))

        assertFeil(svar, "MANGLER_ENDRINGER")
        assertEquals(1, lagret()?.events?.size)
    }

    @Test
    fun `avviser utdatert UUID-versjon i det gamle formatet`() {
        send(requestMedDager(versjon = null, dager = listOf(dag(23 sep 2024))))

        val svar = send(requestMedDager(versjon = UUID.randomUUID(), dager = listOf(dag(23 sep 2024, begrunnelse = "ny"))))

        assertFeil(svar, "UTDATERT_TILSTAND", HttpStatusCode.Conflict)
        assertEquals(1, lagret()?.events?.size)
    }

    @Test
    fun `validerer det gamle formatet med de samme reglene`() {
        val svar = send(requestMedDager(versjon = null, dager = listOf(dag(23 sep 2024, begrunnelse = " "))))

        assertFeil(svar, "MANGLER_BEGRUNNELSE")
        assertIngentingLagret()
    }

    private data class Svar(
        val status: HttpStatusCode,
        val body: String,
    ) {
        val json: JsonNode get() = jacksonObjectMapper().readTree(body)
    }

    private fun send(
        body: String,
        grupper: List<String> = listOf("les", "skriv"),
        transaksjoner: TransaksjonProvider<Transaksjonskontekst> = transaksjonProvider,
    ): Svar {
        lateinit var svar: Svar
        testApplication {
            application {
                configureJwtAuthentication(
                    AzureAdConfig("sp-andre-ytelser", oauth.issuerUrl("azure").toString(), oauth.jwksUrl("azure").toString()),
                    TilgangsgrupperTilTilganger.fraEnv(mapOf("TILGANG_LES" to "les", "TILGANG_SKRIV" to "skriv")),
                )
                configureRestApi(personProvider, FakeTilgangskontroll()) { personTilgang ->
                    graderteAndreYtelserApi(transaksjoner, personTilgang)
                }
            }
            val token =
                oauth
                    .issueToken(
                        issuerId = "azure",
                        audience = "sp-andre-ytelser",
                        claims = mapOf("NAVident" to saksbehandlerIdent, "oid" to UUID.randomUUID().toString(), "groups" to grupper),
                    ).serialize()
            val response =
                client.post("/api/personer/$pseudoId/graderte-andre-ytelser") {
                    bearerAuth(token)
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
            svar = Svar(response.status, response.bodyAsText())
        }
        return svar
    }

    private fun assertFeil(
        svar: Svar,
        forventetKode: String,
        forventetStatus: HttpStatusCode = HttpStatusCode.BadRequest,
    ) {
        assertEquals(forventetStatus, svar.status)
        assertEquals(forventetKode, svar.json["code"].asString())
    }

    private fun assertIngentingLagret() {
        assertTrue(transaksjonProvider.graderteAndreYtelser.finnAlle(identitetsnummer).isEmpty())
        assertTrue(outboxmeldinger().isEmpty())
    }

    private fun lagret() =
        transaksjonProvider.graderteAndreYtelser.finn(
            GraderteAndreYtelserId(identitetsnummer, Yrkesaktivitetstype.ARBEIDSTAKER, organisasjonsnummer),
        )

    private fun outboxmeldinger() = transaksjonProvider.outbox.meldinger.map { it.json }

    private fun outboxmeldinger(eventName: String) = outboxmeldinger().filter { it["@event_name"].asString() == eventName }

    private fun endringsmeldinger() = outboxmeldinger("graderte_andre_ytelser_endret")

    private fun saksbehandlerhandlinger() = outboxmeldinger("saksbehandlerhandling")

    private fun JsonNode.fom() = LocalDate.parse(this["fom"].asString())

    private fun JsonNode.uuid(felt: String) = UUID.fromString(this[felt].asString())

    private fun request(
        versjon: Long?,
        endringer: List<EndringJson>,
        yrkesaktivitet: String = "ARBEIDSTAKER",
        organisasjonsnummer: String? = this.organisasjonsnummer,
        behandlingId: UUID? = null,
        vedtaksperiodeId: UUID? = UUID.randomUUID(),
    ) = """
        {
          "yrkesaktivitet": "$yrkesaktivitet",
          "organisasjonsnummer": ${organisasjonsnummer?.let { "\"$it\"" }},
          "versjon": $versjon,
          ${behandlingId?.let { "\"behandlingId\": \"$it\"," }.orEmpty()}
          ${vedtaksperiodeId?.let { "\"vedtaksperiodeId\": \"$it\"," }.orEmpty()}
          "endringer": [${endringer.joinToString(",") { it.json() }}]
        }
        """.trimIndent()

    private fun requestMedDager(
        versjon: UUID?,
        dager: List<String>,
    ) = """
        {
          "yrkesaktivitet": "ARBEIDSTAKER",
          "organisasjonsnummer": "$organisasjonsnummer",
          "versjon": ${versjon?.let { "\"$it\"" }},
          "behandlingId": "${UUID.randomUUID()}",
          "dager": [${dager.joinToString(",")}]
        }
        """.trimIndent()

    private data class EndringJson(
        val datoer: List<LocalDate>,
        val fordeling: FordelingJson?,
        val begrunnelse: String,
    ) {
        fun json() = """{ "datoer": [${datoer.joinToString(",") { "\"$it\"" }}], "ytelsesfordeling": ${fordeling?.json()}, "begrunnelse": "$begrunnelse" }"""

        fun tilDomene() = Endring(datoer.toSortedSet(), fordeling?.tilDomene(), begrunnelse)
    }

    private data class FordelingJson(
        val foreldrepenger: Int?,
        val sykdomsgrad: Int,
        val arbeidsgrad: Int,
        val sykdomsgradFørFordeling: Int?,
    ) {
        fun json(): String {
            val ytelser = foreldrepenger?.let { "\"FORELDREPENGER\": $it" }.orEmpty()
            val førFordeling = sykdomsgradFørFordeling?.let { """, "sykdomsgradFørFordeling": $it""" }.orEmpty()
            return """{ "andreYtelserGrader": { $ytelser }, "sykdomsgrad": $sykdomsgrad, "arbeidsgrad": $arbeidsgrad$førFordeling }"""
        }

        fun tilDomene() =
            Ytelsesfordeling(
                andreYtelserGrader = foreldrepenger?.let { mapOf(FORELDREPENGER to it) }.orEmpty(),
                sykdomsgrad = sykdomsgrad,
                arbeidsgrad = arbeidsgrad,
                sykdomsgradFørFordeling = requireNotNull(sykdomsgradFørFordeling),
            )
    }

    private fun endring(
        vararg datoer: LocalDate,
        fordeling: FordelingJson? = fordeling(),
        begrunnelse: String = "en begrunnelse",
    ) = EndringJson(datoer.toList(), fordeling, begrunnelse)

    // Standard: summen er 100, og ytelsene er tatt fra sykdommen
    private fun fordeling(
        foreldrepenger: Int? = 50,
        sykdomsgrad: Int = 30,
        arbeidsgrad: Int = 100 - (foreldrepenger ?: 0) - sykdomsgrad,
        sykdomsgradFørFordeling: Int? = 100 - arbeidsgrad,
    ) = FordelingJson(foreldrepenger, sykdomsgrad, arbeidsgrad, sykdomsgradFørFordeling)

    private fun dag(
        dato: LocalDate,
        begrunnelse: String = "en begrunnelse",
    ) = """{ "dato": "$dato", "andreYtelserGrader": { "FORELDREPENGER": 50 }, "sykdomsgrad": 30, "arbeidsgrad": 20, "sykdomsgradFørFordeling": 80, "begrunnelse": "$begrunnelse" }"""

    private fun dagUtenYtelser(dato: LocalDate) = """{ "dato": "$dato", "andreYtelserGrader": {}, "sykdomsgrad": 80, "arbeidsgrad": 20, "sykdomsgradFørFordeling": 80, "begrunnelse": "en begrunnelse" }"""
}
