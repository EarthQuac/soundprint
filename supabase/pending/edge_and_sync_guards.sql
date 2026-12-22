-- Forward-only SQL. Validate migration history before assigning a migration ID.
-- Install in a transaction, before deploying the Edge handlers that call it.
-- Schema prerequisites make a missing prior guard an error, not an implicit repair.
do $$
begin
  if to_regprocedure('private.current_user_has_pro()') is null
    or to_regprocedure('public.get_soundprint_pro_status(uuid)') is null
    or to_regprocedure('public.claim_soundprint_founder_access(uuid)') is null then
    raise exception 'Missing SoundPrint authorization prerequisites';
  end if;
end $$;

-- The default schema grants in some projects include TRUNCATE, which bypasses RLS.
revoke all on public.account_profiles, public.listening_history, public.routine_observations,
  public.password_reset_rate_limits from public, anon, authenticated;
grant select, update(display_name, avatar_url) on public.account_profiles to authenticated;
grant select, insert, update, delete on public.listening_history, public.routine_observations to authenticated;
alter table public.account_profiles enable row level security;
alter table public.listening_history enable row level security;
alter table public.routine_observations enable row level security;
alter table public.password_reset_rate_limits enable row level security;
revoke all on function public.get_soundprint_pro_status(uuid),
  public.claim_soundprint_founder_access(uuid),
  public.consume_password_reset_rate_limit(text),
  public.handle_new_soundprint_user(), public.set_account_profile_updated_at()
  from public, anon, authenticated;
grant execute on function public.get_soundprint_pro_status(uuid),
  public.claim_soundprint_founder_access(uuid),
  public.consume_password_reset_rate_limit(text) to service_role;

-- Current IDs are UUID strings. Permit legacy identifiers without scanning or
-- rewriting historical rows on upgrade. The index serves keyset downloads.
alter table public.listening_history add constraint listening_history_track_id_size
  check (octet_length(track_id) between 1 and 1024) not valid;
create index listening_history_user_id_id_idx on public.listening_history(user_id,id);

-- Concurrent device upserts converge on the same result as mergeRoutineObservations.
create function private.merge_soundprint_routine() returns trigger
language plpgsql security invoker set search_path = '' as $$
begin
  if (new.user_id, new.day, new.mood_id, new.hour) is distinct from
     (old.user_id, old.day, old.mood_id, old.hour) then
    raise exception 'Routine key cannot be reassigned' using errcode = '42501';
  end if;
  if new.sessions is null or new.sessions not between 1 and 500 or
     new.start_minute is null or new.start_minute not between 0 and 1439 or
     new.start_minute / 60 <> new.hour then
    raise exception 'Invalid observation' using errcode = '23514';
  end if;
  new.sessions := greatest(old.sessions, new.sessions);
  new.start_minute := least(old.start_minute, new.start_minute);
  new.updated_at := case when (new.sessions, new.start_minute) is distinct from
    (old.sessions, old.start_minute) then pg_catalog.clock_timestamp() else old.updated_at end;
  return new;
end;
$$;
revoke all on function private.merge_soundprint_routine() from public, anon, authenticated;
create trigger soundprint_merge_routine before update on public.routine_observations
  for each row execute function private.merge_soundprint_routine();

-- Four counters and one single-use proof at most per account. Cascade on deletion.
create table private.soundprint_action_limits (
  user_id uuid not null references auth.users(id) on delete cascade,
  action text not null check (action in ('status','claim-founder','verify','delete')),
  started_at timestamptz not null,
  attempts integer not null check (attempts between 1 and 60),
  primary key (user_id, action)
);
create table private.soundprint_delete_proofs (
  user_id uuid primary key references auth.users(id) on delete cascade,
  session_id uuid not null,
  email_hash text not null check (email_hash ~ '^[0-9a-f]{64}$'),
  verified_at timestamptz not null
);
alter table private.soundprint_action_limits enable row level security;
alter table private.soundprint_delete_proofs enable row level security;
revoke all on private.soundprint_action_limits, private.soundprint_delete_proofs from public, anon, authenticated;
create policy deny_api_roles on private.soundprint_action_limits as restrictive
  for all to anon, authenticated using (false) with check (false);
create policy deny_api_roles on private.soundprint_delete_proofs as restrictive
  for all to anon, authenticated using (false) with check (false);

-- Only the Edge service can request these transitions. Recheck the live session
-- and account in addition to Auth.getUser. Only successful OTP verification
-- by that service may record a proof. No caller-supplied clock is accepted.
create function private.authorize_soundprint_action(
  p_action text, p_user_id uuid, p_session_id uuid, p_email_hash text
) returns text language plpgsql security definer set search_path = '' as $$
declare
  v_now timestamptz := pg_catalog.clock_timestamp();
  v_limit integer;
  v_window interval;
