INSERT INTO data_source (id, name, owner, licence_reference, permitted_purpose, approval_evidence, approved_at)
VALUES ('00000000-0000-0000-0000-000000000001', 'Synthetic source', 'Integration tests', 'Synthetic',
        'Test only', 'PRIVATE-REVIEW-EVIDENCE', now()),
       ('00000000-0000-0000-0000-000000000002', 'Draft source', 'Integration tests', NULL, NULL, NULL, NULL);

INSERT INTO catalogue_version VALUES (
    '00000000-0000-0000-0000-000000000010', 'test-1', '00000000-0000-0000-0000-000000000001', 'APPROVED', now());

INSERT INTO catalogue_term (id, version_id, kind, code, name) VALUES
    ('00000000-0000-0000-0000-000000000011', '00000000-0000-0000-0000-000000000010', 'SERVICE', 'CONSULT', 'Consultation'),
    ('00000000-0000-0000-0000-000000000012', '00000000-0000-0000-0000-000000000010', 'SERVICE', 'CHECK', 'Check-up');

INSERT INTO facility (id, tenant_id, name, facility_type, ownership, status, source_id)
SELECT ('00000000-0000-0000-0000-00000000002' || i)::uuid, '00000000-0000-0000-0000-000000000099',
       'Private facility name ' || i, 'CLINIC', 'PRIVATE', 'ACTIVE', '00000000-0000-0000-0000-000000000001'
FROM generate_series(1, 5) AS i;

INSERT INTO service_offering (id, service_id, facility_id, booking_mode, active)
SELECT ('00000000-0000-0000-0000-00000000010' || i)::uuid,
       (CASE WHEN i = 3 THEN '00000000-0000-0000-0000-000000000012' ELSE '00000000-0000-0000-0000-000000000011' END)::uuid,
       ('00000000-0000-0000-0000-00000000002' || i)::uuid, 'REQUEST', true
FROM generate_series(1, 5) AS i;

INSERT INTO public_directory_release (
    offering_id, source_id, reviewed_by, published_at, facility_name, service_name, specialties, province_name,
    districts, locality_name, ownership, aliases, accessibility, registration_checked_at, location)
SELECT ('00000000-0000-0000-0000-00000000010' || i)::uuid,
       ('00000000-0000-0000-0000-00000000000' || CASE WHEN i = 4 THEN 2 ELSE 1 END)::uuid,
       'PRIVATE-REVIEW-EVIDENCE', now(), 'Example Clinic ' || i,
       CASE WHEN i = 3 THEN 'Check-up' ELSE 'Consultation' END, ARRAY['Primary care'], 'Test Province',
       ARRAY['Test District'], 'Test Locality', 'PRIVATE', ARRAY['River Walk'],
       CASE WHEN i = 1 THEN ARRAY['Step-free entry'] ELSE ARRAY[]::text[] END,
       CASE WHEN i = 2 THEN now() - interval '60 days' ELSE now() END,
       ST_SetSRID(ST_MakePoint(31.1, -17.8), 4326)::geography
FROM generate_series(1, 4) AS i;

INSERT INTO service_price (id, offering_id, amount, currency, fee_type, price_kind, valid_from, source_id, verified_at)
SELECT ('00000000-0000-0000-0000-00000000020' || i)::uuid,
       ('00000000-0000-0000-0000-00000000010' || i)::uuid, 10 * i, 'USD', 'INITIAL', 'FIXED',
       current_date - 1, '00000000-0000-0000-0000-000000000001', now()
FROM generate_series(1, 2) AS i;
INSERT INTO public_directory_price SELECT id FROM service_price;

INSERT INTO aid_society VALUES ('00000000-0000-0000-0000-000000000301', 'Example Society');
INSERT INTO aid_plan VALUES ('00000000-0000-0000-0000-000000000302', '00000000-0000-0000-0000-000000000301', 'EX', 'Example Plan');
INSERT INTO aid_acceptance (id, plan_id, offering_id, acceptance, source_id, verified_at)
SELECT ('00000000-0000-0000-0000-00000000031' || i)::uuid,
       '00000000-0000-0000-0000-000000000302', ('00000000-0000-0000-0000-00000000010' || i)::uuid,
       CASE WHEN i = 1 THEN 'FULL' ELSE 'UNKNOWN' END, '00000000-0000-0000-0000-000000000001', now()
FROM generate_series(1, 2) AS i;
INSERT INTO public_directory_aid SELECT id FROM aid_acceptance;

INSERT INTO public_comparison_price_bound VALUES ('1.0', '00000000-0000-0000-0000-000000000011', 'USD', 'INITIAL', 100);
