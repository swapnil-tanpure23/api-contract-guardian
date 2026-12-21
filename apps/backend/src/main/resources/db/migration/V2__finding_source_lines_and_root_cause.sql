-- Source line numbers for evidence (spec §4.2) and root-cause grouping of findings that share
-- one underlying change (e.g. a removed property of a shared component used by several operations).
ALTER TABLE contract_finding
    ADD COLUMN base_line      INT,
    ADD COLUMN head_line      INT,
    ADD COLUMN root_cause_key TEXT;

-- Existing rows: each finding is its own root cause.
UPDATE contract_finding SET root_cause_key = fingerprint WHERE root_cause_key IS NULL;
ALTER TABLE contract_finding ALTER COLUMN root_cause_key SET NOT NULL;
