-- Store only the order reference returned by Google for an existing verified receipt.
alter table private.play_receipts add column play_order_id text, add column last_order_check timestamptz;
create index play_order_rechecks on private.play_receipts(last_order_check nulls first, token_hash)
  where not voided and play_order_id is not null;

create function public.remember_play_order(p_hash text, p_order text)
returns void language sql security definer set search_path='' as $$
  update private.play_receipts set play_order_id=p_order
    where token_hash=p_hash and not voided and play_order_id is null
      and length(p_order) between 1 and 128;
$$;

-- Limit calls and rotate through active orders. Rechecks never grant access.
create function public.next_play_order_checks()
returns table(order_ref text) language sql security definer set search_path='' as $$
  with due as (
    select token_hash from private.play_receipts
      where not voided and play_order_id is not null
        and (last_order_check is null or last_order_check < now()-interval '4 minutes')
      order by last_order_check nulls first, token_hash limit 5 for update skip locked
  )
  update private.play_receipts r set last_order_check=now()
    from due where r.token_hash=due.token_hash returning r.play_order_id;
$$;
revoke all on function public.remember_play_order(text,text), public.next_play_order_checks() from public, anon, authenticated;
grant execute on function public.remember_play_order(text,text), public.next_play_order_checks() to service_role;
