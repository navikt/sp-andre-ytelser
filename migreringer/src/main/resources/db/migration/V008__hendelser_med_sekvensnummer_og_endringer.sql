-- Hendelsene får sekvensnummer, versjon_id og handling_id, og data_json går fra dager til endringer.
-- Dagens versjon blir både versjon_id og handling_id. Sekvensnummeret følger den gamle avspillingsrekkefølgen (versjon, UUIDv7).
ALTER TABLE graderte_andre_ytelser_events RENAME COLUMN versjon TO versjon_id;
ALTER TABLE graderte_andre_ytelser_events ADD COLUMN handling_id uuid;
ALTER TABLE graderte_andre_ytelser_events ADD COLUMN sekvensnummer bigint;

UPDATE graderte_andre_ytelser_events
SET handling_id = versjon_id;

UPDATE graderte_andre_ytelser_events hendelse
SET sekvensnummer = nummerert.sekvensnummer
FROM (
    SELECT versjon_id,
           row_number() OVER (
               PARTITION BY fødselsnummer, yrkesaktivitetstype, organisasjonsnummer
               ORDER BY versjon_id
           ) AS sekvensnummer
    FROM graderte_andre_ytelser_events
) nummerert
WHERE hendelse.versjon_id = nummerert.versjon_id;

-- Datoer med lik fordeling og begrunnelse blir én endring, slik endringerFraDager gjør det. Datoene trenger ikke henge sammen.
-- En dag uten andre ytelser var en fjerning og får ytelsesfordeling null. Vurderingen og fra-verdiene tas ikke med.
-- Står samme dato flere ganger i en hendelse, beholdes den siste, slik den gamle avspillingen gjorde.
WITH dager AS (
    SELECT DISTINCT ON (hendelse.versjon_id, (dag ->> 'dato')::date)
           hendelse.versjon_id,
           (dag ->> 'dato')::date AS dato,
           CASE
               WHEN dag -> 'andreYtelserGrader' = '{}'::jsonb THEN NULL
               ELSE jsonb_build_object(
                   'andreYtelserGrader', dag -> 'andreYtelserGrader',
                   'sykdomsgrad', dag -> 'sykdomsgrad',
                   'arbeidsgrad', dag -> 'arbeidsgrad',
                   'sykdomsgradFørFordeling', dag -> 'sykdomsgradFørFordeling'
               )
           END AS ytelsesfordeling,
           dag ->> 'begrunnelse' AS begrunnelse
    FROM graderte_andre_ytelser_events hendelse,
         jsonb_array_elements(hendelse.data_json -> 'dager') WITH ORDINALITY AS element(dag, posisjon)
    ORDER BY hendelse.versjon_id, (dag ->> 'dato')::date, posisjon DESC
),
endringer AS (
    SELECT versjon_id,
           min(dato) AS første_dato,
           jsonb_build_object(
               'datoer', jsonb_agg(to_jsonb(dato) ORDER BY dato),
               'ytelsesfordeling', ytelsesfordeling,
               'begrunnelse', begrunnelse
           ) AS endring
    FROM dager
    GROUP BY versjon_id, ytelsesfordeling, begrunnelse
)
UPDATE graderte_andre_ytelser_events hendelse
SET data_json = jsonb_build_object(
    'endringer',
    COALESCE(
        (SELECT jsonb_agg(endringer.endring ORDER BY endringer.første_dato)
         FROM endringer
         WHERE endringer.versjon_id = hendelse.versjon_id),
        '[]'::jsonb
    )
);

ALTER TABLE graderte_andre_ytelser_events ALTER COLUMN handling_id SET NOT NULL;
ALTER TABLE graderte_andre_ytelser_events ALTER COLUMN sekvensnummer SET NOT NULL;

ALTER TABLE graderte_andre_ytelser_events
    ADD CONSTRAINT graderte_andre_ytelser_events_handling_id_key UNIQUE (handling_id);

-- Hindrer at to samtidige lagringer får samme sekvensnummer. Frilans og andre uten organisasjonsnummer har NULL der.
ALTER TABLE graderte_andre_ytelser_events
    ADD CONSTRAINT graderte_andre_ytelser_events_sekvensnummer_key
        UNIQUE NULLS NOT DISTINCT (fødselsnummer, yrkesaktivitetstype, organisasjonsnummer, sekvensnummer);

DROP INDEX graderte_andre_ytelser_events_stream_idx;
