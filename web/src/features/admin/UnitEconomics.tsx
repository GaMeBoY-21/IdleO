import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useState } from "react";
import { say } from "virtual:words";
import { ApiError } from "@/api/errors";
import type { components } from "@/api/schema.gen";
import { Button } from "@/components/ui/Button";
import { FilterBar } from "@/components/ui/FilterBar";
import { formatMoney, parseMoney } from "@/lib/money";
import { formatDay } from "@/lib/time";
import { ActionSheet, SheetProblem } from "./ActionSheet";
import { ADMIN, adminApi, adminData } from "./api";
import { ActionButton } from "./permissions";
import { AdminPage, Cell, Empty, Facts, Id, QueryView, Row, Section, SmallField, Table } from "./ui";

type Report = components["schemas"]["EarningsReport"];
type Line = components["schemas"]["EarningsLine"];
type Price = components["schemas"]["EarningsPrice"];

const INR = "INR";

/** Each thing we count and put a price on: what it's called, what its price is for, and whether it's a percentage. */
const PRICES: Record<string, { name: string; per: string; percent?: boolean }> = {
  "storage-gb-month": { name: "Storage", per: "a GB for a month" },
  "storage-million-writes": { name: "Storage writes", per: "a million" },
  "email-thousand": { name: "Email", per: "a thousand" },
  "payment-fee-bps": { name: "Payment fee", per: "of what renters pay", percent: true },
  "payment-fee-gst-bps": { name: "GST on the payment fee", per: "of the fee", percent: true },
  payout: { name: "Payout", per: say("each") },
  "upi-check": { name: "UPI ID check", per: say("each") },
  "pan-check": { name: "PAN check", per: say("each") },
  email: { name: "Email about no session", per: "" },
};

const nameOf = (price: string) => PRICES[price]?.name ?? price;

/** A price as it's shown: rupees, or a percentage from basis points. */
function priceText(price: string, value: number): string {
  return PRICES[price]?.percent ? `${value / 100}%` : formatMoney(value, INR);
}

const rupees = (paise: number | null | undefined) =>
  paise === null || paise === undefined ? "—" : formatMoney(paise, INR);

const hours = (minutes: number) => (minutes / 60).toFixed(1);

const costs = (line: Line) =>
  line.storagePaise + line.emailPaise + line.paymentFeesPaise + line.gstOnFreePaise;

/**
 * Whether we earn (ADR 0100): what renters paid in a period, the hosts' share, what each session cost us and what's
 * left, per session and per GPU-hour; then the fixed costs and the GPU-hours a month that would pay them.
 */
export function UnitEconomics() {
  const [form, setForm] = useState({ from: "", to: "" });
  const [asked, setAsked] = useState(form);
  const report = useQuery({
    queryKey: [ADMIN, "unit-economics", asked],
    queryFn: () =>
      adminData(
        adminApi.GET("/admin/v1/unit-economics", {
          params: {
            query: {
              ...(asked.from ? { from: asked.from } : {}),
              ...(asked.to ? { to: asked.to } : {}),
            },
          },
        }),
      ),
  });
  return (
    <AdminPage
      title="Unit economics"
      description="Sessions charged in the period, the last 30 days unless you choose. Renters paid is bought credit only: free credit isn't income. Left is that, less the hosts' share, storage, email and payment fees."
      action={report.data ? <DownloadCsv from={report.data.from} to={report.data.to} /> : undefined}
    >
      <Section title="Period">
        <FilterBar onSubmit={() => setAsked({ from: form.from.trim(), to: form.to.trim() })}>
          <SmallField
            label="From"
            name="from"
            takes="day"
            value={form.from}
            onChange={(from) => setForm({ ...form, from })}
          />
          <SmallField
            label="To"
            name="to"
            takes="day"
            value={form.to}
            onChange={(to) => setForm({ ...form, to })}
          />
        </FilterBar>
      </Section>
      <QueryView query={report} what="what sessions earned">
        {(found) => (
          <>
            <Totals report={found} />
            <Breakdown
              title="By GPU model"
              column="GPU model"
              name="by-gpu"
              lines={found.byGpu}
              unknown="Not reported"
            />
            <Breakdown
              title="By laptop"
              column="Laptop"
              name="by-laptop"
              lines={found.byHost}
              link="/admin/hosts/"
            />
            <Breakdown
              title="By service"
              column="Service"
              name="by-service"
              lines={found.byService}
              unknown="Not recorded"
            />
            <PeriodCosts report={found} />
            <FixedCosts report={found} />
            <Assumptions report={found} />
          </>
        )}
      </QueryView>
    </AdminPage>
  );
}

