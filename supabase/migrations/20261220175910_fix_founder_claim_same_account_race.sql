-- Close the same-account concurrent Founder claim race.
-- A request can pass the first entitlement check before another request commits.
-- Re-check after taking the singleton offer lock so retries see the committed grant
-- before the capacity check can incorrectly report sold_out.
create or replace function public.claim_soundprint_founder_access(p_user_id uuid)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_offer private.pro_founder_offer%rowtype;
  v_entitlement private.pro_entitlements%rowtype;
  v_confirmed_at timestamptz;
  v_claim_count bigint;
begin
  if p_user_id is null then
    raise exception 'user_id_required' using errcode = '22023';
  end if;

  select u.email_confirmed_at
    into v_confirmed_at
  from auth.users u
  where u.id = p_user_id;

  if not found then
    raise exception 'account_not_found' using errcode = 'P0002';
  end if;

  if v_confirmed_at is null then
    raise exception 'verified_email_required' using errcode = '42501';
  end if;

  -- Fast path for accounts that were already entitled before this request.
  select *
    into v_entitlement
  from private.pro_entitlements e
  where e.user_id = p_user_id
    and e.revoked_at is null
    and e.starts_at <= pg_catalog.now()
    and (e.ends_at is null or e.ends_at > pg_catalog.now())
  order by e.starts_at desc
  limit 1;

  if found then
    return pg_catalog.jsonb_build_object(
      'claimed', v_entitlement.source = 'founder',
      'already_entitled', true,
      'source', v_entitlement.source,
      'ends_at', v_entitlement.ends_at
    );
  end if;

  -- Serialize claims and refresh the account state after any earlier claimant commits.
  select *
    into v_offer
  from private.pro_founder_offer
  where singleton = true
  for update;

  if not found or not v_offer.enabled then
    return pg_catalog.jsonb_build_object(
      'claimed', false,
      'reason', 'offer_unavailable'
    );
  end if;

  -- Critical second check: another request for this same user may have completed
  -- while this request was waiting for the offer-row lock.
  select *
    into v_entitlement
  from private.pro_entitlements e
  where e.user_id = p_user_id
    and e.revoked_at is null
    and e.starts_at <= pg_catalog.now()
    and (e.ends_at is null or e.ends_at > pg_catalog.now())
  order by e.starts_at desc
  limit 1;

  if found then
    return pg_catalog.jsonb_build_object(
      'claimed', v_entitlement.source = 'founder',
      'already_entitled', true,
      'source', v_entitlement.source,
      'ends_at', v_entitlement.ends_at
    );
  end if;

  select count(*)
    into v_claim_count
  from private.pro_founder_claims;

  if v_claim_count >= v_offer.capacity then
    return pg_catalog.jsonb_build_object(
      'claimed', false,
      'reason', 'sold_out',
      'capacity', v_offer.capacity
    );
  end if;

  insert into private.pro_entitlements(user_id, source, metadata)
  values (
    p_user_id,
    'founder',
    pg_catalog.jsonb_build_object('offer', 'first_100_founders')
  )
  returning * into v_entitlement;

  insert into private.pro_founder_claims(user_id, entitlement_id)
  values (p_user_id, v_entitlement.id);

  return pg_catalog.jsonb_build_object(
    'claimed', true,
    'already_entitled', false,
    'source', 'founder',
    'claim_number', v_claim_count + 1,
    'capacity', v_offer.capacity,
    'ends_at', null
  );

exception
  when unique_violation then
    -- Retain the existing idempotent fallback for a concurrent duplicate insert.
    select *
      into v_entitlement
    from private.pro_entitlements e
    where e.user_id = p_user_id
      and e.source = 'founder'
      and e.revoked_at is null
    order by e.starts_at desc
    limit 1;

    if found then
      return pg_catalog.jsonb_build_object(
        'claimed', true,
        'already_entitled', true,
        'source', 'founder',
        'ends_at', null
      );
    end if;

    raise;
end;
$$;

revoke all on function public.claim_soundprint_founder_access(uuid)
  from public, anon, authenticated;
grant execute on function public.claim_soundprint_founder_access(uuid)
  to service_role;
