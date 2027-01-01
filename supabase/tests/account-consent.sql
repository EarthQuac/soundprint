-- Disposable database only. Simulate signed provider metadata in the Auth fixture.
begin;
do $$
declare
  handle uuid:=gen_random_uuid();
  link uuid:=gen_random_uuid();
  mail text:='teen@example.invalid';
  guardian text:='guardian@example.invalid';
  proof jsonb:=jsonb_build_object('terms',true,'privacy',true,'revision',private.policy_revision(),'ageGate',handle);
begin
  assert public.guardian_action('send',handle,mail,guardian,link)='waiting';
  assert public.guardian_action('send',handle,mail,guardian,gen_random_uuid())='limited';
  begin
    perform private.check_signup(proof,mail);
    raise exception 'pending account accepted';
  exception when insufficient_privilege then null; end;
  assert public.guardian_action('approve',link,'','',gen_random_uuid())='approved';
  assert public.guardian_action('approve',link,'','',gen_random_uuid())='expired';
  begin
    perform private.check_signup(proof,'wrong@example.invalid');
    raise exception 'wrong account accepted';
  exception when insufficient_privilege then null; end;
  perform private.check_signup(proof,mail);
  assert public.guardian_action('status',handle,'','',gen_random_uuid())='expired';
  handle:=gen_random_uuid();
  assert public.guardian_action('send',handle,mail,'another@example.invalid',link)='waiting';
  assert public.guardian_action('cancel',handle,'','',gen_random_uuid())='canceled';
  assert public.guardian_action('send',handle,mail,'another@example.invalid',link)='expired';
  assert public.guardian_action('approve',link,'','',gen_random_uuid())='expired';
end $$;
do $$
declare
  who uuid := gen_random_uuid();
  proof jsonb := jsonb_build_object('revision',private.policy_revision(),'privacy',true,'terms',true);
  bad jsonb;
  original timestamptz;
begin
  foreach bad in array array[null::jsonb,'null'::jsonb,'false'::jsonb,'42'::jsonb,
      '"invalid"'::jsonb,'[]'::jsonb,proof,proof-'privacy',proof-'terms',
      proof||'{"unexpected":true}',proof||'{"privacy":false}',proof||'{"terms":false}',proof||'{"revision":"old"}'] loop
    begin
      insert into auth.users(id,raw_app_meta_data,raw_user_meta_data)
        values(who,'{"provider":"email"}',jsonb_build_object('soundprint_consent',bad));
      raise exception 'invalid email proof accepted';
    exception when insufficient_privilege then null; end;
  end loop;
  insert into auth.users(id,raw_app_meta_data,raw_user_meta_data)
    values(who,'{"provider":"email"}',jsonb_build_object('soundprint_consent',proof||'{"ageGate":"adult"}'::jsonb));
  if not public.account_consent_current(who) then raise exception 'missing receipt'; end if;
  if exists (select from private.account_consent where account_id=who and adult_confirmed_at is not null)
    then raise exception 'unexpected age receipt'; end if;
  if exists (select from private.account_consent where account_id=who and transfer_consented_at is not null)
    then raise exception 'unexpected transfer receipt'; end if;
  perform private.validate_consent(jsonb_build_object('revision',private.policy_revision(),
    'agreement',true,'transfer',true,'adult',true));
  delete from private.account_consent where account_id=who;
  if public.account_consent_current(who) then raise exception 'legacy account bypass'; end if;
  perform public.accept_account_consent(who,proof);
  update private.account_consent set terms_agreed_at=now()-interval '1 day' where account_id=who
    returning terms_agreed_at into original;
  perform public.accept_account_consent(who,proof);
  if (select terms_agreed_at from private.account_consent where account_id=who) is distinct from original
    then raise exception 'overwritten receipt'; end if;
  delete from auth.users where id=who;
  if public.account_consent_current(who) then raise exception 'orphan receipt'; end if;
  if public.google_account_check('abc',null) then raise exception 'unexpected Google approval'; end if;
  begin
    perform public.google_signup_gate('abc','google@example.invalid','null'::jsonb);
    raise exception 'invalid Google proof accepted';
  exception when insufficient_privilege then null; end;
  perform public.google_signup_gate('abc','google@example.invalid',proof||'{"ageGate":"adult"}'::jsonb);
  insert into auth.users(id,raw_app_meta_data,raw_user_meta_data)
    values(who,'{"provider":"google"}','{"sub":"abc"}');
  if not public.account_consent_current(who) then raise exception 'missing Google receipt'; end if;
  begin
    insert into auth.users(id,raw_app_meta_data,raw_user_meta_data)
      values(gen_random_uuid(),'{"provider":"google"}','{"sub":"abc"}');
    raise exception 'reused approval';
  exception when raise_exception then
    if sqlerrm <> 'Google confirmations required' then raise; end if;
  end;
end $$;
rollback;

-- Other fixture suites insert ordinary, already-consenting email users.
alter table auth.users alter column raw_app_meta_data set default '{"provider":"email"}';
alter table auth.users alter column raw_user_meta_data set default
  jsonb_build_object('soundprint_consent', jsonb_build_object('revision',private.policy_revision(),
    'privacy',true,'terms',true,'ageGate','adult'));
