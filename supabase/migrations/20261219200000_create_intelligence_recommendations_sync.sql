create table if not exists public.intelligence_recommendations (
    id uuid primary key,
    user_id uuid not null references auth.users(id) on delete cascade,
    mood_id text not null check (char_length(mood_id) between 1 and 64),
    title text not null check (char_length(title) between 1 and 100),
    source text not null check (source in ('TIME_BASED','PERSONAL_ROUTINE')),
    reason text not null default '' check (char_length(reason) <= 240),
    created_at_ms bigint not null check (created_at_ms > 0),
    tracks jsonb not null default '[]'::jsonb check (jsonb_typeof(tracks) = 'array' and jsonb_array_length(tracks) between 1 and 40),
    inserted_at timestamptz not null default now()
);
create index if not exists intelligence_recommendations_user_created_idx on public.intelligence_recommendations(user_id, created_at_ms desc);
alter table public.intelligence_recommendations enable row level security;
drop policy if exists "Users can read their recommendations" on public.intelligence_recommendations;
create policy "Users can read their recommendations" on public.intelligence_recommendations for select to authenticated using ((select auth.uid()) = user_id);
drop policy if exists "Users can add their recommendations" on public.intelligence_recommendations;
create policy "Users can add their recommendations" on public.intelligence_recommendations for insert to authenticated with check ((select auth.uid()) = user_id);
drop policy if exists "Users can update their recommendations" on public.intelligence_recommendations;
create policy "Users can update their recommendations" on public.intelligence_recommendations for update to authenticated using ((select auth.uid()) = user_id) with check ((select auth.uid()) = user_id);
drop policy if exists "Users can delete their recommendations" on public.intelligence_recommendations;
create policy "Users can delete their recommendations" on public.intelligence_recommendations for delete to authenticated using ((select auth.uid()) = user_id);
grant select, insert, update, delete on public.intelligence_recommendations to authenticated;
revoke all on public.intelligence_recommendations from anon;
