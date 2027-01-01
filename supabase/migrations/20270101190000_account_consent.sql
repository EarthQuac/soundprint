create schema if not exists private;

create table private.account_consent (
  account_id uuid references auth.users(id) on delete cascade,
  terms_version text not null,
  privacy_version text not null,
  transfer_version text not null,
  adult_confirmed_at timestamptz not null,
  terms_agreed_at timestamptz not null,
  privacy_read_at timestamptz not null,
  transfer_consented_at timestamptz not null,
  primary key(account_id,terms_version,privacy_version,transfer_version)
);
-- Google Auth builds its own metadata. Only the Edge verifier can stage a
-- short-lived approval for the subject of a signed Google ID token.
create table private.google_consent (
  subject text primary key,
  accepted_at timestamptz not null,
  revision text not null
);
alter table private.account_consent enable row level security;
alter table private.google_consent enable row level security;
revoke all on private.account_consent, private.google_consent from public, anon, authenticated;

create function private.policy_revision() returns text language sql immutable
set search_path='' as $$ select '2027-01-01'::text $$;

create function private.validate_consent(proof jsonb) returns void language plpgsql
set search_path='' as $$
begin
  if proof is distinct from jsonb_build_object('adult',true,'agreement',true,
    'transfer',true,'revision',private.policy_revision()) then
    raise exception 'Current account confirmations required' using errcode='42501';
  end if;
end $$;

create function private.record_consent(owner_id uuid, accepted timestamptz)
returns void language sql set search_path='' as $$
  insert into private.account_consent values (owner_id,private.policy_revision(),
    private.policy_revision(),private.policy_revision(),accepted,accepted,accepted,accepted)
  on conflict do nothing
$$;

create function public.google_account_check(p_subject text, p_proof jsonb)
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
  insert into private.google_consent values (p_subject,now(),private.policy_revision())
    on conflict (subject) do update set accepted_at=excluded.accepted_at,revision=excluded.revision;
  return true;
end $$;

create function private.require_signup_consent() returns trigger
language plpgsql security definer set search_path='' as $$
declare accepted timestamptz;
begin
  case new.raw_app_meta_data->>'provider'
    when 'email' then
      perform private.validate_consent(new.raw_user_meta_data->'soundprint_consent');
      accepted := now();
    when 'google' then
      delete from private.google_consent
        where subject = new.raw_user_meta_data->>'sub'
          and revision = private.policy_revision() and accepted_at > now()-interval '3 minutes'
        returning accepted_at into accepted;
      if accepted is null then raise exception 'Google confirmations required'; end if;
    else raise exception 'Unsupported signup method';
  end case;
  perform private.record_consent(new.id,accepted);
  return new;
end $$;
create trigger require_soundprint_consent after insert on auth.users
for each row execute function private.require_signup_consent();

create function public.account_consent_current(p_owner uuid)
returns boolean language sql stable security definer set search_path='' as $$
  select exists(select 1 from private.account_consent where account_id=p_owner
    and terms_version=private.policy_revision() and privacy_version=private.policy_revision()
    and transfer_version=private.policy_revision())
$$;
create function private.my_consent_current() returns boolean language sql stable
security definer set search_path='' as $$ select public.account_consent_current(auth.uid()) $$;

create function public.accept_account_consent(p_owner uuid, p_proof jsonb)
returns boolean language plpgsql security definer set search_path='' as $$
begin
  perform private.validate_consent(p_proof);
  perform private.record_consent(p_owner,now());
  return true;
end $$;

revoke execute on function private.policy_revision(), private.validate_consent(jsonb), private.record_consent(uuid,timestamptz), private.require_signup_consent() from public, anon, authenticated;
revoke all on function public.google_account_check(text,jsonb), public.account_consent_current(uuid),
  public.accept_account_consent(uuid,jsonb), private.my_consent_current() from public,anon,authenticated;
grant execute on function public.google_account_check(text,jsonb),public.account_consent_current(uuid),
  public.accept_account_consent(uuid,jsonb) to service_role;
grant execute on function private.my_consent_current() to authenticated;

do $$
declare t text;
begin
  foreach t in array array['account_profiles','listening_history','routine_observations'] loop
    execute format('create policy current_account_consent on public.%I as restrictive for all to authenticated
      using ((select private.my_consent_current())) with check ((select private.my_consent_current()))',t);
  end loop;
end $$;
