ALTER TABLE users
    ADD COLUMN first_name VARCHAR(100),
    ADD COLUMN last_name VARCHAR(100),
    ADD COLUMN faculty VARCHAR(100),
    ADD COLUMN specialization VARCHAR(100),
    ADD COLUMN academic_year VARCHAR(100),
    ADD COLUMN dorm VARCHAR(100),
    ADD COLUMN photo TEXT;

-- Older registrations stored only the combined name. Preserve it and split at
-- the first space as a starting point for the editable profile.
UPDATE users
SET first_name = split_part(name, ' ', 1),
    last_name = CASE WHEN strpos(name, ' ') > 0 THEN substring(name FROM strpos(name, ' ') + 1) ELSE '' END
WHERE role = 'STUDENT';
