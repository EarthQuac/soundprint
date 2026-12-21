-- Enforce Pro on the server for Personal Intelligence cloud sync.
--
-- routine_observations is only synced by the app for Pro users, but nothing stopped a modified client
-- from writing to it directly. Writes (insert/update) now require an active Pro entitlement.
-- Reads and deletes stay open to the owner on purpose: people can always see and erase their own data,
-- including after Pro lapses.

-- Cheap, non-probing check: only ever answers for the calling user (auth.uid()), never for another id.
create or replace function public.current_user_has_pro()
returns boolean
language sql
stable
security definer
set search_path = ''
as $$
  select exists (
    select 1
    from private.pro_entitlements e
    where e.user_id = (select auth.uid())
      and e.revoked_at is null
      and e.starts_at <= pg_catalog.now()
      and (e.ends_at is null or e.ends_at > pg_catalog.now())
  );
$$;

revoke all on function public.current_user_has_pro() from public, anon;
grant execute on function public.current_user_has_pro() to authenticated;

drop policy if exists "Users can add their routine observations" on public.routine_observations;
drop policy if exists "Pro users can add their routine observations" on public.routine_observations;
create policy "Pro users can add their routine observations"
  on public.routine_observations for insert to authenticated
  with check ((select auth.uid()) = user_id and (select public.current_user_has_pro()));

drop policy if exists "Users can update their routine observations" on public.routine_observations;
drop policy if exists "Pro users can update their routine observations" on public.routine_observations;
create policy "Pro users can update their routine observations"
  on public.routine_observations for update to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id and (select public.current_user_has_pro()));
