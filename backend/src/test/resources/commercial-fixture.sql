UPDATE facility SET tenant_id='00000000-0000-0000-0000-000000000098'
    WHERE id='00000000-0000-0000-0000-000000000022';
INSERT INTO pilot_facility_approval(facility_id,tenant_id,locality_id,province_id,evidence,approved_by)
SELECT id,tenant_id,locality_id,province_id,'test facility approval','release-reviewer' FROM pilot_eligible_facility;
INSERT INTO pilot_offering_approval(offering_id,facility_id,snapshot_revision,booking_mode,service_id,practitioner_id,evidence,approved_by)
SELECT d.offering_id,d.facility_id,r.pilot_revision,d.booking_mode,d.service_id,d.practitioner_id,'test offering approval','release-reviewer'
FROM public_discovery_offering d JOIN public_directory_release r ON r.offering_id=d.offering_id
JOIN pilot_facility_approval f ON f.facility_id=d.facility_id;
INSERT INTO commercial_finance_member(subject,expires_at) VALUES ('pilot-operator',now()+interval '1 day');
INSERT INTO operations_plan(code,name) VALUES ('BASIC','Basic'),('PRO','Professional');
INSERT INTO booking_account(id,subject,consent_version,consent_at)
VALUES ('00000000-0000-0000-0000-000000000822','other-patient','1.0',now()-interval '1 minute'),
       ('00000000-0000-0000-0000-000000000823','third-patient','1.0',now()-interval '1 minute');
INSERT INTO appointment(id,patient_id,requester_id,offering_id,facility_id,tenant_id,facility_name,service_name,
    policy_version,status,preferred_start,expires_at)
SELECT ('00000000-0000-0000-0000-00000000083' || i)::uuid,
    patient,patient,
    '00000000-0000-0000-0000-000000000101','00000000-0000-0000-0000-000000000021','00000000-0000-0000-0000-000000000099',
    'Example Clinic','Consultation',1,CASE WHEN i=1 THEN 'CONFIRMED' ELSE 'COMPLETED' END,now()+interval '2 days',now()+interval '1 day'
FROM generate_series(1,5) AS i
CROSS JOIN LATERAL (SELECT ('00000000-0000-0000-0000-00000000082' || greatest(1,i-2))::uuid AS patient) AS subject;
