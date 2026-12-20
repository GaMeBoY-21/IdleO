-- How many other WSL distributions a laptop has beside ours, from its self-test (ADR 0081): they share one Linux kernel with the
-- jobs it runs, so its machine page says so. Never which. Null until an agent that counts them has run one.
ALTER TABLE hosts.self_tests ADD COLUMN other_linux_apps integer;
