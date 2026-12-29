-- One reset marker per account. Never retain an email or a deleted account.
create schema if not exists private;
create table private.soundprint_erasure (
 owner_id uuid primary key references auth.users(id) on delete cascade,
 history bigint not null default 0, routines bigint not null default 0, profile bigint not null default 0
);
create table private.soundprint_data_proof (
 session_id uuid primary key references auth.sessions(id) on delete cascade,
 proof uuid not null default gen_random_uuid(), categories text[] not null,
 mailbox_hash bytea not null, expires_at timestamptz not null
);
alter table private.soundprint_erasure enable row level security;
alter table private.soundprint_data_proof enable row level security;
revoke all on private.soundprint_erasure,private.soundprint_data_proof from public,anon,authenticated;
alter table public.routine_observations add column privacy_epoch bigint not null default 0;

create function private.check_soundprint_epoch() returns trigger
language plpgsql security definer set search_path='' as $$
declare boundary private.soundprint_erasure;
begin
 perform pg_advisory_xact_lock_shared(hashtextextended(new.user_id::text,184));
 select * into boundary from private.soundprint_erasure where owner_id=new.user_id;
 if not found then return new; end if;
 if tg_table_name='listening_history' then
   if boundary.history>0 and new."timestamp"<=boundary.history then
     raise exception 'History predates reset' using errcode='22023';
   end if;
 elsif new.privacy_epoch<>boundary.routines then
   raise exception 'Refresh routines before syncing' using errcode='22023';
 end if;
 return new;
end $$;
revoke all on function private.check_soundprint_epoch() from public,anon,authenticated;
create trigger soundprint_history_epoch before insert or update on public.listening_history
for each row execute function private.check_soundprint_epoch();
create trigger soundprint_routine_epoch before insert or update on public.routine_observations
for each row execute function private.check_soundprint_epoch();

create function public.manage_soundprint_data(p_user uuid,p_session uuid,p_action text,p_categories text[],p_proof uuid,p_email text)
returns jsonb language plpgsql security definer set search_path='' as $$
declare
 boundary private.soundprint_erasure;
 ticket uuid;
 stamp bigint;
begin
 if not exists (select 1 from auth.sessions s join auth.users u on u.id=s.user_id
   where s.id=p_session and s.user_id=p_user and (s.not_after is null or s.not_after>now())
   and u.deleted_at is null and lower(u.email)=p_email and u.email_confirmed_at is not null)
   then return jsonb_build_object('error','invalid_session'); end if;
 if p_action='status' then
   select * into boundary from private.soundprint_erasure where owner_id=p_user;
 else
   if p_action is null or p_action not in ('record','erase') or p_categories is null
     or cardinality(p_categories) not between 1 and 9
     or cardinality(p_categories) <> (select count(distinct x) from unnest(p_categories) x)
     or not (p_categories <@ array['history','routines','profile','offline','analysis','corrections','playlists','smart','favorites'])
     then return jsonb_build_object('error','invalid_selection'); end if;
   if p_action='record' then
     delete from private.soundprint_data_proof where expires_at<=now();
     insert into private.soundprint_data_proof(session_id,categories,mailbox_hash,expires_at)
     values(p_session,p_categories,sha256(convert_to(p_email,'UTF8')),now()+interval '5 minutes')
     on conflict(session_id) do update set proof=excluded.proof,categories=excluded.categories,
       mailbox_hash=excluded.mailbox_hash,expires_at=excluded.expires_at
     returning proof into ticket;
     return jsonb_build_object('proof',ticket);
   end if;
   delete from private.soundprint_data_proof where session_id=p_session and proof=p_proof
     and mailbox_hash=sha256(convert_to(p_email,'UTF8')) and categories=p_categories and expires_at>clock_timestamp();
   if not found then return jsonb_build_object('error','verification_required'); end if;
   perform pg_advisory_xact_lock(hashtextextended(p_user::text,184));
   stamp := floor(extract(epoch from clock_timestamp())*1000)::bigint;
   insert into private.soundprint_erasure(owner_id) values(p_user) on conflict do nothing;
   if 'history'=any(p_categories) then
     delete from public.listening_history where user_id=p_user;
     update private.soundprint_erasure set history=greatest(history+1,stamp) where owner_id=p_user;
   end if;
   if 'routines'=any(p_categories) then
     delete from public.routine_observations where user_id=p_user;
     update private.soundprint_erasure set routines=greatest(routines+1,stamp) where owner_id=p_user;
   end if;
   if 'profile'=any(p_categories) then
     update public.account_profiles set display_name='Listener',avatar_url=null where id=p_user;
     update auth.users set raw_user_meta_data=coalesce(raw_user_meta_data,'{}'::jsonb)-'username'-'display_name'-'avatar_url',
       updated_at=now() where id=p_user and lower(email)=p_email;
     if not found then raise exception 'Account changed'; end if;
     update private.soundprint_erasure set profile=greatest(profile+1,stamp) where owner_id=p_user;
   end if;
   select * into boundary from private.soundprint_erasure where owner_id=p_user;
 end if;
 return jsonb_build_object('history',coalesce(boundary.history,0),'routines',coalesce(boundary.routines,0),
                           'profile',coalesce(boundary.profile,0),'owner',p_user);
end $$;
revoke all on function public.manage_soundprint_data(uuid,uuid,text,text[],uuid,text) from public,anon,authenticated;
grant execute on function public.manage_soundprint_data(uuid,uuid,text,text[],uuid,text) to service_role;
