-- A host's status message replaces every one before it, where each used to stay for 30 days: one a minute from every running
-- session (ADR 0065). The same for the others of which only the latest matters.
DELETE FROM agentgateway.agent_commands
WHERE type IN ('host_status', 'update_agent', 'update_blocklist') AND status IN ('acked', 'expired', 'withdrawn');

-- A host's commands of one type, for that.
CREATE INDEX agent_commands_by_host ON agentgateway.agent_commands (host_id, type);
