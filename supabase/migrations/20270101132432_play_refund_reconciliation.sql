-- The scheduled worker only receives a single-use challenge, never a database credential.
create table private.play_refund_run (
  singleton boolean primary key default true check (singleton),
  challenge uuid not null,
  expires_at timestamptz not null
);
alter table private.play_refund_run enable row level security;
revoke all on private.play_refund_run from public, anon, authenticated, service_role;

create function public.claim_play_refund_run(p_challenge uuid)
returns boolean language plpgsql security definer set search_path='' as $$
begin
  delete from private.play_refund_run where challenge=p_challenge and expires_at > clock_timestamp();
  return found;
end;
$$;

-- Only hashes found in Google's full void list are passed by the server.
-- Reuse the same account lock and irreversible receipt transition as RTDN.
create function public.reconcile_play_refunds(p_hashes text[])
returns integer language plpgsql security definer set search_path='' as $$
declare
  item record;
  changed integer := 0;
begin
  if cardinality(p_hashes) > 1000 then raise exception 'page too large'; end if;
  for item in
    select a.play_id, r.token_hash from private.play_receipts r
    join private.play_accounts a using (user_id)
    join private.pro_entitlements e on e.id=r.entitlement_id and e.user_id=r.user_id
    where not r.voided and r.token_hash=any(p_hashes) and e.source='lifetime'
    order by a.play_id, r.token_hash
  loop
    if public.soundprint_play_receipt(item.play_id, item.token_hash, true)='voided' then
      changed := changed + 1;
    end if;
  end loop;
  return changed;
end;
$$;
revoke all on function public.claim_play_refund_run(uuid), public.reconcile_play_refunds(text[]) from public, anon, authenticated;
grant execute on function public.claim_play_refund_run(uuid), public.reconcile_play_refunds(text[]) to service_role;
