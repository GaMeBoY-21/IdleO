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

type Check = components["schemas"]["AdminNumberCheck"];

/**
 * Accounts a recycled phone number may have reached (ADR 0068): a phone sign-in after months unused, with no email to check
 * with. Support finds out whether the person on the phone is the owner, then clears the check or refuses the number.
 */
export function NumberChecks() {
  const client = useQueryClient();
  const [state, setState] = useListParam("state", "support");
  const view = useListView();
  const [deciding, setDeciding] = useState<{ check: Check; clear: boolean } | null>(null);
  const checks = useInfiniteQuery({
    queryKey: [ADMIN, "number-checks", state, view],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/number-checks", {
          params: { query: { state, ...view, ...(pageParam ? { cursor: pageParam } : {}) } },
        }),
      ),
    initialPageParam: "",
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  return (
    <AdminPage title="Number checks" count={countOf(checks, (page) => page.checks)}>
      <Section title="Accounts an old phone number signed in to">
        <div className="list-head">
          <div className="flex">
            <SmallSelect
              label="Show"
              value={state}
              onChange={setState}
              options={[
                ["support", "To check"],
                ["refused", "Refused"],
                ["email", "Waiting for their email"],
              ]}
            />
          </div>
          <ListBar list="number-checks" filters={{ state: "state" }} />
        </div>
        <PagedView
          query={checks}
          what="the number checks"
          items={(page) => page.checks}
          empty={
            <Empty title="Nobody to check">
              A phone sign-in to an account unused for 90 days, with no email to ask, is listed here.
            </Empty>
          }
        >
          {(rows) => (
            <Table
              caption="Number checks"
              list="number-checks"
              sorts={{ Since: "since" }}
              columns={["Since", "Account", "Number", "State", ""]}
            >
              {rows.map((check) => (
                <Row key={check.userId}>
                  <Cell>
                    <RelativeTime value={check.since} />
                  </Cell>
                  <Cell>
                    <Id value={check.userId} page="user" label={check.displayName ?? undefined} />
                  </Cell>
                  <Cell>{check.phoneNumber ? `…${check.phoneNumber}` : "None"}</Cell>
                  <Cell>
                    <StatusChip size="sm" domain="numberCheck" state={check.state} />
                  </Cell>
                  <Cell>
                    {check.state !== "email" && (
                      <div className="flex gap-2">
                        <ActionButton
                          data-testid="its-theirs"
                          permission="users.unsuspend"
                          variant="quiet"
                          onClick={() => setDeciding({ check, clear: true })}
                        >
                          It&apos;s theirs<span className="sr-only"> {check.userId}</span>
                        </ActionButton>
                        {check.state === "support" && (
                          <ActionButton
                            data-testid="not-theirs"
                            permission="users.suspend"
                            variant="quiet"
                            onClick={() => setDeciding({ check, clear: false })}
                          >
                            Not theirs<span className="sr-only"> {check.userId}</span>
                          </ActionButton>
                        )}
                      </div>
                    )}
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
        record={deciding?.check}
        destructive={deciding?.clear === false}
        title={deciding?.clear ? "Is the number the owner's?" : "Refuse this number?"}
        change={
          deciding?.clear
            ? "Their top-ups, payouts, ways in and phone sign-in carry on. Say how you know: what they told you that only the owner would."
            : "Every sign-in to the account ends, API keys made since the check began are revoked, and this number can't sign in to it again. Its other ways in still work."
        }
        confirm={deciding?.clear ? "It's theirs" : "Refuse the number"}
        onConfirm={async (reason) => {
          const request = { params: { path: { id: deciding!.check.userId } }, body: { reason } };
          await (deciding!.clear
            ? adminData(adminApi.POST("/admin/v1/users/{id}/number-check/clear", request))
            : adminData(adminApi.POST("/admin/v1/users/{id}/number-check/refuse", request)));
          await client.invalidateQueries({ queryKey: [ADMIN] });
        }}
      />
    </AdminPage>
  );
}
