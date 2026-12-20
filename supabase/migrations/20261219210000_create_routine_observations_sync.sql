create table if not exists public.routine_observations (
    user_id uuid not null references auth.users(id) on delete cascade,
    day integer not null check (day between 0 and 100000),
    mood_id text not null check (char_length(mood_id) between 1 and 64),
    hour smallint not null check (hour between 0 and 23),
    start_minute smallint not null check (start_minute between 0 and 1439 and start_minute / 60 = hour),
    sessions smallint not null default 1 check (sessions between 1 and 500),
    updated_at timestamptz not null default now(),
    primary key (user_id, day, mood_id, hour)
);
create index if not exists routine_observations_user_day_idx on public.routine_observations(user_id, day desc);
alter table public.routine_observations enable row level security;
drop policy if exists "Users can read their routine observations" on public.routine_observations;
create policy "Users can read their routine observations" on public.routine_observations for select to authenticated using ((select auth.uid()) = user_id);
drop policy if exists "Users can add their routine observations" on public.routine_observations;
create policy "Users can add their routine observations" on public.routine_observations for insert to authenticated with check ((select auth.uid()) = user_id);
drop policy if exists "Users can update their routine observations" on public.routine_observations;
create policy "Users can update their routine observations" on public.routine_observations for update to authenticated using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);
drop policy if exists "Users can delete their routine observations" on public.routine_observations;
create policy "Users can delete their routine observations" on public.routine_observations for delete to authenticated using ((select auth.uid()) = user_id);
grant select, insert, update, delete on public.routine_observations to authenticated;
revoke all on public.routine_observations from anon;
