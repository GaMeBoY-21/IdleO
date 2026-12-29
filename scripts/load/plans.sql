-- The plans of a load run's statements, the costliest first (scripts/load/run.sh writes them to plans.txt; ADR 0071):
-- each the way PostgreSQL would run it for any values (EXPLAIN (GENERIC_PLAN), from pg_stat_statements' own text, its
-- placeholders and all), without running it. report.py reads them for a hot statement that reads a whole table that grows
-- without end: an index lost, or never made. A statement pg_stat_statements kept only the start of can't be explained,
-- and says so.
\pset format unaligned
\pset tuples_only on
do $$
declare
  statement record;
  line text;
begin
  create temporary table plans (id serial, n int, line text);
  for statement in
    select row_number() over (order by total_exec_time desc) as n, calls, mean_exec_time, total_exec_time, query
    from pg_stat_statements
    where dbid = (select oid from pg_database where datname = current_database())
      and query ~* '^\s*(with|select|insert|update|delete)\M'
      and query !~* 'pg_stat_statements|pg_catalog|information_schema'
    order by total_exec_time desc
    -- All of them, in effect: report.py asks of a statement the baseline ran, however little it cost there.
    limit 1000
  loop
    insert into plans (n, line) values (statement.n, format('### calls=%s mean_ms=%s total_s=%s | %s', statement.calls,
      round(statement.mean_exec_time::numeric, 2), round(statement.total_exec_time::numeric / 1000, 1),
      left(regexp_replace(statement.query, '\s+', ' ', 'g'), 300)));
    begin
      for line in execute 'explain (generic_plan) ' || statement.query loop
        insert into plans (n, line) values (statement.n, line);
      end loop;
    exception when others then
      insert into plans (n, line) values (statement.n, 'not explained: ' || sqlerrm);
    end;
  end loop;
end
$$;
select line from plans order by id;
