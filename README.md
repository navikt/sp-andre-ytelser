# sp-andre-ytelser

Eier graderte andre ytelser for sykepenger. Saksbehandler registrerer andre ytelser med grad i Speil, og appen lagrer dem og gir dem til Spleis når den beregner sykepengene.

## Hva appen gjør

- **Registrering:** Speil kaller API-et direkte for å vise og lagre graderte andre ytelser for en person. Hver lagring gir en ny versjon.
- **Beregning:** Svarer på behovet `GraderteAndreYtelserForBeregning` fra Spleis. Behovet har et tidsrom, og appen svarer bare med dagene i det tidsrommet.
- **Endringer:** Når saksbehandler endrer ytelsene, sier appen fra til Spleis så den kan beregne på nytt, og forteller Spesialist og sp-vilkarsproving om saksbehandlerens handling.

## Integrasjoner

- **Mottar** behov fra Spleis på rapiden.
- **Svarer** med løsningen på rapiden.
- **Sender** endringene og saksbehandlerens handlinger på rapiden.
- **Svarer** på HTTP-kall fra Speil, og fra Sporbar, som henter periodene til vedtaksmeldingene.
- **Henter** tilgangskontroll fra tilgangsmaskinen.

## Bygge og teste

Bygg og kjør testene:

```shell
./gradlew build -x addKtlintFormatGitPreCommitHook
```

Testene bruker Testcontainers og trenger Docker.

## Moduler

- `sp-andre-ytelser`: selve appen.
- `migreringer`: Flyway-migreringer for databasen.
- `opprydding-dev`: svarer på `slett_person` på rapiden i dev og sletter dataene appen har lagret om personen.

## Outbox og leader election

Appen kjører med to replikaer. Begge håndterer HTTP-kall og behov fra Kafka, men bare leader publiserer fra outboxen.
Appen bruker modulene `leader-election` og `outbox` fra [sykepenger-libs](https://github.com/navikt/sykepenger-libs).
Meldingene til rapiden lagres ferdig serialisert i outboxen, i samme transaksjon som endringen.

## Kjøre lokalt

Kjør `./gradlew :sp-andre-ytelser:runLocal`, eller `main` i `LocalApp.kt` (under `src/test`) fra IntelliJ. Appen
starter på port 8484 med data i minnet, uten innlogging og tilgangskontroll:

- OpenAPI: http://localhost:8484/api/openapi.json (Speil genererer klienten sin herfra med orval)
- Swagger UI: http://localhost:8484/api/swagger

Speils lokale proxy henter et fast, fiktivt token fra `http://localhost:8484/local-token`.
Endepunktet finnes bare i `LocalApp`.

## Henvendelser

Spørsmål knyttet til koden eller prosjektet kan stilles som issues her på GitHub.

### For Nav-ansatte

Interne henvendelser kan sendes via Slack i
kanalen [#sykepenger-værsågod](https://nav-it.slack.com/archives/C019637N90X).

## Kode generert av GitHub Copilot

Dette repoet bruker GitHub Copilot til å generere kode.
 