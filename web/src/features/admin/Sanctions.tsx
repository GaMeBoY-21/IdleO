import { useInfiniteQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import type { components } from "@/api/schema.gen";
import { StatusChip } from "@/components/ui/StatusChip";
import { RelativeTime } from "@/components/ui/Time";
import { ActionSheet } from "./ActionSheet";
import { ADMIN, adminApi, adminData } from "./api";
import { ListBar } from "./Lists";
import { useListParam, useListView } from "./listView";
import { ActionButton } from "./permissions";
import { AdminPage, Cell, Empty, Id, PagedView, Row, Section, SmallSelect, Table, countOf } from "./ui";

type Match = components["schemas"]["AdminSanctionsMatch"];

/**
 * People whose name is on a sanctions list (ADR 0066): OFAC's, the UN's or the EU's. Their payouts and new laptops wait until
 * someone says it's another person with the name, or that it's them. Nobody is suspended here.
 */
export function Sanctions() {
  const client = useQueryClient();
  const [state, setState] = useListParam("state", "open");
  const view = useListView();
  const [deciding, setDeciding] = useState<{ match: Match; clear: boolean } | null>(null);
  const matches = useInfiniteQuery({
    queryKey: [ADMIN, "sanctions-matches", state, view],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/sanctions-matches", {
          params: { query: { state, ...view, ...(pageParam ? { cursor: pageParam } : {}) } },
        }),
      ),
    initialPageParam: "",
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  return (
    <AdminPage title="Sanctions" count={countOf(matches, (page) => page.matches)}>
      <Section title="Names on a sanctions list">
        <div className="list-head">
          <div className="flex">
            <SmallSelect
              label="Show"
              value={state}
              onChange={setState}
              options={[
                ["open", "To decide"],
                ["cleared", "Someone else"],
                ["confirmed", "Confirmed"],
              ]}
            />
          </div>
          <ListBar list="sanctions-matches" filters={{ state: "state" }} />
        </div>
        <PagedView
          query={matches}
          what="the matches"
          items={(page) => page.matches}
          empty={
            <Empty title="Nobody to check">Payees checked daily against the OFAC, UN and EU lists.</Empty>
          }
        >
          {(rows) => (
            <Table
              caption="Sanctions matches"
              list="sanctions-matches"
              sorts={{ Found: "foundAt" }}
              columns={["Found", "Account", "List", "Listed as", "State", ""]}
            >
              {rows.map((match) => (
                <Row key={match.id}>
                  <Cell>
                    <RelativeTime value={match.foundAt} />
                  </Cell>
                  <Cell>
                    <Id value={match.userId} page="user" />
                  </Cell>
                  <Cell>
                    {match.list}
                    <span className="block text-caption text-ink-subtle">{match.entryRef}</span>
                  </Cell>
                  <Cell>{match.listedName}</Cell>
                  <Cell>
                    <StatusChip size="sm" domain="sanctions" state={match.state} />
                    {match.reason && (
                      <span className="block text-caption text-ink-subtle">
                        {match.decidedBy}: {match.reason}
                      </span>
                    )}
                  </Cell>
                  <Cell>
                    <div className="flex gap-2">
                      {match.state !== "cleared" && (
                        <ActionButton
                          data-testid="someone-else"
                          permission="sanctions.decide"
                          variant="quiet"
                          onClick={() => setDeciding({ match, clear: true })}
                        >
                          Someone else<span className="sr-only"> {match.id}</span>
                        </ActionButton>
                      )}
                      {match.state !== "confirmed" && (
                        <ActionButton
                          data-testid="its-them"
                          permission="sanctions.decide"
                          variant="quiet"
                          onClick={() => setDeciding({ match, clear: false })}
                        >
                          It&apos;s them<span className="sr-only"> {match.id}</span>
                        </ActionButton>
                      )}
                    </div>
                  </Cell>
                </Row>
              ))}
            </Table>
          )}
        </PagedView>
      </Section>
      <ActionSheet
        open={deciding !== null}
        onOpenChange={(open) => !open && setDeciding(null)}
        record={deciding?.match}
        destructive={deciding?.clear === false}
        title={deciding?.clear ? "Is it someone else with this name?" : "Is it the person on the list?"}
        change={
          deciding?.clear
            ? "Their payouts go on, and this entry isn't raised for them again. Say how you know: a birth date, a place."
            : "Their payouts stay held. Nothing else changes: take legal advice before you do more."
        }
        confirm={deciding?.clear ? "It's someone else" : "It's them"}
        onConfirm={async (reason) => {
          const request = { params: { path: { id: deciding!.match.id } }, body: { reason } };
          await (deciding!.clear
            ? adminData(adminApi.POST("/admin/v1/sanctions-matches/{id}/clear", request))
            : adminData(adminApi.POST("/admin/v1/sanctions-matches/{id}/confirm", request)));
          await client.invalidateQueries({ queryKey: [ADMIN] });
        }}
      />
    </AdminPage>
  );
}
