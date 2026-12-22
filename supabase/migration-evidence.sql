-- Read only. No account records, SQL statements, credentials or user metadata.
-- Emit a single JSON array for compare-history.mjs. A different SQL delimiter,
-- retired migration or missing statement text requires manual investigation.
select coalesce(jsonb_agg(jsonb_build_object(
  'version', version, 'name', name,
  'sha256', case when cardinality(statements)>0 then
    encode(sha256(convert_to(btrim(replace(array_to_string(statements,E'\n'),
      E'\r\n', E'\n'), E' \t\r\n'),'UTF8')), 'hex')
  end
) order by version), '[]'::jsonb) as evidence
from supabase_migrations.schema_migrations;
