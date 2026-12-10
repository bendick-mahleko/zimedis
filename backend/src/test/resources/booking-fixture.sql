INSERT INTO booking_provider_membership(subject, tenant_id, role) VALUES
    ('receptionist', '00000000-0000-0000-0000-000000000099', 'RECEPTIONIST'),
    ('foreign-provider', '00000000-0000-0000-0000-000000000098', 'PROVIDER');

INSERT INTO booking_policy(facility_id, version, terms)
SELECT id, 1, 'Synthetic provider appointment policy' FROM facility;

UPDATE service_offering SET booking_mode = 'LIVE' WHERE id = '00000000-0000-0000-0000-000000000102';
UPDATE service_offering SET booking_mode = 'CONTACT_ONLY' WHERE id = '00000000-0000-0000-0000-000000000103';

INSERT INTO booking_slot(id, offering_id, starts_at, ends_at, capacity)
VALUES ('00000000-0000-0000-0000-000000000501', '00000000-0000-0000-0000-000000000102',
        now() + interval '4 days', now() + interval '4 days 30 minutes', 1),
       ('00000000-0000-0000-0000-000000000502', '00000000-0000-0000-0000-000000000102',
        now() + interval '5 days', now() + interval '5 days 30 minutes', 1);
