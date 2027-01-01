-- Preserve existing receipts. New approvals do not assert or record an age.
alter table private.account_consent alter column adult_confirmed_at drop not null;

create or replace function private.validate_consent(proof jsonb) returns void
language plpgsql set search_path='' as $$
declare
  required jsonb := jsonb_build_object('agreement',true,'transfer',true,
    'revision',private.policy_revision());
begin
  -- Older builds send an extra field. It has no bearing on eligibility.
  if proof is distinct from required and
     proof is distinct from (required || '{"adult":true}'::jsonb) then
    raise exception 'Current account confirmations required' using errcode='42501';
  end if;
end $$;

create or replace function private.record_consent(owner_id uuid, accepted timestamptz)
returns void language sql set search_path='' as $$
  insert into private.account_consent
    (account_id,terms_version,privacy_version,transfer_version,
     terms_agreed_at,privacy_read_at,transfer_consented_at)
  values (owner_id,private.policy_revision(),private.policy_revision(),
    private.policy_revision(),accepted,accepted,accepted)
  on conflict do nothing
$$;
