import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import type { components } from "@/api/schema.gen";
import { formatDay } from "@/lib/time";
import { ActionSheet } from "./ActionSheet";
import { ADMIN, adminApi, adminData } from "./api";
import { ActionButton } from "./permissions";
import { Cell, QueryView, Row, Section, SmallField, Table } from "./ui";

type Approval = components["schemas"]["LiveApproval"];

const NAMES: Record<string, string> = {
  "razorpay-payments": "Razorpay: collecting from renters",
  "razorpayx-payouts": "Razorpay: paying hosts through RazorpayX",
  ca: "Chartered accountant: tax and invoices",
  lawyer: "Lawyer: prepaid credit and marketplace duties",
};

/**
 * What real money waits for (ADR 0099). With live keys, no payment is started and no payout sent until every approval
 * its way needs is on record here, with the document, its date and who gave it. Withdrawing one locks it again.
 */
export function LiveMoney() {
  const client = useQueryClient();
  const [recording, setRecording] = useState<Approval | null>(null);
  const [withdrawing, setWithdrawing] = useState<Approval | null>(null);
  const [form, setForm] = useState({ document: "", documentDate: "", givenBy: "" });
  const money = useQuery({
    queryKey: [ADMIN, "live-money"],
    queryFn: () => adminData(adminApi.GET("/admin/v1/live-money")),
  });
  const done = () => client.invalidateQueries({ queryKey: [ADMIN] });
  return (
    <Section title="Real money">
      <QueryView query={money} what="what real money waits for">
        {(record) => (
          <>
            <p className="text-small text-ink-subtle" data-testid="live-money-state">
              Live payments {record.paymentsReady ? "may run" : "are locked"}; live payouts{" "}
              {record.payoutsReady ? "may run" : "are locked"}. Test keys move no money, so nothing here stops
              them.
            </p>
            <Table
              caption="What real money waits for"
              name="live-money"
              columns={["Approval", "Needed for", "On record", ""]}
            >
              {record.approvals.map((approval) => (
                <Row key={approval.approval}>
                  <Cell>
                    <span className="font-semibold">{NAMES[approval.approval] ?? approval.approval}</span>
                  </Cell>
                  <Cell>
                    {approval.payments && approval.payouts
                      ? "Payments and payouts"
                      : approval.payments
                        ? "Payments"
                        : "Payouts"}
                  </Cell>
                  <Cell>
                    {approval.onRecord ? (
                      <>
                        {approval.document}
                        <span className="block text-caption text-ink-subtle">
                          {approval.givenBy}, {formatDay(approval.documentDate!)}
                        </span>
                      </>
                    ) : (
                      "Not yet"
                    )}
                  </Cell>
                  <Cell>
                    <ActionButton
                      data-testid={`${approval.onRecord ? "withdraw" : "record"}-${approval.approval}`}
                      permission="markets.change"
                      variant="quiet"
                      onClick={() => {
                        if (approval.onRecord) {
                          setWithdrawing(approval);
                        } else {
                          setForm({ document: "", documentDate: "", givenBy: "" });
                          setRecording(approval);
                        }
                      }}
                    >
                      {approval.onRecord ? "Withdraw" : "Record"}
                      <span className="sr-only"> {NAMES[approval.approval]}</span>
                    </ActionButton>
                  </Cell>
                </Row>
              ))}
            </Table>
          </>
        )}
      </QueryView>
      <ActionSheet
        open={recording !== null}
        onOpenChange={(open) => !open && setRecording(null)}
        title={recording ? `Record: ${NAMES[recording.approval]}` : ""}
        change="It's kept for good, with your name. Once every approval a way needs is on record, live money may move that way."
        extra={
          <div className="flex flex-col gap-4">
            <SmallField
              label="Document (its title and reference)"
              name="document"
              required
              width="w-full"
              value={form.document}
              onChange={(document) => setForm({ ...form, document })}
            />
            <SmallField
              label="The document's date"
              name="documentDate"
              type="date"
              required
              value={form.documentDate}
              onChange={(documentDate) => setForm({ ...form, documentDate })}
            />
            <SmallField
              label="Who gave it"
              name="givenBy"
              required
              width="w-full"
              value={form.givenBy}
              onChange={(givenBy) => setForm({ ...form, givenBy })}
            />
          </div>
        }
        confirm="Record it"
        onConfirm={async (reason) => {
          await adminData(
            adminApi.POST("/admin/v1/live-money/{approval}", {
              params: { path: { approval: recording!.approval } },
              body: { ...form, reason },
            }),
          );
          await done();
        }}
      />
      <ActionSheet
        open={withdrawing !== null}
        onOpenChange={(open) => !open && setWithdrawing(null)}
        destructive
        title={withdrawing ? `Withdraw: ${NAMES[withdrawing.approval]}?` : ""}
        change="Live money it was needed for stops moving at once. The record keeps that it was there."
        confirm="Withdraw it"
        onConfirm={async (reason) => {
          await adminData(
            adminApi.POST("/admin/v1/live-money/{approval}/withdraw", {
              params: { path: { approval: withdrawing!.approval } },
              body: { reason },
            }),
          );
          await done();
        }}
      />
    </Section>
  );
}
