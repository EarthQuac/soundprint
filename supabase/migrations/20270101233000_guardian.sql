-- Review migration. Apply together with the new clients and Edge handlers.
create table private.guardian_requests (
  id uuid primary key, child_hash bytea not null, guardian_hash bytea not null,
  link_hash bytea unique, sent_at timestamptz not null default now(),
  expires_at timestamptz not null default now()+interval '24 hours',
  approved_at timestamptz, revision text not null
);
create table private.guardian_canceled(id uuid primary key, until_at timestamptz not null);
create table private.guardian_limits(address_hash bytea primary key, next_at timestamptz not null);
alter table private.guardian_requests enable row level security;
alter table private.guardian_canceled enable row level security;
alter table private.guardian_limits enable row level security;
revoke all on private.guardian_requests,private.guardian_canceled,private.guardian_limits from public,anon,authenticated;

create function private.guardian_hash(s text) returns bytea language sql immutable strict
set search_path='' as $$ select sha256(convert_to(lower(btrim(s)),'UTF8')) $$;
create function private.expire_guardian() returns void language plpgsql security definer set search_path='' as $$
begin
  delete from private.guardian_requests where expires_at<=now();
  delete from private.guardian_canceled where until_at<=now();
  delete from private.guardian_limits where next_at<=now();
end $$;
create function public.guardian_action(op text,handle uuid,child text,guardian text,link uuid)
returns text language plpgsql security definer set search_path='' as $$
declare
  r private.guardian_requests%rowtype;
  ch bytea:=private.guardian_hash(child);
  gh bytea:=private.guardian_hash(guardian);
begin
  if op in ('approve','decline') then
    select * into r from private.guardian_requests where link_hash=private.guardian_hash(handle::text)
      and expires_at>now() and revision=private.policy_revision() for update;
    if not found then return 'expired'; end if;
    if op='decline' then
      delete from private.guardian_requests where id=r.id;
      return 'declined';
    end if;
    update private.guardian_requests set approved_at=now(),link_hash=null where id=r.id;
    return 'approved';
  end if;
  perform pg_advisory_xact_lock(hashtextextended(handle::text,0));
  if op='cancel' then
    delete from private.guardian_requests where id=handle;
    -- A short cancellation marker prevents a delayed send recreating a deleted request.
    insert into private.guardian_canceled values(handle,now()+interval '5 minutes') on conflict do nothing;
    return 'canceled';
  end if;
  select * into r from private.guardian_requests where id=handle for update;
  if found then
    if r.expires_at<=now() or r.revision<>private.policy_revision() then return 'expired'; end if;
    if r.approved_at is not null then return 'approved'; end if;
    if op='status' then return 'waiting'; end if;
    if r.child_hash<>ch or r.guardian_hash<>gh then return 'expired'; end if;
  end if;
  if op<>'send' or ch=gh or child='' or guardian='' or
     exists(select from private.guardian_canceled where id=handle and until_at>now()) then return 'expired'; end if;
  perform private.expire_guardian();
  insert into private.guardian_limits values(gh,now()+interval '60 seconds') on conflict do nothing;
  if not found then return 'limited'; end if;
  insert into private.guardian_requests(id,child_hash,guardian_hash,link_hash,revision)
    values(handle,ch,gh,private.guardian_hash(link::text),private.policy_revision())
    on conflict(id) do update set link_hash=excluded.link_hash,sent_at=now(),expires_at=excluded.expires_at;
  return 'waiting';
end $$;

create function private.check_signup(proof jsonb, address text) returns void
language plpgsql set search_path='' as $$
declare gate text:=proof->>'ageGate';
begin
  -- Missing fields can arrive as SQL NULL or as the JSON value null.
  -- JSON key removal is only valid after confirming an object.
  if jsonb_typeof(proof) is distinct from 'object' then
    raise insufficient_privilege using message='Policies required';
  end if;
  if proof-'ageGate' is distinct from jsonb_build_object('terms',true,'privacy',true,'revision',private.policy_revision())
    then raise insufficient_privilege using message='Policies required'; end if;
  if gate='adult' then return; end if;
  delete from private.guardian_requests where id::text=gate and child_hash=private.guardian_hash(address)
    and approved_at is not null and expires_at>now() and revision=private.policy_revision();
  if not found then raise insufficient_privilege using message='Approval required'; end if;
end $$;
create function private.guard_email_signup() returns trigger language plpgsql security definer set search_path='' as $$
begin
  if new.raw_app_meta_data->>'provider'='email' then
    perform private.check_signup(new.raw_user_meta_data->'soundprint_consent',new.email);
    new.raw_user_meta_data:=new.raw_user_meta_data #- '{soundprint_consent,ageGate}';
  end if;
  return new;
end $$;
create trigger guard_email_signup before insert on auth.users for each row execute function private.guard_email_signup();

create function public.google_signup_gate(p_subject text,p_email text,p_proof jsonb)
returns boolean language plpgsql security definer set search_path='' as $$
begin
  if p_proof is null then return public.google_account_check(p_subject,null); end if;
  perform private.check_signup(p_proof,p_email);
  return public.google_account_check(p_subject,p_proof-'ageGate');
end $$;
revoke all on function private.guardian_hash(text),private.expire_guardian(),private.check_signup(jsonb,text),
 private.guard_email_signup(),public.guardian_action(text,uuid,text,text,uuid),public.google_signup_gate(text,text,jsonb)
 from public,anon,authenticated;
revoke execute on function public.google_account_check(text,jsonb) from service_role;
grant execute on function public.guardian_action(text,uuid,text,text,uuid),public.google_signup_gate(text,text,jsonb) to service_role;
do $$ begin
 if exists(select from pg_extension where extname='pg_cron') then
  perform cron.schedule('expire-guardian','*/10 * * * *','select private.expire_guardian()');
 end if;
end $$;
