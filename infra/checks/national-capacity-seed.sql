\set ON_ERROR_STOP on
\if :{?practitioners}
\else
  \set practitioners 1000
\endif
\if :{?facilities}
\else
  \set facilities 250
\endif
\if :{?accounts}
\else
  \set accounts 2500
\endif
\if :{?appointments}
\else
  \set appointments 10000
\endif
\if :{?notifications}
\else
  \set notifications 500
\endif

BEGIN;
DO $$
BEGIN
    IF current_database()<>'zimedis_capacity' OR EXISTS(SELECT 1 FROM data_source) THEN
        RAISE EXCEPTION 'Use a freshly migrated synthetic database named zimedis_capacity';
    END IF;
END
$$;
CREATE TEMP TABLE seed_counts AS SELECT :'practitioners'::integer AS practitioners,:'facilities'::integer AS facilities,
    :'accounts'::integer AS accounts,:'appointments'::integer AS appointments,:'notifications'::integer AS notifications;
ALTER TABLE seed_counts ADD CHECK(practitioners BETWEEN 1 AND 100000 AND facilities BETWEEN 10 AND 25000
    AND accounts BETWEEN 1 AND 250000 AND appointments BETWEEN 1 AND 1000000 AND notifications BETWEEN 1 AND appointments
    AND notifications<=50000);

INSERT INTO data_source(id,name,owner,licence_reference,permitted_purpose,approval_evidence,approved_at)
VALUES(md5('capacity-source')::uuid,'Synthetic capacity fixture','Local test','SYNTHETIC','Load test only','Fixture only',now());
CREATE TEMP TABLE seed_geo AS SELECT code,name,row_number() OVER(ORDER BY code) AS n,
    md5('province-'||code)::uuid AS province,md5('district-'||code)::uuid AS district,md5('locality-'||code)::uuid AS locality
FROM national_province_rollout;
INSERT INTO province(id,code,name,source_id,verified_at)
SELECT province,'SIM-'||code,name,md5('capacity-source')::uuid,now() FROM seed_geo;
INSERT INTO district(id,province_id,code,name,district_type,source_id)
SELECT district,province,'SIM-'||code,'Synthetic District '||code,'ADMINISTRATIVE',md5('capacity-source')::uuid FROM seed_geo;
INSERT INTO locality(id,province_id,name,location,source_id)
SELECT locality,province,'Synthetic Centre '||code,ST_SetSRID(ST_MakePoint(28+n/10.0,-17-n/10.0),4326)::geography,
    md5('capacity-source')::uuid FROM seed_geo;
INSERT INTO locality_district(locality_id,district_id) SELECT locality,district FROM seed_geo;
INSERT INTO catalogue_version(id,version,source_id,status,approved_at)
VALUES(md5('capacity-catalogue')::uuid,'synthetic-capacity',md5('capacity-source')::uuid,'APPROVED',now());
INSERT INTO catalogue_term(id,version_id,kind,code,name)
VALUES(md5('capacity-service')::uuid,md5('capacity-catalogue')::uuid,'SERVICE','SYNTH','Consultation');

CREATE TEMP TABLE seed_facility AS
SELECT i AS n,md5('facility-'||i)::uuid AS id,md5('tenant-'||i)::uuid AS tenant,g.locality,g.province,
    md5('offering-'||i)::uuid AS offering,g.name AS province_name,'Synthetic Centre '||g.code AS locality_name
