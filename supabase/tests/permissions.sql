-- Runs against disposable data only. Each failed assertion aborts this job.
do $$
declare
  r text;
  tbl text;
  fn regprocedure;
begin
  if exists(select from pg_class where relnamespace in ('public'::regnamespace,'private'::regnamespace)
    and relkind in ('r','p') and not relrowsecurity) then raise exception 'RLS disabled'; end if;
  if exists(select from pg_class where relnamespace='public'::regnamespace and relkind in ('v','m'))
    then raise exception 'Unexpected exposed view requires review'; end if;
  foreach r in array array['anon','authenticated'] loop
    for fn in select oid::regprocedure from pg_proc where pronamespace in ('public'::regnamespace,'private'::regnamespace)
    loop
      if has_function_privilege(r, fn, 'execute') and not
         (r='authenticated' and fn in ('private.current_user_has_pro()'::regprocedure,'private.my_consent_current()'::regprocedure)) then
        raise exception 'Unexpected execution privilege for % on %', r, fn;
      end if;
    end loop;
    for tbl in select oid::regclass::text from pg_class
      where relnamespace in ('private'::regnamespace,'public'::regnamespace) and relkind='r'
    loop
      if has_table_privilege(r,tbl,'TRUNCATE,TRIGGER,REFERENCES') then
        raise exception 'Non-RLS privilege for % on %',r,tbl;
      end if;
      if (r='anon' or tbl like 'private.%' or tbl='password_reset_rate_limits')
         and (has_table_privilege(r,tbl,'DELETE') or has_any_column_privilege(r,tbl,'SELECT,INSERT,UPDATE')) then
        raise exception 'Direct table access for % on %',r,tbl;
      end if;
    end loop;
  end loop;
end $$;

set role authenticated;
set request.jwt.claim.sub = '10000000-0000-4000-8000-000000000001';
do $$
declare
  n int := 0;
  page_count int;
  last_id uuid;
begin
  if (select count(*) from public.account_profiles) <> 1 then raise exception 'Profile isolation'; end if;
  update public.account_profiles set display_name='Changed';
  if not found then raise exception 'Profile update rejected'; end if;
  begin
    update public.account_profiles set created_at=now();
    raise exception 'Profile timestamp writable';
  exception when insufficient_privilege then null; end;
  loop
    select count(*), max(id::text)::uuid into page_count,last_id from (
      select id from public.listening_history where last_id is null or id>last_id order by id limit 100
    ) page;
    exit when page_count=0;
    n := n+page_count;
  end loop;
  if n<>1003 then raise exception 'Lost or cross-account history rows %', n; end if;
  begin
    update public.listening_history set user_id='10000000-0000-4000-8000-000000000002';
    raise exception 'Reassigned listening history';
  exception when insufficient_privilege then null; end;
  begin
    insert into public.listening_history(id,user_id,track_id,event_type,"timestamp")
    values(gen_random_uuid(),auth.uid(),repeat('x',1025),'PLAY',1);
    raise exception 'Oversized write accepted';
  exception when check_violation then null; end;
  if (select count(*) from public.routine_observations)<>1 then raise exception 'Routine isolation'; end if;
  begin
    update public.routine_observations set sessions=4;
    raise exception 'Non-Pro routine update accepted';
  exception when insufficient_privilege then null; end;
  begin
    insert into public.routine_observations(user_id,day,mood_id,hour,start_minute,sessions)
    values (auth.uid(),2,'focus',12,740,2);
    raise exception 'Non-Pro routine insert accepted';
  exception when insufficient_privilege then null; end;
end $$;
reset role;
insert into private.pro_entitlements(user_id,source) values(auth.uid(),'lifetime');
set role authenticated;
do $$
begin
  insert into public.routine_observations(user_id,day,mood_id,hour,start_minute,sessions)
  values(auth.uid(),1,'focus',12,750,1)
  on conflict(user_id,day,mood_id,hour) do update set start_minute=excluded.start_minute,sessions=excluded.sessions;
  if not exists(select from public.routine_observations where start_minute=740 and sessions=2)
    then raise exception 'Stale routine overwrote evidence'; end if;
  update public.routine_observations set start_minute=730, sessions=4;
  if not exists(select from public.routine_observations where start_minute=730 and sessions=4)
    then raise exception 'Routine merge lost data'; end if;
  begin
    insert into public.routine_observations(user_id,day,mood_id,hour,start_minute,sessions)
    values('10000000-0000-4000-8000-000000000002',2,'focus',12,740,2);
    raise exception 'Cross-account Pro write';
  exception when insufficient_privilege then null; end;
end $$;
reset role;
delete from private.pro_entitlements where source='lifetime';
set role authenticated;
do $$
begin
  delete from public.routine_observations;
  if not found then raise exception 'Owner cannot erase lapsed routine'; end if;
end $$;
reset role;
do $$
begin
  if (select count(*) from public.routine_observations)<>1 then raise exception 'Cross-account erase'; end if;
end $$;
set role service_role;
do $$
declare
  u uuid := '10000000-0000-4000-8000-000000000001';
  s uuid := '20000000-0000-4000-8000-000000000001';
  fingerprint text := encode(sha256(convert_to('one@example.invalid','UTF8')),'hex');
begin
  if public.authorize_soundprint_action('verify',u,'20000000-0000-4000-8000-000000000003',fingerprint)
    <> 'invalid_session' then raise exception 'Cross-account session'; end if;
  if public.authorize_soundprint_action('record',u,s,repeat('a',64)) <> 'invalid_session'
    then raise exception 'Email changed'; end if;
  for i in 1..5 loop
    if public.authorize_soundprint_action('verify',u,s,fingerprint)<>'allowed'
      then raise exception 'Early throttling'; end if;
  end loop;
  if public.authorize_soundprint_action('verify',u,s,fingerprint)<>'rate_limited'
    then raise exception 'No OTP throttling'; end if;
  if public.authorize_soundprint_action('record',u,s,fingerprint)<>'allowed'
    then raise exception 'Proof not issued'; end if;
  if public.authorize_soundprint_action('delete',u,'20000000-0000-4000-8000-000000000002',fingerprint)
    <> 'verification_required' then raise exception 'Proof transferred across sessions'; end if;
  if public.consume_password_reset_rate_limit(repeat('a',64)) is not true then raise exception 'Reset rejected'; end if;
  if public.consume_password_reset_rate_limit(repeat('a',64)) is not false then raise exception 'Reset replay'; end if;
end $$;
reset role;
update private.soundprint_delete_proofs set verified_at=now()-interval '11 minutes';
set role service_role;
do $$
begin
  if public.authorize_soundprint_action('delete','10000000-0000-4000-8000-000000000001',
      '20000000-0000-4000-8000-000000000001',encode(sha256(convert_to('one@example.invalid','UTF8')),'hex'))
    <> 'verification_required' then raise exception 'Expired proof accepted'; end if;
end $$;
reset role;
-- Reset only the isolated fixture's attempt budget before concurrent tests.
delete from private.soundprint_action_limits;
