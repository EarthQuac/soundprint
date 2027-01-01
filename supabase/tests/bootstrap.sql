-- Minimal Supabase role/auth contract. No production identities or network.
create role service_role nologin bypassrls;
create role authenticated nologin;
create role anon nologin;
grant usage on schema public to anon, authenticated, service_role;
-- Reproduce older projects' broad grants before checking our revokes.
alter default privileges in schema public grant all on tables to anon, authenticated, service_role;
alter default privileges in schema public grant execute on functions to anon, authenticated, service_role;
create schema auth;
grant usage on schema auth to anon, authenticated, service_role;
create table auth.users (
  id uuid primary key, email text, raw_user_meta_data jsonb, raw_app_meta_data jsonb,
  email_confirmed_at timestamptz, banned_until timestamptz, deleted_at timestamptz, updated_at timestamptz
);
create table auth.sessions (
  id uuid primary key, user_id uuid references auth.users on delete cascade, not_after timestamptz
);
create function auth.uid() returns uuid language sql stable set search_path = '' as $$
  select nullif(current_setting('request.jwt.claim.sub',true),'')::uuid
$$;
create table auth.identities(provider text, provider_id text);
