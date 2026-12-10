INSERT INTO province(id, code, name, source_id, verified_at)
VALUES ('00000000-0000-0000-0000-000000000801','HAR','Harare','00000000-0000-0000-0000-000000000001',now()),
       ('00000000-0000-0000-0000-000000000802','MAN','Manicaland','00000000-0000-0000-0000-000000000001',now());
INSERT INTO locality(id,province_id,name,source_id) VALUES
    ('00000000-0000-0000-0000-000000000811','00000000-0000-0000-0000-000000000801','Harare','00000000-0000-0000-0000-000000000001'),
    ('00000000-0000-0000-0000-000000000812','00000000-0000-0000-0000-000000000802','Mutare','00000000-0000-0000-0000-000000000001'),
    ('00000000-0000-0000-0000-000000000813','00000000-0000-0000-0000-000000000802','Outside pilot','00000000-0000-0000-0000-000000000001');
UPDATE facility SET locality_id='00000000-0000-0000-0000-000000000811' WHERE id='00000000-0000-0000-0000-000000000021';
UPDATE facility SET locality_id='00000000-0000-0000-0000-000000000812' WHERE id='00000000-0000-0000-0000-000000000022';
UPDATE facility SET locality_id='00000000-0000-0000-0000-000000000813' WHERE id='00000000-0000-0000-0000-000000000023';
UPDATE public_directory_release SET province_name='Harare',locality_name='Harare' WHERE offering_id='00000000-0000-0000-0000-000000000101';
UPDATE public_directory_release SET province_name='Manicaland',locality_name='Mutare' WHERE offering_id='00000000-0000-0000-0000-000000000102';
UPDATE public_directory_release SET province_name='Manicaland',locality_name='Outside pilot' WHERE offering_id='00000000-0000-0000-0000-000000000103';
UPDATE service_offering SET booking_mode='CONTACT_ONLY' WHERE id='00000000-0000-0000-0000-000000000102';
INSERT INTO operations_membership(subject,role) VALUES ('release-reviewer','OPERATOR'),('pilot-operator','OPERATOR');
INSERT INTO pilot_release_authority(subject,expires_at) VALUES ('release-reviewer',now()+interval '1 day');
INSERT INTO booking_account(id,subject,consent_version,consent_at)
VALUES ('00000000-0000-0000-0000-000000000821','pilot-patient','1.0',now()-interval '1 minute');
INSERT INTO notification_preference(account_id,channel,destination,opted_in_at)
VALUES ('00000000-0000-0000-0000-000000000821','EMAIL','pilot-test@example.test',now()-interval '1 minute');
INSERT INTO pilot_learning_reviewer(subject,role,expires_at) VALUES
    ('release-reviewer','PRODUCT',now()+interval '1 day'),('pilot-operator','BUSINESS',now()+interval '1 day');
