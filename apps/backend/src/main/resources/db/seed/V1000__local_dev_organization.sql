-- LOCAL DEVELOPMENT SEED ONLY. Loaded only when the 'local' profile adds classpath:db/seed.
INSERT INTO organization (id, name)
VALUES ('00000000-0000-0000-0000-000000000001', 'Local Dev Organization')
ON CONFLICT (id) DO NOTHING;
