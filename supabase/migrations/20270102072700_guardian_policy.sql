-- Roll out the new documents without falsely crediting old clients with reading them.
create or replace function private.policy_revision() returns text language sql immutable
set search_path='' as $$ select '2027-01-02'::text $$;

create or replace function private.validate_consent(proof jsonb) returns void
language plpgsql set search_path='' as $$
declare version text := proof->>'revision';
begin
  if version in ('2027-01-01',private.policy_revision()) and
     proof = jsonb_build_object('privacy',true,'terms',true,'revision',version) then return; end if;
  if version='2027-01-01' and (proof-'adult') =
      jsonb_build_object('agreement',true,'transfer',true,'revision',version)
     and (not (proof ? 'adult') or proof->'adult'='true'::jsonb) then return; end if;
  raise insufficient_privilege using message='Current account confirmations required';
end $$;

create or replace function private.check_signup(proof jsonb, address text) returns void
language plpgsql set search_path='' as $$
declare gate text:=proof->>'ageGate';
begin
  if jsonb_typeof(proof) is distinct from 'object' or
     jsonb_typeof(proof->'ageGate') is distinct from 'string' or
     not (proof ? 'privacy' and proof ? 'terms') then
    raise insufficient_privilege using message='Policies required';
  end if;
  perform private.validate_consent(proof-'ageGate');
  if gate='adult' then return; end if;
  delete from private.guardian_requests where id::text=gate and child_hash=private.guardian_hash(address)
    and approved_at is not null and expires_at>now() and revision=private.policy_revision();
  if not found then raise insufficient_privilege using message='Approval required'; end if;
end $$;

create function private.save_policy_receipt(owner_id uuid, accepted timestamptz, version text)
returns void language sql set search_path='' as $$
  insert into private.account_consent
    (account_id,terms_version,privacy_version,transfer_version,terms_agreed_at,privacy_read_at)
  values (owner_id,version,version,'not-requested',accepted,accepted)
  on conflict do nothing
$$;
revoke all on function private.save_policy_receipt(uuid,timestamptz,text) from public,anon,authenticated;

create or replace function public.accept_account_consent(p_owner uuid, p_proof jsonb)
returns boolean language plpgsql security definer set search_path='' as $$
begin
  perform private.validate_consent(p_proof);
  perform private.save_policy_receipt(p_owner,now(),p_proof->>'revision');
  return true;
end $$;

create function public.consent_for_policy(p_owner uuid,p_revision text)
returns boolean language sql stable security definer set search_path='' as $$
  select exists(select from private.account_consent where account_id=p_owner
    and terms_version=p_revision and privacy_version=p_revision)
$$;
revoke all on function public.consent_for_policy(uuid,text) from public,anon,authenticated;
grant execute on function public.consent_for_policy(uuid,text) to service_role;

-- Existing clients and their background jobs still use the January 1 documents.
create or replace function public.account_consent_current(p_owner uuid)
returns boolean language sql stable security definer set search_path='' as $$
  select public.consent_for_policy(p_owner,private.policy_revision())
    or public.consent_for_policy(p_owner,'2027-01-01')
$$;

create or replace function public.google_account_check(p_subject text, p_proof jsonb)
returns boolean language plpgsql security definer set search_path='' as $$
begin
  if p_subject is null or length(p_subject) not between 1 and 255 then
    raise exception 'Invalid subject';
  end if;
  delete from private.google_consent where accepted_at <= now()-interval '3 minutes';
  if exists (select 1 from auth.identities where provider='google' and provider_id=p_subject)
    then return true; end if;
  if p_proof is null then return false; end if;
  perform private.validate_consent(p_proof);
  insert into private.google_consent values (p_subject,now(),p_proof->>'revision')
    on conflict (subject) do update set accepted_at=excluded.accepted_at,revision=excluded.revision;
  return true;
end $$;

create or replace function private.require_signup_consent() returns trigger
language plpgsql security definer set search_path='' as $$
declare accepted timestamptz; version text;
begin
  case new.raw_app_meta_data->>'provider'
    when 'email' then
      perform private.validate_consent(new.raw_user_meta_data->'soundprint_consent');
      accepted := now();
      version := new.raw_user_meta_data->'soundprint_consent'->>'revision';
    when 'google' then
      delete from private.google_consent
        where subject = new.raw_user_meta_data->>'sub'
          and revision in ('2027-01-01',private.policy_revision()) and accepted_at > now()-interval '3 minutes'
        returning accepted_at, revision into accepted, version;
      if accepted is null then raise exception 'Google confirmations required'; end if;
    else raise exception 'Unsupported signup method';
  end case;
  perform private.save_policy_receipt(new.id,accepted,version);
  return new;
end $$;
