-- The kind of browser and system a security event came from, as a hash with every version number left out: the full
-- browser hash beside it (device) changes with each browser update, so it can't say whether a device is new.
ALTER TABLE identity.security_events ADD COLUMN device_family text;
CREATE INDEX security_events_by_device_family ON identity.security_events (user_id, device_family)
    WHERE device_family IS NOT NULL;
