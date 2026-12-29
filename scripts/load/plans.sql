-- The plans of a load run's statements, the costliest first (scripts/load/run.sh writes them to plans.txt; ADR 0071):
-- each the way PostgreSQL would run it for any values (EXPLAIN (GENERIC_PLAN), from pg_stat_statements' own text, its
-- placeholders and all), without running it. report.py reads them for a hot statement that reads a whole table that grows
-- without end: an index lost, or never made. A statement pg_stat_statements kept only the start of can't be explained,
-- and says so.
-- One thing is put back first. The code writes a partial index's value into its statements (status = 'active'), and
-- PostgreSQL may keep that as $4; no plan for any value can use such an index, so the plan would read the whole table though
-- the statement as run doesn't.
\pset format unaligned
\pset tuples_only on
do $$
declare
  statement record;
  partial record;
  explained text;
  after_where int;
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
      regexp_replace(statement.query, '\s+', ' ', 'g')));
    -- Only after its WHERE: what a statement sets is no condition. A column with partial indexes of two values is left.
    explained := statement.query;
    after_where := nullif(regexp_instr(statement.query, '\mwhere\M', 1, 1, 0, 'i'), 0);
    for partial in
      select c.relname, m[1] as name, min(m[2]) as value
      from pg_index i join pg_class c on c.oid = i.indrelid,
        regexp_match(pg_get_expr(i.indpred, i.indrelid), '^\((\w+) = ''([^'']*)''::text\)$') m
      group by c.relname, m[1] having count(distinct m[2]) = 1
    loop
      continue when after_where is null or statement.query !~* format('\m%s\M', partial.relname);
      explained := left(explained, after_where - 1) || regexp_replace(substr(explained, after_where),
        format('((?:\m\w+\.)?\m%s)\s*=\s*(\$\d+)', partial.name),
        format('(\1 = %L and (\2::text is null or true))', partial.value), 'gi');
    end loop;
    begin
      for line in execute 'explain (generic_plan) ' || explained loop
        insert into plans (n, line) values (statement.n, line);
      end loop;
    exception when others then
      insert into plans (n, line) values (statement.n, 'not explained: ' || sqlerrm);
    end;
  end loop;
end
$$;
select line from plans order by id;
