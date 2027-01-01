-- Run as postgres in the SoundPrint project after deploying play-refunds.
-- The destination is intentionally fixed. No service-role key in cron or pg_net.
create extension if not exists pg_cron;
create extension if not exists pg_net with schema extensions;

create or replace function private.queue_play_refunds()
returns bigint language plpgsql security invoker set search_path='' as $$
declare
  nonce uuid := gen_random_uuid();
begin
  insert into private.play_refund_run(singleton,challenge,expires_at)
    values (true,nonce,clock_timestamp() + interval '90 seconds')
    on conflict(singleton) do update set challenge=excluded.challenge, expires_at=excluded.expires_at;
  return net.http_post(
    url := 'https://qyhueaxhxvmnblztrizg.supabase.co/functions/v1/play-refunds',
    headers := '{"Content-Type":"application/json"}'::jsonb,
    body := jsonb_build_object('challenge',nonce),
    timeout_milliseconds := 30000
  );
end;
$$;
revoke all on function private.queue_play_refunds() from public, anon, authenticated, service_role;
select cron.schedule('soundprint-play-refunds','*/5 * * * *','select private.queue_play_refunds()');
