-- Only the Play verification function can bind a verified Google purchase to a grant.
create table private.play_accounts (
  user_id uuid primary key references auth.users(id) on delete cascade,
  play_id uuid unique not null default gen_random_uuid(),
  window_start timestamptz not null default now(),
  attempts integer not null default 1
);
create table private.play_receipts (
  token_hash text primary key check (token_hash ~ '^[0-9a-f]{64}$'),
  user_id uuid not null references private.play_accounts(user_id) on delete cascade,
  entitlement_id uuid unique references private.pro_entitlements(id) on delete cascade,
  voided boolean not null,
  check (voided or entitlement_id is not null)
);
alter table private.play_accounts enable row level security;
alter table private.play_receipts enable row level security;
revoke all on private.play_accounts, private.play_receipts from public, anon, authenticated;

-- A random opaque Play ID survives device changes without disclosing the Supabase UID.
create function public.soundprint_play_account(p_user uuid, p_session uuid)
returns uuid language plpgsql security definer set search_path = '' as $$
declare
  binding private.play_accounts;
begin
  if not exists (select 1 from auth.sessions s where s.id=p_session and s.user_id=p_user
    and (s.not_after is null or s.not_after > now())) then
    raise exception 'invalid_session' using errcode='42501';
  end if;
  insert into private.play_accounts as a (user_id) values (p_user)
  on conflict (user_id) do update set
    attempts = case when a.window_start <= now()-interval '1 minute' then 1 else a.attempts+1 end,
    window_start = case when a.window_start <= now()-interval '1 minute' then now() else a.window_start end
  returning * into binding;
  if binding.attempts > 20 then return null; end if;
  return binding.play_id;
end;
$$;

create function public.soundprint_play_receipt(p_play_id uuid, p_hash text, p_voided boolean)
returns text language plpgsql security definer set search_path = '' as $$
declare
  owner_id uuid;
  grant_id uuid;
  receipt private.play_receipts;
begin
  select user_id into owner_id from private.play_accounts where play_id=p_play_id for update;
  if not found then return 'unknown_account'; end if;
  select * into receipt from private.play_receipts where token_hash=p_hash for update;
  if found and receipt.user_id <> owner_id then return 'wrong_account'; end if;
  -- A refund arriving before or concurrently with an older purchase callback wins.
  if receipt.voided then return 'voided'; end if;
  if p_voided then
    update private.pro_entitlements set revoked_at=now()
      where id=receipt.entitlement_id and user_id=owner_id and source='lifetime' and revoked_at is null;
    insert into private.play_receipts(token_hash,user_id,voided) values(p_hash,owner_id,true)
      on conflict(token_hash) do update set voided=true;
    return 'voided';
  end if;
  if receipt.entitlement_id is null then
    insert into private.pro_entitlements(user_id,source,metadata)
      values(owner_id,'lifetime','{"provider":"google_play","product":"soundprint_pro_lifetime"}')
      returning id into grant_id;
    insert into private.play_receipts(token_hash,user_id,entitlement_id,voided)
      values(p_hash,owner_id,grant_id,false);
  end if;
  return 'recorded';
end;
$$;
revoke all on function public.soundprint_play_account(uuid,uuid),
  public.soundprint_play_receipt(uuid,text,boolean) from public,anon,authenticated;
grant execute on function public.soundprint_play_account(uuid,uuid),
  public.soundprint_play_receipt(uuid,text,boolean) to service_role;
