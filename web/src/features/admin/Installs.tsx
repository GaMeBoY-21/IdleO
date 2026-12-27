import { useState } from "react";
import { Skeleton } from "@/components/ui/Skeleton";
import { RelativeTime } from "@/components/ui/Time";
import { ADMIN, adminApi, adminData, type AdminInstalls } from "./api";
import { ListBar } from "./Lists";
import { useListQuery, useListView } from "./listView";
import { Cell, Empty, QueryView, Row, Section, Table } from "./ui";
import { word } from "./words";

const INSTALL_COLUMNS = ["Opened", "Minutes", "Clicks", "Where it got to", "GPU", "Windows", "Why it failed"];

/** Minutes with one decimal, or a dash. */
const minutes = (value: number | null | undefined) => (value == null ? "—" : `${value.toFixed(1)} min`);

/**
 * The control room's Installs card, far down the page, so it loads after the page has painted: how long installs take from opening the setup app to the laptop
 * listed, the last 20 with their clicks and where each stopped, and the failures by reason, over the last 30 days.
 */
export function Installs() {
  const view = useListView();
  const installs = useListQuery(
    [ADMIN, "installs", view],
    "recent",
    (cursor?: string) =>
      adminData(
        adminApi.GET("/admin/v1/installs", { params: { query: { ...view, ...(cursor ? { cursor } : {}) } } }),
      ),
    { refetchInterval: 60_000 },
  );
  return (
    <Section title="Installs" action={<ListBar list="installs" tags={false} />}>
      <QueryView
        query={installs}
        what="the installs"
        skeleton={<Skeleton className="h-40 w-full" />}
        isEmpty={(data: AdminInstalls) => data.opened === 0}
        empty={<Empty title="No installs yet" />}
      >
        {(data) => (
          <div className="flex flex-col gap-4">
            <p className="text-body">
              <span className="tabular font-semibold">{minutes(data.medianMinutes)}</span> from setup to
              listed (median, {data.listed} of {data.opened} installs, 30 days)
            </p>
            <Table
              caption="Recent installs"
              list="installs"
              sorts={{ Opened: "openedAt", Clicks: "clicks" }}
              columns={INSTALL_COLUMNS}
              numbers={["Minutes", "Clicks", "Windows"]}
              plain
            >
              {data.recent.map((install) => (
                <InstallRow key={install.installId} install={install} />
              ))}
            </Table>
            {data.failures.length > 0 && (
              <Table
                caption="Failures by reason"
                name="install-failures"
                columns={["Step", "Reason", "How many"]}
                plain
              >
                {data.failures.map((failure) => (
                  <Row key={`${failure.step}-${failure.reason}`}>
                    <Cell>{failure.step}</Cell>
                    <Cell>{word(failure.reason)}</Cell>
                    <Cell className="tabular">{failure.count}</Cell>
                  </Row>
                ))}
              </Table>
            )}
          </div>
        )}
      </QueryView>
    </Section>
  );
}

type Install = AdminInstalls["recent"][number];

/**
 * One install, and when it has words behind a failure (the error's text or a self-test check's finding, which the setup
 * app scrubbed of the person and the machine before sending), a button that opens them in a row under it.
 */
function InstallRow({ install }: { install: Install }) {
  const [open, setOpen] = useState(false);
  const count = install.details.length;
  const panel = `install-${install.installId}`;
  return (
    <>
      <Row>
        <Cell>
          <RelativeTime value={install.openedAt} />
        </Cell>
        <Cell className="tabular">{minutes(install.minutes)}</Cell>
        <Cell className="tabular">{install.clicks}</Cell>
        <Cell>
          <span translate="no">{word(install.stoppedAt)}</span>
        </Cell>
        <Cell>{install.gpuModel ?? "—"}</Cell>
        <Cell className="tabular">{install.windowsBuild ?? "—"}</Cell>
        <Cell>
          {count === 0 ? (
            "—"
          ) : (
            <button
              type="button"
              aria-expanded={open}
              aria-controls={panel}
              onClick={() => setOpen((was) => !was)}
              className="inline-flex min-h-touch items-center font-semibold underline-offset-4 hover:underline"
            >
              {count === 1 ? "1 reason" : `${count} reasons`}
            </button>
          )}
        </Cell>
      </Row>
      {open && (
        <tr id={panel} className="border-b border-hairline bg-surface-2">
          <td colSpan={7} className="px-2 py-4">
            <ul className="flex flex-col gap-2">
              {install.details.map((each) => (
                <li key={`${each.step}-${each.reason ?? ""}-${each.at}`} className="flex flex-col gap-1">
                  <p className="text-caption text-ink-subtle">
                    {each.step} · {each.reason ? word(each.reason) : "no reason code"} ·{" "}
                    <RelativeTime value={each.at} />
                  </p>
                  <p className="whitespace-pre-wrap break-words text-small">{each.detail}</p>
                </li>
              ))}
            </ul>
          </td>
        </tr>
      )}
    </>
  );
}