FROM generate_series(1,(SELECT facilities FROM seed_counts)) i JOIN seed_geo g ON g.n=1+(i-1)%10;
INSERT INTO facility(id,tenant_id,name,facility_type,ownership,locality_id,status,source_id,verified_at)
SELECT id,tenant,'Synthetic Clinic '||n,'CLINIC','PRIVATE',locality,'ACTIVE',md5('capacity-source')::uuid,now() FROM seed_facility;
INSERT INTO booking_policy(facility_id,version,terms)
SELECT id,1,'Synthetic test booking terms' FROM seed_facility;
INSERT INTO practitioner(id,display_name,status,source_id,verified_at)
SELECT md5('practitioner-'||i)::uuid,'Synthetic Practitioner '||i,'ACTIVE',md5('capacity-source')::uuid,now()
FROM generate_series(1,(SELECT practitioners FROM seed_counts)) i;
INSERT INTO practitioner_role(id,practitioner_id,facility_id,valid_from)
SELECT md5('role-'||i)::uuid,md5('practitioner-'||i)::uuid,md5('facility-'||(1+(i-1)%c.facilities))::uuid,current_date-1
FROM seed_counts c CROSS JOIN LATERAL generate_series(1,c.practitioners) i;
INSERT INTO service_offering(id,service_id,facility_id,booking_mode,active)
SELECT offering,md5('capacity-service')::uuid,id,'REQUEST',true FROM seed_facility;
INSERT INTO service_offering(id,service_id,practitioner_role_id,booking_mode,active)
SELECT md5('role-offering-'||r.id)::uuid,md5('capacity-service')::uuid,r.id,'CONTACT_ONLY',true FROM practitioner_role r;
INSERT INTO public_directory_release(offering_id,source_id,reviewed_by,published_at,facility_name,service_name,
    province_name,locality_name,ownership,registration_checked_at,practitioner_name,location)
SELECT o.id,md5('capacity-source')::uuid,'synthetic-capacity-fixture',now(),'Synthetic Clinic '||f.n,'Consultation',
    f.province_name,f.locality_name,'PRIVATE',now(),p.display_name,l.location
FROM service_offering o LEFT JOIN practitioner_role r ON r.id=o.practitioner_role_id LEFT JOIN practitioner p ON p.id=r.practitioner_id
JOIN seed_facility f ON f.id=coalesce(o.facility_id,r.facility_id) JOIN locality l ON l.id=f.locality;
INSERT INTO directory_verification(id,facility_id,dimension,decision,evidence_reference,reviewer,decided_at)
SELECT gen_random_uuid(),id,'REGISTRATION','APPROVED','Synthetic fixture','synthetic-capacity-fixture',now() FROM facility;
INSERT INTO directory_verification(id,practitioner_id,dimension,decision,evidence_reference,reviewer,decided_at)
SELECT gen_random_uuid(),id,'REGISTRATION','APPROVED','Synthetic fixture','synthetic-capacity-fixture',now() FROM practitioner;
ANALYZE;

-- These synthetic release inputs exercise the enforced directory view. They are never acceptance evidence.
INSERT INTO pilot_learning_decision(id,outcome,period_start,period_end,evidence,metrics,proposed_by,decided_at)
VALUES(md5('synthetic-scale')::uuid,'SCALE',current_date-7,current_date,'Synthetic fixture','{}','synthetic-capacity-fixture',now());
INSERT INTO pilot_learning_signoff(decision_id,role,subject,evidence)
VALUES(md5('synthetic-scale')::uuid,'PRODUCT','synthetic-product','Synthetic fixture'),
    (md5('synthetic-scale')::uuid,'BUSINESS','synthetic-business','Synthetic fixture');
UPDATE pilot_release SET phase='OPEN',booking_enabled=true,first_opened_at=now();
UPDATE pilot_readiness_check SET passed=true,evidence='Synthetic fixture',reviewed_by='synthetic-capacity-fixture',reviewed_at=now();
INSERT INTO national_capacity_evidence VALUES(md5('synthetic-capacity')::uuid,'synthetic-fixture',now(),1800,2000,250,2000,0,
    100000,25000,250000,1000000,50000,43200,0,'Fixture only','synthetic-capacity-fixture');
INSERT INTO national_recovery_evidence VALUES(md5('synthetic-recovery')::uuid,'synthetic-fixture',now(),0,1,true,true,
    'Fixture only','synthetic-capacity-fixture');
