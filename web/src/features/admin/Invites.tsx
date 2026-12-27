import { useInfiniteQuery, useQueryClient } from "@tanstack/react-query";
import { useState, type ComponentProps } from "react";
import { StatusChip } from "@/components/ui/StatusChip";
import { Button } from "@/components/ui/Button";
import { Moment, RelativeTime } from "@/components/ui/Time";
import { Money } from "@/components/ui/Money";
import { formatMoney } from "@/lib/money";
import { ActionSheet, SheetProblem } from "./ActionSheet";
import { ADMIN, adminApi, adminData, type AdminInvite } from "./api";
import { InvitationReady, InviteFriend } from "./InviteFriend";
import { KINDS, kindOf, type Unlocks } from "./inviteKinds";
import {
  AdminPage,
  Cell,
  Empty,
  PagedView,
  Row,
  Section,
  SmallField,
  SmallSelect,
  Table,
  countOf,
} from "./ui";
import { ActionButton } from "./permissions";
import { ListBar } from "./Lists";
import { useListParam, useListView } from "./listView";

/**
 * Invites (ADR 0024, ADR 0083): one friend at a time, with a link to send and free credit if it's given; or many codes at
 * once, without. Either is made by the same service as `create-invites` and shown once, here, in this page's memory only;
 * listed afterwards with what each unlocks (ADR 0058), its credit and who used it, never the code.
 */
