-- A lost attempt's minutes are given back from its newest checkpoint, or its first RUNNING (ADR 0017). Minutes are numbered
-- from the attempt's index base, set when its host accepted, but counted from its first RUNNING, so a later attempt's
-- minute_at runs ahead of the clock by the time it took to start (pulling the image, fetching the inputs): compared with
-- waived_from, its first minutes were missed. waived_from_minute is the first index given back, worked out from the
-- attempt's own RUNNING. Empty on waivers from before it, which keep the old comparison.
ALTER TABLE metering.waivers ADD COLUMN waived_from_minute integer;