UPDATE national_province_rollout r SET province_id=g.province,state='OPEN',minimum_listings=1,minimum_districts=1,
    verification_owner='Synthetic fixture',support_owner='Synthetic fixture',readiness_reference='Synthetic fixture',
    partner_reference='Synthetic fixture',capacity_id=md5('synthetic-capacity')::uuid,recovery_id=md5('synthetic-recovery')::uuid
FROM seed_geo g WHERE g.code=r.code;
INSERT INTO pilot_facility_approval(facility_id,tenant_id,locality_id,province_id,evidence,approved_by)
SELECT id,tenant,locality,province,'Synthetic fixture','synthetic-capacity-fixture' FROM seed_facility;
INSERT INTO pilot_offering_approval(offering_id,facility_id,snapshot_revision,booking_mode,service_id,practitioner_id,evidence,approved_by)
SELECT d.offering_id,d.facility_id,r.pilot_revision,d.booking_mode,d.service_id,d.practitioner_id,
    'Synthetic fixture','synthetic-capacity-fixture'
FROM public_discovery_offering d JOIN public_directory_release r ON r.offering_id=d.offering_id;
ANALYZE pilot_facility_approval;
ANALYZE pilot_offering_approval;
SELECT national_refresh_coverage(NULL);

INSERT INTO booking_account(id,subject,consent_version,consent_at)
SELECT md5('account-'||i)::uuid,'synthetic-account-'||i,'1.0',now() FROM generate_series(1,(SELECT accounts FROM seed_counts)) i;
INSERT INTO appointment(id,patient_id,requester_id,offering_id,facility_id,tenant_id,facility_name,service_name,policy_version,
    status,preferred_start,expires_at,created_at)
SELECT md5('appointment-'||i)::uuid,md5('account-'||(1+(i-1)%c.accounts))::uuid,md5('account-'||(1+(i-1)%c.accounts))::uuid,
    f.offering,f.id,f.tenant,'Synthetic Clinic '||f.n,'Consultation',1,
    CASE WHEN i%10=0 THEN 'PENDING' WHEN i%10=1 THEN 'CONFIRMED' ELSE 'COMPLETED' END,
    now()+interval '1 day',now()+interval '2 days',now()-make_interval(days=>i%365)
FROM seed_counts c CROSS JOIN LATERAL generate_series(1,c.appointments) i JOIN seed_facility f ON f.n=1+(i-1)%c.facilities;
INSERT INTO outbox_event(id,event_type,aggregate_id,payload,processed_at)
SELECT md5('outbox-'||i)::uuid,'APPOINTMENT_NOTIFICATION',md5('appointment-'||i)::uuid,'{"action":"REQUESTED"}',now()
FROM generate_series(1,(SELECT notifications FROM seed_counts)) i;
INSERT INTO notification_delivery(id,outbox_id,appointment_id,account_id,channel,template,dedupe_key,status,due_at)
SELECT md5('delivery-'||i)::uuid,e.id,a.id,a.patient_id,'EMAIL','REQUESTED','synthetic-notice-'||i,'QUEUED',now()
FROM generate_series(1,(SELECT notifications FROM seed_counts)) i JOIN outbox_event e ON e.id=md5('outbox-'||i)::uuid
JOIN appointment a ON a.id=e.aggregate_id;

ANALYZE;
SELECT (SELECT count(*) FROM practitioner) AS practitioners,(SELECT count(*) FROM facility) AS facilities,
    (SELECT count(*) FROM booking_account) AS accounts,(SELECT count(*) FROM appointment) AS appointments,
    (SELECT count(*) FROM notification_delivery) AS notifications,(SELECT count(*) FROM pilot_public_offering) AS public_offerings;
SELECT offering FROM seed_facility ORDER BY n LIMIT 2;
COMMIT;
