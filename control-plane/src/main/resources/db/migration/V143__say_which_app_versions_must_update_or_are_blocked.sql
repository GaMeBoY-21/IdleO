-- The Windows app's versions an admin has marked (ADR 0094). A version with no mark is judged by the releases: the newest
-- that reached every laptop is current, the two before it supported, and anything older must update. 'none' is a mark
-- taken off, kept for its version (If-Match) and for what was said.
CREATE TABLE hosts.agent_versions (
    release text PRIMARY KEY,
    mark text NOT NULL CHECK (mark IN ('must_update', 'blocked', 'none')),
    -- What the version's hosts are told, in plain words.
    host_message text,
    reason text NOT NULL,
    changed_by uuid,
    changed_at timestamptz NOT NULL,
    version bigint NOT NULL DEFAULT 1,
    CONSTRAINT agent_versions_told CHECK (mark = 'none' OR host_message IS NOT NULL)
);
CREATE TRIGGER agent_versions_version BEFORE UPDATE ON hosts.agent_versions
    FOR EACH ROW EXECUTE FUNCTION identity.bump_version();
GRANT SELECT, INSERT, UPDATE ON hosts.agent_versions TO idleo_application;

-- Marking a version: Operations and the Owner, with a factor and another admin's approval.
INSERT INTO identity.admin_role_permissions (role_id, permission) VALUES
    ('owner', 'versions.mark'), ('operations', 'versions.mark');
