-- Run only against the disposable postgres-ci database. The fixtures roll back.
begin;
do $$
declare
  a uuid := gen_random_uuid();
  b uuid := gen_random_uuid();
  s uuid := gen_random_uuid();
  t uuid := gen_random_uuid();
  x uuid;
  y uuid;
  h text := repeat('a',64);
begin
  assert not has_function_privilege('authenticated','public.soundprint_play_receipt(uuid,text,boolean)','execute');
  assert not has_function_privilege('anon','public.soundprint_play_account(uuid,uuid)','execute');
  insert into auth.users(id) values(a),(b);
  insert into auth.sessions(id,user_id) values(s,a),(t,b);
  begin
    perform public.soundprint_play_account(b,s);
    raise exception 'wrong session accepted';
  exception when insufficient_privilege then null;
  end;
  x := public.soundprint_play_account(a,s);
  y := public.soundprint_play_account(b,t);
  assert x <> y and x = public.soundprint_play_account(a,s);
  assert public.soundprint_play_receipt(x,h,false) = 'recorded';
  assert public.soundprint_play_receipt(x,h,false) = 'recorded';
  assert public.soundprint_play_receipt(y,h,false) = 'wrong_account';
  assert (select count(*) from private.pro_entitlements where user_id=a) = 1;
  insert into private.pro_entitlements(user_id,source) values(a,'founder');
  assert not has_function_privilege('authenticated','public.reconcile_play_refunds(text[])','execute');
  assert not has_function_privilege('anon','public.claim_play_refund_run(uuid)','execute');
  insert into private.play_refund_run(challenge,expires_at) values(s,now()+interval '1 minute');
  assert not public.claim_play_refund_run(t);
  assert public.claim_play_refund_run(s);
  assert not public.claim_play_refund_run(s);
  insert into private.play_refund_run(challenge,expires_at) values(s,now()-interval '1 minute');
  assert not public.claim_play_refund_run(s);
  perform public.remember_play_order(h,'GPA.11111111111');
  perform public.remember_play_order(h,'GPA.22222222222');
  assert (select order_ref from public.next_play_order_checks() where order_ref='GPA.11111111111')='GPA.11111111111';
  assert not exists(select from public.next_play_order_checks());
  assert public.reconcile_play_refunds(array[repeat('d',64)])=0;
  assert public.reconcile_play_refunds(array[h,h])=1;
  assert public.reconcile_play_refunds(array[h])=0;
  assert (select voided from private.play_receipts where token_hash=h);
  assert (select revoked_at is not null from private.pro_entitlements where user_id=a and source='lifetime');
  assert public.soundprint_play_receipt(x,h,true) = 'voided';
  assert public.soundprint_play_receipt(x,h,false) = 'voided';
  assert (select source from private.pro_entitlements where user_id=a and revoked_at is null) = 'founder';
  assert public.soundprint_play_receipt(y,repeat('b',64),true) = 'voided';
  assert public.soundprint_play_receipt(y,repeat('b',64),false) = 'voided';
  assert not exists(select from private.pro_entitlements where user_id=b);
  delete from auth.users where id in (a,b);
  assert not exists(select from private.play_receipts where user_id in (a,b));
end;
$$;
rollback;
