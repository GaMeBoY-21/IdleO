import { useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { StatusChip } from "@/components/ui/StatusChip";
import { RelativeTime } from "@/components/ui/Time";
import { ActionSheet } from "./ActionSheet";
import { ADMIN, adminApi, adminData, type AdminPanReview, type AdminUpiReview } from "./api";
import { AdminPage, Cell, Empty, Id, QueryView, Row, Section, Table } from "./ui";
import { ActionButton } from "./permissions";
import { Reveal } from "./Reveal";
import { ListBar } from "./Lists";
import { ListScope, useListQuery, useListView } from "./listView";

type PanAction = { kind: "verify-pan" | "reject-pan" | "reveal-pan"; pan: AdminPanReview };
type UpiAction = { kind: "approve-upi" | "reject-upi"; upi: AdminUpiReview };
type Action = PanAction | UpiAction;

const isPan = (action: Action): action is PanAction => "pan" in action;

/**
 * Verification (ADR 0040): PANs waiting for an admin (no provider checks them online yet, or the name didn't match) and
 * UPI IDs whose bank name matched the PAN's below the threshold. Verify or reject each with a reason, audited; read a
 * PAN whole only with a reason, also audited. The whole PAN is shown in this sheet and held nowhere else.
 */
export function Verification() {
  const client = useQueryClient();
  const [action, setAction] = useState<Action | null>(null);
  const [revealed, setRevealed] = useState<{ userId: string; pan: string } | null>(null);
  const refresh = () => client.invalidateQueries({ queryKey: [ADMIN] });
  return (
    <AdminPage title="Verification">
      <ListScope.Provider value="pans">
        <PanReviews revealed={revealed} setAction={setAction} />
      </ListScope.Provider>
      <ListScope.Provider value="upi">
        <UpiReviews setAction={setAction} />
      </ListScope.Provider>
      <ActionSheet
        open={action !== null}
        onOpenChange={(next) => !next && setAction(null)}
        record={
          action?.kind === "reveal-pan" ? undefined : action && "pan" in action ? action.pan : action?.upi
        }
        title={action ? TITLES[action.kind] : ""}
        change={action ? change(action) : null}
        confirm={action ? CONFIRM[action.kind] : ""}
        onConfirm={async (reason) => {
          if (!action) {
            return;
          }
          if (action.kind === "reveal-pan") {
            const shown = await adminData(
              adminApi.POST("/admin/v1/personal-data/reveal", {
                body: { field: "pan", id: action.pan.userId, reason },
              }),
            );
            setRevealed({ userId: action.pan.userId, pan: shown.value });
            return;
          }
          if (isPan(action)) {
            await adminData(
              adminApi.POST(
                action.kind === "verify-pan"
                  ? "/admin/v1/payouts/verifications/pans/{userId}/verify"
                  : "/admin/v1/payouts/verifications/pans/{userId}/reject",
                { params: { path: { userId: action.pan.userId } }, body: { reason } },
              ),
            );
          } else {
            await adminData(
              adminApi.POST(
                action.kind === "approve-upi"
                  ? "/admin/v1/payouts/verifications/upi-ids/{id}/approve"
                  : "/admin/v1/payouts/verifications/upi-ids/{id}/reject",
                { params: { path: { id: action.upi.id } }, body: { reason } },
              ),
            );
          }
          await refresh();
        }}
      />
    </AdminPage>
  );
}

const TITLES: Record<Action["kind"], string> = {
  "verify-pan": "Verify this PAN?",
  "reject-pan": "Reject this PAN?",
  "reveal-pan": "Read this PAN whole?",
  "approve-upi": "Approve this UPI ID?",
  "reject-upi": "Reject this UPI ID?",
};

const CONFIRM: Record<Action["kind"], string> = {
  "verify-pan": "Verify",
  "reject-pan": "Reject",
  "reveal-pan": "Show it",
  "approve-upi": "Approve",
  "reject-upi": "Reject",
};

function change(action: Action) {
  switch (action.kind) {
    case "verify-pan":
      return `The PAN ending ${action.pan.last4}, in the name ${action.pan.name}, is verified: they can be paid, and buy past the yearly amount.`;
    case "reject-pan":
      return "They're asked to give it again. Your reason is what they read.";
    case "reveal-pan":
      return "The whole PAN is shown here once, and the audit log records that you read it and why.";
    case "approve-upi":
      return `Payouts go to ${action.upi.vpa ?? "it"}, registered to ${action.upi.registeredName ?? "an unknown name"}, against the PAN's ${action.upi.panName ?? "name"}.`;
    case "reject-upi":
      return "Payouts don't go to it; they're asked to check another UPI ID.";
  }
}

const PAN_COLUMNS = ["Given", "Person", "PAN", "Name on it", "Holder", "Check", ""];
const UPI_COLUMNS = ["Confirmed", "Person", "UPI ID", "Bank's name", "PAN's name", "Match", ""];

function PanReviews({
  revealed,
  setAction,
}: {
  revealed: { userId: string; pan: string } | null;
  setAction: (action: Action) => void;
}) {
  const view = useListView();
  const reviews = useListQuery([ADMIN, "verifications", "pans", view], "pans", (cursor?: string) =>
    adminData(
      adminApi.GET("/admin/v1/payouts/verifications/pans", {
        params: { query: { ...view, ...(cursor ? { cursor } : {}) } },
      }),
    ),
  );
  return (
    <Section
      title="PANs"
      action={<ListBar list="verification-pans" tags={false} extra={{ state: "review" }} />}
    >
      <QueryView
        query={reviews}
        what="the PANs"
        isEmpty={(found) => found.pans.length === 0}
        empty={<Empty title="No PAN to check" />}
      >
        {(found) => (
          <Table
            caption="PANs waiting"
            list="verification-pans"
            sorts={{ Given: "submittedAt", Check: "checked" }}
            columns={PAN_COLUMNS}
          >
            {found.pans.map((pan) => (
              <Row key={pan.userId}>
                <Cell>
                  <RelativeTime value={pan.submittedAt} />
                </Cell>
                <Cell>
                  <Id value={pan.userId} page="user" />
                </Cell>
                <Cell className="tabular">
                  {revealed?.userId === pan.userId ? revealed.pan : `••••••${pan.last4}`}
                </Cell>
                <Cell>{pan.name}</Cell>
                <Cell>{pan.holder}</Cell>
                <Cell>
                  <StatusChip size="sm" domain="panCheck" state={pan.checked} />
                </Cell>
                <Cell>
                  <div className="flex gap-1">
                    <ActionButton
                      data-testid="verify"
                      permission="verifications.decide"
                      variant="quiet"
                      onClick={() => setAction({ kind: "verify-pan", pan })}
                    >
                      Verify<span className="sr-only"> {pan.userId}</span>
                    </ActionButton>
                    <ActionButton
                      data-testid="reject"
                      permission="verifications.decide"
                      variant="quiet"
                      onClick={() => setAction({ kind: "reject-pan", pan })}
                    >
                      Reject<span className="sr-only"> {pan.userId}</span>
                    </ActionButton>
                    <ActionButton
                      data-testid="reveal"
                      permission="users.pii.reveal"
                      variant="quiet"
                      onClick={() => setAction({ kind: "reveal-pan", pan })}
                    >
                      Reveal<span className="sr-only"> {pan.userId}</span>
                    </ActionButton>
                  </div>
                </Cell>
              </Row>
            ))}
          </Table>
        )}
      </QueryView>
    </Section>
  );
}

function UpiReviews({ setAction }: { setAction: (action: Action) => void }) {
  const view = useListView();
  const reviews = useListQuery([ADMIN, "verifications", "upi", view], "upiIds", (cursor?: string) =>
    adminData(
      adminApi.GET("/admin/v1/payouts/verifications/upi-ids", {
        params: { query: { ...view, ...(cursor ? { cursor } : {}) } },
      }),
    ),
  );
  return (
    <Section
      title="UPI IDs"
      action={<ListBar list="verification-upi-ids" tags={false} extra={{ state: "review" }} />}
    >
      <QueryView
        query={reviews}
        what="the UPI IDs"
        isEmpty={(found) => found.upiIds.length === 0}
        empty={
          <Empty title="No UPI ID to check">
            A UPI ID whose bank name matches the PAN&apos;s below 80 waits here.
          </Empty>
        }
      >
        {(found) => (
          <Table
            caption="UPI IDs waiting"
            list="verification-upi-ids"
            sorts={{ Confirmed: "checkedAt", Match: "score" }}
            columns={UPI_COLUMNS}
          >
            {found.upiIds.map((upi) => (
              <Row key={upi.id}>
                <Cell>{upi.confirmedAt ? <RelativeTime value={upi.confirmedAt} /> : "—"}</Cell>
                <Cell>
                  <Id value={upi.userId} page="user" />
                </Cell>
                <Cell className="break-all">
                  {upi.vpa ? <Reveal field="upi" id={upi.id} masked={upi.vpa} /> : "—"}
                </Cell>
                <Cell>{upi.registeredName ?? "—"}</Cell>
                <Cell>{upi.panName ?? "—"}</Cell>
                <Cell className="tabular">{upi.nameMatchScore ?? "—"}</Cell>
                <Cell>
                  <div className="flex gap-1">
                    <ActionButton
                      data-testid="approve"
                      permission="verifications.decide"
                      variant="quiet"
                      onClick={() => setAction({ kind: "approve-upi", upi })}
                    >
                      Approve<span className="sr-only"> {upi.vpa}</span>
                    </ActionButton>
                    <ActionButton
                      data-testid="reject"
                      permission="verifications.decide"
                      variant="quiet"
                      onClick={() => setAction({ kind: "reject-upi", upi })}
                    >
                      Reject<span className="sr-only"> {upi.vpa}</span>
                    </ActionButton>
                  </div>
                </Cell>
              </Row>
            ))}
          </Table>
        )}
      </QueryView>
    </Section>
  );
}
