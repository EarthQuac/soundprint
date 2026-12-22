insert into auth.users (id,email,email_confirmed_at) values
  ('10000000-0000-4000-8000-000000000001','one@example.invalid',now()),
  ('10000000-0000-4000-8000-000000000002','two@example.invalid',now());
insert into auth.sessions(id,user_id) values
  ('20000000-0000-4000-8000-000000000001','10000000-0000-4000-8000-000000000001'),
  ('20000000-0000-4000-8000-000000000002','10000000-0000-4000-8000-000000000001'),
  ('20000000-0000-4000-8000-000000000003','10000000-0000-4000-8000-000000000002');
insert into public.listening_history(id,user_id,track_id,event_type,"timestamp")
select gen_random_uuid(), '10000000-0000-4000-8000-000000000001', 'legacy-' || n, 'PLAY', n
from generate_series(1, 1003) n;
insert into public.listening_history(id,user_id,track_id,event_type,"timestamp")
values(gen_random_uuid(),'10000000-0000-4000-8000-000000000002','legacy-2','PLAY',1);
insert into public.routine_observations(user_id,day,mood_id,hour,start_minute,sessions)
values('10000000-0000-4000-8000-000000000001',1,'focus',12,740,2),
      ('10000000-0000-4000-8000-000000000002',1,'focus',12,750,1);
