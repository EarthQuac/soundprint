-- Pro status: pick the strongest active entitlement and report the server clock.
--
-- 1. A later-starting temporary grant (admin/trial/monthly/annual) used to shadow an open-ended
--    Founder/Lifetime grant because rows were ordered by starts_at only. That flipped `source` and
--    silently removed Founder/Lifetime-only capabilities. Rank open-ended grants first, then by source.
-- 2. Return `server_now` so clients can anchor offline expiry to server time instead of the device clock.
create or replace function public.get_soundprint_pro_status(p_user_id uuid)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_entitlement private.pro_entitlements%rowtype;
  v_capacity integer;
  v_enabled boolean;
  v_claimed bigint;
  v_is_founder boolean := false;
  v_has_pro boolean := false;
begin
  if p_user_id is not null then
    select * into v_entitlement
    from private.pro_entitlements e
    where e.user_id = p_user_id
      and e.revoked_at is null
      and e.starts_at <= pg_catalog.now()
      and (e.ends_at is null or e.ends_at > pg_catalog.now())
    order by
      (e.ends_at is null) desc,
      case e.source
        when 'lifetime' then 0
        when 'founder'  then 1
        when 'admin'    then 2
        when 'annual'   then 3
        when 'monthly'  then 4
        else 5
      end,
      e.ends_at desc nulls first,
      e.starts_at desc
    limit 1;
    v_has_pro := found;

    select exists(
      select 1 from private.pro_founder_claims c where c.user_id = p_user_id
    ) into v_is_founder;
  end if;

  select capacity, enabled
    into v_capacity, v_enabled
  from private.pro_founder_offer
  where singleton = true;

  select count(*) into v_claimed from private.pro_founder_claims;

  return pg_catalog.jsonb_build_object(
    'has_pro', v_has_pro,
    'source', case when v_has_pro then v_entitlement.source else null end,
    'expires_at', case when v_has_pro then v_entitlement.ends_at else null end,
    'server_now', pg_catalog.now(),
    'is_founder', v_is_founder,
    'founder_offer_enabled', coalesce(v_enabled, false),
    'founder_capacity', coalesce(v_capacity, 100),
    'founder_claimed', v_claimed,
    'founder_remaining', greatest(coalesce(v_capacity, 100) - v_claimed, 0)
  );
end;
$$;

revoke all on function public.get_soundprint_pro_status(uuid) from public, anon, authenticated;
grant execute on function public.get_soundprint_pro_status(uuid) to service_role;
