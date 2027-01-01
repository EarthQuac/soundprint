-- Preserve prior receipts. transfer_version is part of the existing primary key.
alter table private.account_consent alter column transfer_consented_at drop not null;

create or replace function private.validate_consent(proof jsonb) returns void
language plpgsql set search_path='' as $$
declare
  required jsonb := jsonb_build_object('privacy',true,'terms',true,'revision',private.policy_revision());
  legacy jsonb := jsonb_build_object('agreement',true,'transfer',true,'revision',private.policy_revision());
begin
  if proof is distinct from required and proof is distinct from legacy and
     proof is distinct from (legacy || '{"adult":true}'::jsonb) then
    raise exception 'Current account confirmations required' using errcode='42501';
  end if;
end $$;

create or replace function private.record_consent(owner_id uuid, accepted timestamptz)
returns void language sql set search_path='' as $$
  insert into private.account_consent
    (account_id,terms_version,privacy_version,transfer_version,terms_agreed_at,privacy_read_at)
  values (owner_id,private.policy_revision(),private.policy_revision(),'not-requested',accepted,accepted)
  on conflict do nothing
$$;

create or replace function public.account_consent_current(p_owner uuid)
returns boolean language sql stable security definer set search_path='' as $$
  select exists(select 1 from private.account_consent where account_id=p_owner
    and terms_version=private.policy_revision() and privacy_version=private.policy_revision())
$$;
