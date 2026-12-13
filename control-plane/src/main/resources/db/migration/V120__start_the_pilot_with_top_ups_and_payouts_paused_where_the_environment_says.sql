-- How production's invite-only pilot starts (ADR 0070): on free credit, with nothing to pay and nobody paid yet, so top-ups
-- and payouts start paused. Neither can run again until its provider's keys are set, while India is open without them
-- (ResumeRequirement): hosts' earnings are recorded, and paid once payouts run. The setting is the migration Job's
-- IDLEO_PILOT (the chart's pilot), read by Flyway as a placeholder: false anywhere else, where this changes nothing. Like
-- every migration it runs once, when the database is made.
UPDATE flags.flags
SET paused = true,
    reason = 'The invite-only pilot runs on free credit: nothing is paid in or out yet.',
    changed_at = now()
WHERE key IN ('topups', 'payouts.send')
  AND '${pilot}' = 'true';