export function Invites() {
  const client = useQueryClient();
  const [inviting, setInviting] = useState(false);
  const [invitation, setInvitation] = useState<ComponentProps<typeof InvitationReady>["made"] | null>(null);
  const [action, setAction] = useState<{ does: "cancel" | "give"; invite: AdminInvite } | null>(null);
  const [making, setMaking] = useState(false);
  const [count, setCount] = useState("1");
  const [days, setDays] = useState("30");
  const [unlocks, setUnlocks] = useState<Unlocks>("both");
  const [made, setMade] = useState<{ codes: string[]; note: string; unlocks: Unlocks } | null>(null);
  const [used, setUsed] = useListParam("used", "");
  const [kind, setKind] = useListParam("unlocks", "");
  const view = useListView();
  const invites = useInfiniteQuery({
    queryKey: [ADMIN, "invites", used, kind, view],
    queryFn: ({ pageParam }) =>
      adminData(
        adminApi.GET("/admin/v1/invites", {
          params: {
            query: {
              ...(used ? { used: used === "used" } : {}),
              ...(kind ? { unlocks: kind as Unlocks } : {}),
              ...view,
              ...(pageParam ? { cursor: pageParam } : {}),
            },
          },
        }),
      ),
    initialPageParam: "",
    getNextPageParam: (page) => page.nextCursor ?? undefined,
  });
  const howMany = Number.parseInt(count, 10);
  const expiry = days.trim() === "" ? null : Number.parseInt(days, 10);
  return (
    <AdminPage
      action={
        <>
          <ActionButton
            data-testid="invite-a-friend"
            permission="invites.create"
            onClick={() => setInviting(true)}
          >
            Invite a friend
          </ActionButton>
          <ActionButton
            data-testid="make-invite-codes"
            permission="invites.create"
            variant="secondary"
            onClick={() => setMaking(true)}
          >
            Make invite codes
          </ActionButton>
        </>
      }
      title="Invites"
      count={countOf(invites, (page) => page.invites)}
    >
      <InviteFriend open={inviting} onOpenChange={setInviting} onMade={setInvitation} />
      {invitation !== null && <InvitationReady made={invitation} onDone={() => setInvitation(null)} />}
      {made !== null && (
        <Section
          title="New codes"
          action={
            <Button variant="quiet" onClick={() => setMade(null)}>
              Done
            </Button>
          }
        >
          <p className="text-small text-ink-subtle">
            For &ldquo;{made.note}&rdquo;, unlocking {kindOf(made.unlocks).toLowerCase()}. Shown only now:
            only their hashes are kept. Each works once.
          </p>
          <ul
            className="tabular grid grid-cols-1 gap-2 rounded-card border border-hairline bg-surface-1 p-4 text-body md:grid-cols-3"
            aria-label="New invite codes"
            data-testid="new-codes"
          >
            {made.codes.map((code) => (
              <li key={code}>{code}</li>
            ))}
          </ul>
        </Section>
      )}
      <ActionSheet
        open={making}
        onOpenChange={setMaking}
        title="Make invite codes"
        change={`${Number.isInteger(howMany) && howMany > 0 ? howMany : "Some"} single-use code${howMany === 1 ? "" : "s"} unlocking ${kindOf(unlocks).toLowerCase()}, ${expiry ? `each valid for ${expiry} days` : "with no expiry"}. The reason is the note that says who they're for, and the codes are shown once.`}
        confirm="Make the codes"
        extra={
          <div className="flex flex-wrap gap-2">
            <SmallSelect
              label="Unlocks"
              name="unlocks"
              value={unlocks}
              onChange={(value) => setUnlocks(value as Unlocks)}
              options={KINDS}
            />
            <SmallField
              label="How many (1 to 200)"
              name="count"
              value={count}
              onChange={setCount}
              inputMode="numeric"
              width="w-32"
            />
            <SmallField
              label="Valid for, in days"
              value={days}
              onChange={setDays}
              inputMode="numeric"
              width="w-32"
            />
          </div>
        }
        onConfirm={async (reason) => {
          if (!Number.isInteger(howMany) || howMany < 1 || howMany > 200) {
            throw new SheetProblem("Make from 1 to 200 codes at a time.");
          }
          if (expiry !== null && (!Number.isInteger(expiry) || expiry < 1 || expiry > 365)) {
            throw new SheetProblem("A code can last from 1 to 365 days, or leave it empty for no expiry.");
          }
          const created = await adminData(
            adminApi.POST("/admin/v1/invites", {
              body: {
                count: howMany,
                note: reason,
                unlocks,
                ...(expiry === null ? {} : { expiresInDays: expiry }),
              },
            }),
          );
          // More than 20 goes to another admin, and the codes are fetched from Approvals once it's approved.
          if ("codes" in created) {
            setMade({ codes: created.codes, note: reason, unlocks });
          }
          await client.invalidateQueries({ queryKey: [ADMIN, "invites"] });
        }}
      />
      <Section title="Codes">
        <div className="list-head">
          <div className="flex flex-wrap items-end gap-4">
            <SmallSelect
              label="Show"
              value={used}
              onChange={setUsed}
              options={[
                ["", "All"],
                ["unused", "Not used yet"],
                ["used", "Used"],
              ]}
            />
            <SmallSelect
              label="Unlocks"
              name="unlocks"
              value={kind}
              onChange={setKind}
              options={[["", "Any"], ...KINDS]}
            />
          </div>
          <ListBar
            list="invites"
            tags={false}
            extra={{ ...(used ? { used: String(used === "used") } : {}), ...(kind ? { unlocks: kind } : {}) }}
          />
        </div>
        <PagedView
          query={invites}
          what="invite codes"
          items={(page) => page.invites}
          empty={<Empty title="No codes" />}
        >
          {(rows) => (
            <Table
              caption="Invite codes"
              list="invites"
              sorts={{ Made: "createdAt" }}
              columns={["For", "Unlocks", "Free credit", "Status", "Made", "Lapses", "Made by", ""]}
            >
              {rows.map((invite) => (
                <Row key={invite.id}>
                  <Cell>{invite.note ?? "Erased account"}</Cell>
                  <Cell>{kindOf(invite.unlocks)}</Cell>
                  <Cell>
                    <Credit invite={invite} />
                  </Cell>
                  <Cell>
                    <span className="flex flex-wrap items-center gap-2">
                      <StatusChip size="sm" domain="invite" state={invite.state} />
                      {invite.usedAt && (
                        <span>
                          <span translate="no">
                            {invite.usedByUsername
                              ? `@${invite.usedByUsername}`
                              : (invite.usedByEmail ?? invite.usedBy)}
                          </span>{" "}
                          <RelativeTime value={invite.usedAt} className="text-ink-subtle" />
                        </span>
                      )}
                      {invite.cancelledAt && (
                        <RelativeTime value={invite.cancelledAt} className="text-ink-subtle" />
                      )}
                    </span>
                  </Cell>
                  <Cell>
                    <RelativeTime value={invite.createdAt} />
                  </Cell>
                  <Cell>
                    {invite.state === "cancelled" ? (
                      "—"
                    ) : invite.expiresAt ? (
                      <Moment value={invite.expiresAt} />
                    ) : (
                      "never"
                    )}
                  </Cell>
                  <Cell>{invite.createdBy}</Cell>
                  <Cell>
                    {invite.state === "waiting" && (
                      <ActionButton
                        data-testid="cancel-invite"
                        permission="invites.create"
                        variant="quiet"
                        onClick={() => setAction({ does: "cancel", invite })}
                      >
                        Cancel<span className="sr-only"> the invite for {invite.note}</span>
                      </ActionButton>
                    )}
                    {owed(invite) && (
                      <ActionButton
                        data-testid="give-owed-credit"
                        permission="money.adjust"
                        variant="quiet"
                        onClick={() => setAction({ does: "give", invite })}
                      >
                        Give it now<span className="sr-only">, the credit of {invite.note}</span>
                      </ActionButton>
                    )}
                  </Cell>
                </Row>
              ))}
            </Table>
          )}
        </PagedView>
      </Section>
      {action !== null && (
        <ActionSheet
          open
          onOpenChange={(open) => !open && setAction(null)}
          // Read again after a refusal, so the next try is decided on it as it is now.
          record={
            invites.data?.pages.flatMap((page) => page.invites).find(({ id }) => id === action.invite.id) ??
            action.invite
          }
          title={
            action.does === "cancel"
              ? `Cancel the invite for ${action.invite.note ?? "this person"}?`
              : `Give ${creditOf(action.invite)} to ${action.invite.usedByUsername ? `@${action.invite.usedByUsername}` : "whoever used this invite"}?`
          }
          change={
            action.does === "cancel"
              ? "Its link stops working at once. If it held free credit, you can give that to someone else."
              : "It couldn't be added when they joined. It's added to their wallet right away, once."
          }
          confirm={action.does === "cancel" ? "Cancel the invite" : "Give the credit"}
          destructive={action.does === "cancel"}
          onConfirm={async (reason) => {
            const asked = { params: { path: { id: action.invite.id } }, body: { reason } };
            await adminData(
              action.does === "cancel"
                ? adminApi.POST("/admin/v1/invites/{id}/cancel", asked)
                : adminApi.POST("/admin/v1/invites/{id}/credit", asked),
            );
            // The message still on screen would send a link that no longer works.
            if (action.does === "cancel" && invitation?.note === action.invite.note) {
              setInvitation(null);
            }
          }}
        />
      )}
    </AdminPage>
  );
}

/** Used, and the free credit it brought couldn't be given: someone has to, or give up on it. */
const owed = (invite: AdminInvite) =>
  invite.state === "used" && invite.creditPaise != null && invite.creditGivenAt == null;

const creditOf = (invite: AdminInvite) =>
  formatMoney(invite.creditPaise ?? 0, invite.creditCurrency ?? undefined);

function Credit({ invite }: { invite: AdminInvite }) {
  if (invite.creditPaise == null) {
    return <>none</>;
  }
  return (
    <span className="flex flex-wrap items-center gap-2">
      <Money paise={invite.creditPaise} currency={invite.creditCurrency ?? undefined} />
      {owed(invite) && <StatusChip size="sm" domain="invite" state="owed" />}
    </span>
  );
}