function DownloadCsv({ from, to }: { from: string; to: string }) {
  const [failed, setFailed] = useState(false);
  const download = async () => {
    setFailed(false);
    const { data, error, response } = await adminApi.GET("/admin/v1/unit-economics/csv", {
      params: { query: { from, to } },
      parseAs: "blob",
    });
    if (!response.ok || !(data instanceof Blob)) {
      throw ApiError.of(response.status, error);
    }
    const url = URL.createObjectURL(data);
    try {
      const link = document.createElement("a");
      link.href = url;
      link.download = `unit-economics-${from}-${to}.csv`;
      link.click();
    } finally {
      URL.revokeObjectURL(url);
    }
  };
  return (
    <div className="flex items-center gap-2">
      {failed && (
        <span role="alert" className="text-caption text-danger">
          Couldn't download it. Try again.
        </span>
      )}
      <Button
        data-testid="download-csv"
        variant="quiet"
        onClick={() => void download().catch(() => setFailed(true))}
      >
        Download CSV
      </Button>
    </div>
  );
}

function Totals({ report }: { report: Report }) {
  const total = report.total;
  return (
    <Section title="What's left">
      {total.sessions === 0 ? (
        <Empty title="No sessions charged in these days" />
      ) : (
        <div data-testid="totals">
          <Facts
            items={[
              ["Renters paid", rupees(total.renterPaidPaise)],
              ["Free credit used", rupees(total.freeCreditPaise)],
              ["Hosts' share", rupees(total.hostsPaise)],
              ["Ours", rupees(total.oursPaise)],
              ["Refunded", rupees(total.refundedPaise)],
              ["Storage", rupees(total.storagePaise)],
              ["Email", rupees(total.emailPaise)],
              [
                report.feeSource === "settlements" ? "Payment fees (as settled)" : "Payment fees (assumed)",
                rupees(total.paymentFeesPaise),
              ],
              ["GST on free credit", rupees(total.gstOnFreePaise)],
              ["Left", rupees(total.leftPaise)],
              ["Sessions", String(total.sessions)],
              [say("GPU-hours"), hours(total.minutes)],
              ["Left a session", rupees(total.leftPerSessionPaise)],
              ["Left a GPU-hour", rupees(total.leftPerGpuHourPaise)],
            ]}
          />
        </div>
      )}
      {report.otherCurrencySessions > 0 && (
        <p className="text-caption text-ink-subtle">
          {report.otherCurrencySessions} sessions in another currency aren't counted here.
        </p>
      )}
    </Section>
  );
}

function Breakdown({
  title,
  column,
  name,
  lines,
  unknown = "—",
  link,
}: {
  title: string;
  /** The first column's head: what each row is. */
  column: string;
  name: string;
  lines: Line[];
  unknown?: string;
  link?: string;
}) {
  if (lines.length === 0) {
    return null;
  }
  return (
    <Section title={title}>
      <Table
        caption={title}
        name={name}
        columns={[
          column,
          "Sessions",
          say("GPU-hours"),
          "Renters paid",
          "Free credit",
          "Hosts",
          "Costs",
          "Left",
          "A GPU-hour",
        ]}
      >
        {lines.map((line) => (
          <Row key={line.key}>
            <Cell>{line.key === "" ? unknown : link ? <Id value={line.key} page={link} /> : line.key}</Cell>
            <Cell className="tabular">{line.sessions}</Cell>
            <Cell className="tabular">{hours(line.minutes)}</Cell>
            <Cell className="tabular">{rupees(line.renterPaidPaise)}</Cell>
            <Cell className="tabular">{rupees(line.freeCreditPaise)}</Cell>
            <Cell className="tabular">{rupees(line.hostsPaise)}</Cell>
            <Cell className="tabular">{rupees(costs(line))}</Cell>
            <Cell className="tabular">{rupees(line.leftPaise)}</Cell>
            <Cell className="tabular">{rupees(line.leftPerGpuHourPaise)}</Cell>
          </Row>
        ))}
      </Table>
    </Section>
  );
}

function PeriodCosts({ report }: { report: Report }) {
  return (
    <Section
      title="Costs no session pays"
      help="Payouts, the checks on a host's UPI ID and PAN, and emails about no one session."
    >
      {report.periodCosts.length === 0 ? (
        <Empty title="None in these days" />
      ) : (
        <Table caption="Costs no session pays" name="period-costs" columns={["Cost", "How many", "Came to"]}>
          {report.periodCosts.map((cost) => (
            <Row key={cost.price}>
              <Cell>{nameOf(cost.price)}</Cell>
              <Cell className="tabular">{cost.count}</Cell>
              <Cell className="tabular">{rupees(cost.paise)}</Cell>
            </Row>
          ))}
        </Table>
      )}
      <p className="text-small text-ink">Left after these: {rupees(report.afterPeriodCostsPaise)}</p>
    </Section>
  );
}

