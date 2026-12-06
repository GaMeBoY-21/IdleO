-- contract: the permission of the dashboard the control room replaced (no endpoint asks for it), the hosts' name index the likeness index of V88 replaced, and the session types we don't sell (nothing ever wrote one), safe since d42cd5e9
DELETE FROM identity.admin_role_permissions WHERE permission = 'dashboard.read';
DROP INDEX hosts.hosts_by_name_trigram;
ALTER TABLE sessions.sessions DROP CONSTRAINT sessions_type_check;
ALTER TABLE sessions.sessions ADD CONSTRAINT sessions_type_check CHECK (type = 'batch') NOT VALID;
ALTER TABLE sessions.sessions VALIDATE CONSTRAINT sessions_type_check;
