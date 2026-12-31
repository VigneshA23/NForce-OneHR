-- ONEHR-1188: people who have already exited are made inactive, and their open sessions end.
UPDATE users SET is_active = FALSE, token_version = token_version + 1, token_version_reason = 'EXITED'
WHERE is_active AND id IN (SELECT user_id FROM employees WHERE exited_at IS NOT NULL);
