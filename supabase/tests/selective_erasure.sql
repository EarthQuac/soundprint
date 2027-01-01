begin;
do $$
declare
  u uuid:=gen_random_uuid(); v uuid:=gen_random_uuid(); sid uuid:=gen_random_uuid();
  mail text:=u::text||'@example.invalid'; receipt uuid; r jsonb;
begin
  if has_function_privilege('authenticated','public.manage_soundprint_data(uuid,uuid,text,text[],uuid,text)','execute') then raise exception 'public RPC'; end if;
  insert into auth.users(id,email,email_confirmed_at) values
    (u,mail,now()),(v,v::text||'@example.invalid',now());
  update auth.users set raw_user_meta_data='{"username":"sample","keep":true}' where id=u;
  insert into auth.sessions(id,user_id) values(sid,u);
  insert into public.listening_history(id,user_id,track_id,event_type,"timestamp") values
    (gen_random_uuid(),u,'fixture','PLAY',1),(gen_random_uuid(),v,'fixture','PLAY',1);
  insert into public.routine_observations(user_id,day,mood_id,hour,start_minute,sessions) values(u,1,'test',1,60,1);
  r:=public.manage_soundprint_data(u,sid,'record',array['account'],null,mail);
  if r->>'error' is distinct from 'invalid_selection' then raise exception 'account accepted'; end if;
  receipt:=(public.manage_soundprint_data(u,sid,'record',array['history'],null,mail)->>'proof')::uuid;
  r:=public.manage_soundprint_data(u,sid,'erase',array['profile'],receipt,mail);
  if r->>'error' is distinct from 'verification_required' then raise exception 'changed selection'; end if;
  r:=public.manage_soundprint_data(u,sid,'erase',array['history'],receipt,mail);
  if (r->>'history')::bigint<=0 or exists(select from public.listening_history where user_id=u)
    or not exists(select from public.listening_history where user_id=v)
    or not exists(select from public.routine_observations where user_id=u) then raise exception 'scope'; end if;
  r:=public.manage_soundprint_data(u,sid,'erase',array['history'],receipt,mail);
  if r->>'error' is distinct from 'verification_required' then raise exception 'replay'; end if;
  begin
    insert into public.listening_history(id,user_id,track_id,event_type,"timestamp") values(gen_random_uuid(),u,'fixture','PLAY',1);
    raise exception 'stale history';
  exception when sqlstate '22023' then null; end;
  receipt:=(public.manage_soundprint_data(u,sid,'record',array['profile','routines'],null,mail)->>'proof')::uuid;
  r:=public.manage_soundprint_data(u,sid,'erase',array['profile','routines'],receipt,mail);
  if exists(select from public.routine_observations where user_id=u)
    or not exists(select from auth.users where id=u and raw_user_meta_data='{"keep":true}'::jsonb)
    or not exists(select from public.account_profiles where id=u and display_name='Listener') then raise exception 'profile or routine'; end if;
  begin
    insert into public.routine_observations(user_id,day,mood_id,hour,start_minute,sessions) values(u,1,'test',1,60,1);
    raise exception 'stale routine';
  exception when sqlstate '22023' then null; end;
  insert into public.routine_observations(user_id,day,mood_id,hour,start_minute,sessions,privacy_epoch) values(u,1,'test',1,60,1,(r->>'routines')::bigint);
  delete from auth.users where id=u;
  if exists(select from private.soundprint_erasure where owner_id=u) then raise exception 'cascade'; end if;
end $$;
select 'selective erasure checks passed' as result;
rollback;
