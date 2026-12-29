import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { RelativeTime } from "@/components/ui/Time";
import { ActionSheet } from "./ActionSheet";
import { ADMIN, adminApi, adminData, type AdminUser } from "./api";
import { ActionButton } from "./permissions";
import { Cell, Empty, QueryView, Row, Section, Table } from "./ui";

const WHY = { renamed: "They changed it", renamed_by_admin: "An admin made them choose again" } as const;

/**
 * A person's username and every name they've held (ADR 0077), and, for Trust & Safety, making them choose a new one: the
 * old name is retired for good, they're told, and they meet "Choose a username" at their next visit.
 */
export function UsernameSection({ user }: { user: AdminUser }) {
  const client = useQueryClient();
  const [resetting, setResetting] = useState(false);
  const names = useQuery({
    queryKey: [ADMIN, "usernames", user.id],
    queryFn: () =>
      adminData(adminApi.GET("/admin/v1/users/{id}/usernames", { params: { path: { id: user.id } } })),
  });
  return (
    <Section
      title="Username"
      action={
        user.username ? (
          <ActionButton
            data-testid="reset-username"
            permission="usernames.reset"
            variant="secondary"
            onClick={() => setResetting(true)}
          >
            Make them choose a new name
          </ActionButton>
        ) : undefined
      }
    >
      <QueryView
        query={names}
        what="their usernames"
        isEmpty={(found) => found.names.length === 0}
        empty={<Empty title="No username yet">They choose one at their next visit.</Empty>}
      >
        {(found) => (
          <Table
            caption="Usernames they have held"
            name="usernames"
            columns={["Name", "Chosen", "Given up", "Why"]}
          >
            {found.names.map((held) => (
              <Row key={held.name}>
                <Cell>
                  <span translate="no">@{held.name}</span>
                </Cell>
                <Cell>
                  <RelativeTime value={held.claimedAt} />
                </Cell>
                <Cell>{held.releasedAt ? <RelativeTime value={held.releasedAt} /> : "Holds it now"}</Cell>
                <Cell>{held.releasedBecause ? WHY[held.releasedBecause] : "—"}</Cell>
              </Row>
            ))}
          </Table>
        )}
      </QueryView>
      <ActionSheet
        open={resetting}
        onOpenChange={setResetting}
        record={user}
        title={`Make @${user.username ?? ""} choose a new name?`}
        change="Their name is retired for good and nobody can take it. They're told why, and nothing else opens for them until they choose a new one."
        confirm="Make them choose"
        destructive
        onConfirm={async (reason) => {
          await adminData(
            adminApi.POST("/admin/v1/users/{id}/usernames/reset", {
              params: { path: { id: user.id } },
              body: { reason },
            }),
          );
          await client.invalidateQueries({ queryKey: [ADMIN] });
        }}
      />
    </Section>
  );
}
