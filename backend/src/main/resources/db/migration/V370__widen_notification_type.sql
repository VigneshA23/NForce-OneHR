-- NForce OneHR - Flyway Migration V370
-- notifications.type was VARCHAR(30), but several types are longer (ATTENDANCE_PENALTY_DISPUTE_RAISED is 33,
-- _FORWARDED 36, _UPHELD 33). Sending one failed with "value too long", which rolled the whole action back and
-- showed "An unexpected error occurred" (raising a penalty dispute).
ALTER TABLE notifications ALTER COLUMN type TYPE VARCHAR(80);