function FixedCosts({ report }: { report: Report }) {
  const client = useQueryClient();
  const [adding, setAdding] = useState(false);
  const [form, setForm] = useState({ month: "", item: "", amount: "" });
  const paise = parseMoney(form.amount, INR);
  return (
    <Section
      title="Fixed costs"
      help="The server, the domain and the tools, typed in for each month. Set an item to 0 to take it off."
      action={
        <ActionButton
          data-testid="add-fixed-cost"
          permission="money.adjust"
          variant="quiet"
          onClick={() => {
            setForm({ month: report.to.slice(0, 7), item: "", amount: "" });
            setAdding(true);
          }}
        >
          Add a cost
        </ActionButton>
      }
    >
      {report.fixed.length === 0 ? (
        <Empty title="No fixed costs typed yet">
          Add the month's costs to see the GPU-hours that pay them.
        </Empty>
      ) : (
        <>
          <Table
            caption={`Fixed costs, ${report.fixedMonth}`}
            name="fixed-costs"
            columns={["Item", "A month", "Why", "Typed"]}
          >
            {report.fixed.map((cost) => (
              <Row key={cost.item}>
                <Cell>{cost.item}</Cell>
                <Cell className="tabular">{rupees(cost.amountPaise)}</Cell>
                <Cell>{cost.note}</Cell>
                <Cell>
                  <Id value={cost.setBy} page="/admin/users/" />
                  <span className="block text-caption text-ink-subtle">{formatDay(cost.setAt)}</span>
                </Cell>
              </Row>
            ))}
          </Table>
          <p className="text-small text-ink" data-testid="break-even">
            {rupees(report.fixedTotalPaise)} a month ({report.fixedMonth}).{" "}
            {report.gpuHoursToCover === null || report.gpuHoursToCover === undefined
              ? "No number of GPU-hours pays it: an hour in this period left nothing."
              : `${report.gpuHoursToCover.toLocaleString("en-IN")} GPU-hours a month pay it, at ${rupees(report.marginPerGpuHourPaise)} left an hour.`}
          </p>
        </>
      )}
      <ActionSheet
        open={adding}
        onOpenChange={setAdding}
        title="Add a month's cost"
        change="It's kept for good, with your name. The latest figure for an item in a month is the one that counts."
        extra={
          <div className="flex flex-col gap-4">
            <SmallField
              label="Month"
              name="month"
              takes="month"
              required
              value={form.month}
              onChange={(month) => setForm({ ...form, month })}
            />
            <SmallField
              label="Item"
              name="item"
              required
              width="w-full"
              value={form.item}
              onChange={(item) => setForm({ ...form, item })}
            />
            <SmallField
              label="Rupees a month"
              name="amount"
              inputMode="decimal"
              required
              value={form.amount}
              onChange={(amount) => setForm({ ...form, amount })}
            />
          </div>
        }
        confirm="Add it"
        onConfirm={async (note) => {
          if (paise === null || paise < 0) {
            throw new SheetProblem("Type the amount in rupees.");
          }
          await adminData(
            adminApi.POST("/admin/v1/unit-economics/fixed-costs", {
              body: { month: form.month, item: form.item, amountPaise: paise, note },
            }),
          );
          await client.invalidateQueries({ queryKey: [ADMIN] });
        }}
      />
    </Section>
  );
}

function Assumptions({ report }: { report: Report }) {
  const client = useQueryClient();
  const [changing, setChanging] = useState<Price | null>(null);
  const [value, setValue] = useState("");
  // A percentage is kept as basis points and rupees as paise: both are the figure typed, times a hundred.
  const typed = parseMoney(value, INR);
  return (
    <Section
      title="What we assume"
      help="No invoice reaches us for these, so each is a price an admin typed. What we count of each comes from our own records."
    >
      <Table caption="Assumed prices" name="assumptions" columns={["Cost", "Price", "Set", "Why", ""]}>
        {report.prices.map((price) => (
          <Row key={price.price}>
            <Cell>
              {nameOf(price.price)}
              <span className="block text-caption text-ink-subtle">{PRICES[price.price]?.per}</span>
            </Cell>
            <Cell className="tabular">{priceText(price.price, price.value)}</Cell>
            <Cell>
              {price.setBy ? <Id value={price.setBy} page="/admin/users/" /> : "At the start"}
              <span className="block text-caption text-ink-subtle">{formatDay(price.setAt)}</span>
            </Cell>
            <Cell>{price.note}</Cell>
            <Cell>
              <ActionButton
                data-testid={`change-${price.price}`}
                permission="money.adjust"
                variant="quiet"
                onClick={() => {
                  setValue(String(price.value / 100));
                  setChanging(price);
                }}
              >
                Change<span className="sr-only"> {nameOf(price.price)}</span>
              </ActionButton>
            </Cell>
          </Row>
        ))}
      </Table>
      <ActionSheet
        open={changing !== null}
        onOpenChange={(open) => !open && setChanging(null)}
        title={changing ? `Change: ${nameOf(changing.price)}` : ""}
        change="The report uses it for every period from now on, past ones too. The earlier figure stays on record."
        extra={
          <SmallField
            label={changing && PRICES[changing.price]?.percent ? "Percent" : "Rupees"}
            name="value"
            inputMode="decimal"
            required
            value={value}
            onChange={setValue}
          />
        }
        confirm="Change it"
        onConfirm={async (note) => {
          if (typed === null || typed < 0) {
            throw new SheetProblem("Type a figure, with at most two decimals.");
          }
          await adminData(
            adminApi.POST("/admin/v1/unit-economics/prices", {
              body: { price: changing!.price, value: typed, note },
            }),
          );
          await client.invalidateQueries({ queryKey: [ADMIN] });
        }}
      />
    </Section>
  );
}