begin
  if p_action is null or p_action not in ('status','claim-founder','verify','record','delete')
     or p_session_id is null or p_user_id is null then
    return 'invalid_session';
  end if;
  if not exists (
    select 1 from auth.sessions s join auth.users u on u.id = s.user_id
    where s.id = p_session_id and u.id = p_user_id
      and (s.not_after is null or s.not_after > v_now)
      and (u.banned_until is null or u.banned_until <= v_now)
      and (p_action = 'status' or u.email_confirmed_at is not null)
      and (p_action in ('status','claim-founder') or
        p_email_hash = pg_catalog.encode(pg_catalog.sha256(pg_catalog.convert_to(
          pg_catalog.lower(pg_catalog.btrim(u.email)), 'UTF8')), 'hex'))
  ) then
    return 'invalid_session';
  end if;

  if p_action = 'record' then
    insert into private.soundprint_delete_proofs (user_id, session_id, email_hash, verified_at)
      values (p_user_id, p_session_id, p_email_hash, v_now)
      on conflict (user_id) do update set session_id = excluded.session_id,
        email_hash = excluded.email_hash, verified_at = excluded.verified_at;
    return 'allowed';
  end if;

  v_limit := case p_action when 'status' then 60 when 'claim-founder' then 6
                           when 'verify' then 5 when 'delete' then 3 end;
  v_window := case when p_action in ('verify','delete') then interval '10 minutes'
                   else interval '1 minute' end;
  insert into private.soundprint_action_limits as l (user_id, action, started_at, attempts)
    values (p_user_id, p_action, v_now, 1)
    on conflict (user_id, action) do update set
      attempts = case when l.started_at <= v_now - v_window then 1 else l.attempts + 1 end,
      started_at = case when l.started_at <= v_now - v_window then v_now else l.started_at end
    where l.started_at <= v_now - v_window or l.attempts < v_limit;
  if not found then return 'rate_limited'; end if;

  if p_action = 'delete' then
    delete from private.soundprint_delete_proofs
    where user_id = p_user_id and session_id = p_session_id and email_hash = p_email_hash
      and verified_at <= v_now and verified_at > pg_catalog.clock_timestamp() - interval '10 minutes';
    if not found then return 'verification_required'; end if;
  end if;
  return 'allowed';
end;
$$;
revoke all on function private.authorize_soundprint_action(text,uuid,uuid,text) from public, anon, authenticated;
grant execute on function private.authorize_soundprint_action(text,uuid,uuid,text) to service_role;
create function public.authorize_soundprint_action(
  p_action text, p_user_id uuid, p_session_id uuid, p_email_hash text
) returns text language sql security invoker set search_path = '' as $$
  select private.authorize_soundprint_action(p_action,p_user_id,p_session_id,p_email_hash);
$$;
revoke all on function public.authorize_soundprint_action(text,uuid,uuid,text) from public, anon, authenticated;
grant execute on function public.authorize_soundprint_action(text,uuid,uuid,text) to service_role;

-- Bound expiry housekeeping without changing admission limits.
create or replace function public.consume_password_reset_rate_limit(p_email_hash text)
returns boolean
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_now timestamptz := clock_timestamp();
    rate_limit_row public.password_reset_rate_limits%rowtype;
begin
    if p_email_hash is null or p_email_hash !~ '^[0-9a-f]{64}$' then
        raise exception 'invalid email hash';
    end if;

    delete from public.password_reset_rate_limits
    where email_hash in (
        select email_hash from public.password_reset_rate_limits
        where last_requested_at < v_now - interval '30 days'
        order by last_requested_at limit 100 for update skip locked
    );

    insert into public.password_reset_rate_limits (email_hash, window_started_at)
    values (p_email_hash, v_now)
    on conflict (email_hash) do nothing;

    select * into rate_limit_row
    from public.password_reset_rate_limits
    where email_hash = p_email_hash
    for update;

    if rate_limit_row.last_requested_at is not null
       and rate_limit_row.last_requested_at > v_now - interval '60 seconds' then
        return false;
    end if;

    if rate_limit_row.window_started_at <= v_now - interval '24 hours' then
        update public.password_reset_rate_limits
        set window_started_at = v_now,
            last_requested_at = v_now,
            request_count = 1
        where email_hash = p_email_hash;
        return true;
    end if;

    if rate_limit_row.request_count >= 5 then
        return false;
    end if;

    update public.password_reset_rate_limits
    set last_requested_at = v_now,
        request_count = request_count + 1
    where email_hash = p_email_hash;

    return true;
end;
$$;