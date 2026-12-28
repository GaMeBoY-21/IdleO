import { HOST_CARD, HOST_WINDOWS } from "../src/lib/host-needs";
import { expect, test, type Page, type Request } from "@playwright/test";
import * as data from "./fixtures";
import * as hosting from "./fixtures-hosting";
import * as payouts from "./fixtures-payouts";
import * as trust from "./fixtures-trust";
import { hostingApi } from "./hosting-api";
import { HOST_URL } from "./sites";
import {
  capture,
  expectAccessible,
  fakeApi,
  linkTo,
  onPhone,
  region,
  signIn,
  watchConsole,
  words,
  type Answer,
} from "./support";

// The host site's screens, on its own address (ADR 0058).
test.use({ baseURL: HOST_URL });

/**
 * The host site's screens (ADR 0023, ADR 0058) in every state, light and dark, phone and laptop: its home, a machine in each
 * state, its price and limits, the sessions it ran, earnings, and the four steps of adding one. The API answers from
 * fixtures (e2e/fixtures-hosting.ts), whose figures add up.
 */
function api(overrides: Record<string, Answer> = {}): Record<string, Answer> {
  return {
    "/v1/me": { json: data.me() },
    "/v1/templates": { json: data.templates },
    "/v1/wallet": { json: data.asha.wallet },
    "/v1/sessions": { json: data.sessionsPage(data.asha.sessions) },
    ...hostingApi(),
    ...overrides,
  };
}

let checkConsole: () => void;
test.beforeEach(async ({ page }) => {
  checkConsole = watchConsole(page);
  await page.clock.setFixedTime(data.NOW);
});
test.afterEach(() => checkConsole());

/** A laptop's row (a phone) or its link in the table (a laptop) on the home and Laptops tabs, saying its state in data-state. */
const laptop = (page: Page, host: { id: string }) =>
  page.locator(`a[href="/laptop/?id=${host.id}"][data-state]`).filter({ visible: true }).first();
/** The first link to an address that shows. */
const shownLink = (page: Page, href: string) => linkTo(page, href).filter({ visible: true }).first();
const errorRetry = (page: Page) => page.getByTestId("error").first().getByRole("button");
const loading = (page: Page) => page.getByRole("main").getByRole("status").first();

/** The price, its own output between − and +. */
const price = (page: Page) => region(page, "price-title").locator("output[aria-live]");
const save = (page: Page) => page.getByTestId("save");
const setup = (page: Page) => page.locator('a[href$="/v1/agent-releases/latest/setup"]');
/** What the owner will earn, as the link's form says it. */
const earn = (page: Page) => page.getByTestId("earn");
const approve = (page: Page) => region(page, "approve-title").locator('button[type="submit"]');

const open = async (page: Page, path: string, overrides: Record<string, Answer> = {}) => {
  await fakeApi(page, api(overrides));
  await signIn(page, "asha", path);
};

test.describe("the Hosting tab", () => {
  test("with a running laptop and a paused one", async ({ page }, info) => {
    await open(page, "/");
    const week = region(page, "week-title");
    await expect(week).toBeVisible();
    // The days' bars on a phone, the weeks' on a laptop.
    await expect(week.getByRole("list")).toBeVisible();
    if (onPhone(info)) {
      await expect(week).toContainText(words("in total"));
    } else {
      // The laptop's home (ADR 0058): pending, the next payout, 8 weeks, the demand, the score and the payouts.
      await expect(week).toContainText(words("in total"));
      await expect(shownLink(page, "/payouts/")).toBeVisible();
      await expect(region(page, "demand-title")).toContainText(
        words(
          `asked for a GPU like this ${hosting.demand.asked} times, most around 8 pm; ${hosting.demand.unmet} found no host free`,
        ),
      );
      await expect(region(page, "score-title")).toBeVisible();
      await expect(region(page, "recent-payouts-title")).toBeVisible();
      await expect(region(page, "help-title")).toBeVisible();
    }
    const rog = laptop(page, hosting.hostRunning);
    await expect(rog).toHaveAttribute("data-state", "running");
    // On a laptop the earning is in the machine's row of the table, beside the link into it.
    const row = (host: hosting.Host) =>
      onPhone(info) ? laptop(page, host) : page.locator("tr", { has: laptop(page, host) });
    await expect(row(hosting.hostRunning)).toContainText("₹2.59");
    await expect(laptop(page, hosting.hostPaused)).toHaveAttribute("data-state", "paused");
    await expect(row(hosting.hostPaused)).toContainText(words("until 6 pm"));
    await expect(shownLink(page, "/add/")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "hosting");
  });

  test("a laptop is switched off and on from its card: paused until it's back on, then resumed", async ({
    page,
  }) => {
    let current: hosting.Host = hosting.hostIdle;
    let paused: unknown = null;
    await open(page, "/", {
      "/v1/hosts/[^/]+/pause": (_call: number, request: Request) => {
        paused = request.postDataJSON();
        current = { ...hosting.hostIdle, paused: true, pausedUntil: null };
        return { json: current };
      },
      "/v1/hosts/[^/]+/resume": () => {
        current = { ...hosting.hostIdle, paused: false, pausedUntil: null };
        return { json: current };
      },
      "/v1/hosts": () => ({ json: { hosts: [current] } }),
    });
    const takes = page.getByRole("switch");
    await expect(takes).toBeChecked();
    await takes.click();
    await expect(takes).not.toBeChecked();
    expect(paused).toEqual({ until: null });
    await takes.click();
    await expect(takes).toBeChecked();
    await expectAccessible(page);
  });

  test("with none of the states hidden: offline, update needed, idle and waiting for checks", async ({
    page,
  }, info) => {
    await open(page, "/", {
      "/v1/hosts": {
        json: {
          hosts: [
            hosting.hostIdle,
            hosting.hostOffline,
            hosting.hostUpdate,
            { ...hosting.hostNew, listing: hosting.hostIdle.listing },
          ],
        },
      },
    });
    await expect(laptop(page, hosting.hostIdle)).toHaveAttribute("data-state", "idle");
    await expect(laptop(page, hosting.hostOffline)).toHaveAttribute("data-state", "offline");
    // On a phone each row says what it can't do yet, in words; on a laptop the table's status says which state.
    const rowOf = (host: { id: string }) =>
      onPhone(info) ? laptop(page, host) : page.locator("tr", { has: laptop(page, host) });
    await expect(rowOf(hosting.hostIdle)).toContainText(words("RTX 4080 Laptop · 12 GB"));
    await expect(rowOf(hosting.hostUpdate)).toContainText(
      words(onPhone(info) ? "Update the host app to get work" : "Update needed"),
    );
    await expect(rowOf(hosting.hostNew)).toContainText(
      words(onPhone(info) ? "waiting for our checks" : "Checking"),
    );
    await expectAccessible(page);
    await capture(page, info, "hosting-states");
  });

  test("with no laptops: what hosting is, and the one step", async ({ page }, info) => {
    await open(page, "/", {
      "/v1/hosts": { json: hosting.noHosts },
      "/v1/earnings": { json: hosting.noEarnings },
    });
    await expect(region(page, "pitch-title")).toBeVisible();
    await expect(shownLink(page, "/add/")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "hosting-empty");
  });

  test("loading, then an error with a retry", async ({ page }, info) => {
    await open(page, "/", { "/v1/hosts": "hold", "/v1/earnings": "hold" });
    await expect(loading(page)).toBeAttached();
    await expectAccessible(page);
    await capture(page, info, "hosting-loading");
    await page.unrouteAll({ behavior: "ignoreErrors" });
    await fakeApi(page, api({ "/v1/hosts": { status: 503 }, "/v1/earnings": { status: 503 } }));
    await page.reload();
    await expect(errorRetry(page)).toBeVisible({ timeout: 15_000 });
    await expectAccessible(page);
    await capture(page, info, "hosting-error");
  });

  test("with stale figures after a failed refresh", async ({ page }, info) => {
    let failures = 0;
    await open(page, "/", {
      "/v1/hosts": (call) => {
        if (call === 1) {
          return { json: hosting.hosts };
        }
        failures++;
        return { status: 503 };
      },
    });
    await expect.poll(() => failures, { timeout: 30_000 }).toBeGreaterThan(0);
    await expect(page.getByTestId("stale")).toHaveCount(1);
    await expect(laptop(page, hosting.hostRunning)).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "hosting-stale");
  });
});

test.describe("one laptop", () => {
  const at = (host: hosting.Host) => `/laptop/?id=${host.id}`;

  test("running a session: what it's earned so far, its temperature against the limit", async ({
    page,
  }, info) => {
    await open(page, at(hosting.hostRunning));
    await expect(page.getByRole("heading", { level: 1 })).toHaveText(hosting.hostRunning.name);
    await expect(page.getByTestId("machine-chip")).toHaveAttribute("data-state", "running");
    // What 23 renters rated it, as a figure and never who (ADR 0028).
    // A screen reader hears "Rated 4.6 out of 5 from 20+ ratings"; the screen shows the star, 4.6 and the count.
    await expect(page.getByText(words(/4\.6 out of 5 from 20\+ ratings/)).first()).toBeVisible();
    await expect(page.getByText(words("No ratings yet"))).toHaveCount(0);
    // Its card: five rows of stars and the tags tapped most, each rounded down to fives, never one renter's.
    const ratings = region(page, "ratings-title");
    await expect(ratings.getByRole("listitem").filter({ has: page.locator(".sr-only") })).toHaveCount(5);
    await expect(ratings.locator("li[data-tag]")).toHaveCount(3);
    await expect(ratings.locator('li[data-tag="fast"]')).toContainText("10+");
    await expect(page.getByText(words("RTX 4080 Laptop · 12 GB"))).toBeVisible();
    await expect(page.getByText(words(/^69°C of 85°C limit · 93% busy/))).toBeVisible();
    await expect(region(page, "right-now")).toHaveAttribute("data-state", "running");
    await expect(region(page, "right-now")).toContainText(words("earned so far · you keep 80%"));
    // How much of the owner's upload a job may use (ADR 0038): half of what the host app measured.
    await expect(page.getByText(words("Jobs use at most 25 Mbit/s of your upload."))).toBeVisible();
    await expect(linkTo(page, `/laptop/price/?id=${hosting.hostRunning.id}`)).toContainText(
      words("₹10.80 an hour · stops above 85°C"),
    );
    await expect(page.getByTestId("pause")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "machine-running");
  });

  test("how reliable it has been, in a word, and what lowers it", async ({ page }, info) => {
    await open(page, at(hosting.hostRunning));
    const reliability = page.getByTestId("reliability");
    await expect(reliability).toHaveAttribute("data-state", "good");
    await expect(page.getByTestId("lowers")).toHaveCount(0);
    await page.goto(at(hosting.hostOffline));
    await expect(reliability).toHaveAttribute("data-state", "fair");
    // What lowers it, in plain sentences: the words are the point.
    const lowers = page.getByTestId("lowers");
    await expect(lowers).toContainText(words("2 sessions lost in the last 30 days"));
    await expect(lowers).toContainText(words("1 failed self-test in the last 30 days"));
    await expect(lowers).toContainText(words("Renters' reports counted against it"));
    await page.goto(at(hosting.hostNew));
    await expect(reliability).toHaveAttribute("data-state", "new");
    await expectAccessible(page);
    await capture(page, info, "machine-reliability");
  });

  test("Run self-test: each check shows as it arrives, then the result", async ({ page }, info) => {
    let reads = 0;
    let started = 0;
    await open(page, at(hosting.hostIdle), {
      "/v1/hosts/[^/]+/self-test": () => {
        reads += 1;
        // Before the press: never run. After it: nothing yet, then half way, then done.
        return {
          json:
            started === 0
              ? hosting.selfTestNever
              : reads < 3
                ? hosting.selfTestStarted
                : reads < 5
                  ? hosting.selfTestHalfWay
                  : hosting.selfTestPassed,
        };
      },
      "/v1/hosts/[^/]+/self-tests": () => {
        started += 1;
        return { json: hosting.selfTestStarted, status: 202 };
      },
    });
    const panel = page.getByTestId("self-test");
    await expect(panel).toHaveAttribute("data-state", "never");
    await expect(panel.getByTestId("why")).toContainText(String(hosting.selfTestNever.perDay));
    await expectAccessible(page);
    await capture(page, info, "machine-self-test");

    await panel.getByTestId("run").click();
    await expect(panel.getByRole("list").getByRole("listitem")).toHaveCount(12);
    await expect(panel.getByTestId("run")).toBeDisabled();
    await expect(panel).toHaveAttribute("data-state", "running");
    await expectAccessible(page);
    await capture(page, info, "machine-self-test-running");
    await expect(panel).toHaveAttribute("data-state", "passed", { timeout: 15_000 });
    await expect(panel.getByTestId("run")).toBeEnabled();
    await expect(panel.locator('li[data-state="passed"]')).toHaveCount(12);
    await expectAccessible(page);
    await capture(page, info, "machine-self-test-passed");
  });

  test("Run self-test says why it can't: offline, busy, the day's six used up, and a refusal", async ({
    page,
  }, info) => {
    const answers: Record<string, unknown> = {
      offline: hosting.selfTestOffline,
      busy: hosting.selfTestBusy,
      limit: hosting.selfTestLimit,
    };
    let which = "offline";
    await open(page, at(hosting.hostIdle), {
      "/v1/hosts/[^/]+/self-test": () => ({ json: answers[which] }),
      "/v1/hosts/[^/]+/self-tests": { status: 409, problem: "host-offline" },
    });
    // Why not, in the server's words.
    const panel = page.getByTestId("self-test");
    await expect(panel.getByTestId("run")).toBeDisabled();
    await expect(panel.getByTestId("why")).toHaveText(hosting.selfTestOffline.whyNot.message);
    await capture(page, info, "machine-self-test-offline");
    which = "busy";
    await page.reload();
    await expect(panel.getByTestId("why")).toHaveText(hosting.selfTestBusy.whyNot.message);
    which = "limit";
    await page.reload();
    await expect(panel.getByTestId("why")).toHaveText(hosting.selfTestLimit.whyNot.message);
    await expect(panel.getByRole("list")).toBeVisible();
    await expectAccessible(page);
  });

  test("Run self-test: a failure says what the check found", async ({ page }, info) => {
    await open(page, at(hosting.hostIdle), {
      "/v1/hosts/[^/]+/self-test": { json: hosting.selfTestFailed },
    });
    const panel = page.getByTestId("self-test");
    await expect(panel).toHaveAttribute("data-state", "failed");
    // What the failed check found, in full.
    await expect(panel.locator('li[data-state="failed"]')).toContainText(
      hosting.selfTestFailed.run.checks.find((check) => !check.passed)!.detail,
    );
    await expectAccessible(page);
    await capture(page, info, "machine-self-test-failed");
  });

  test("Run self-test: loading", async ({ page }, info) => {
    await open(page, at(hosting.hostIdle), { "/v1/hosts/[^/]+/self-test": "hold" });
    await expect(page.getByTestId("self-test").getByRole("status")).toBeVisible();
    await capture(page, info, "machine-self-test-loading");
  });

  test("Run self-test: an error, with a retry", async ({ page }, info) => {
    await open(page, at(hosting.hostIdle), { "/v1/hosts/[^/]+/self-test": { status: 500 } });
    const panel = page.getByTestId("self-test");
    await expect(panel.getByTestId("error").getByRole("button")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "machine-self-test-error");
  });

  test("idle, with nothing to show under Right now", async ({ page }, info) => {
    await open(page, at(hosting.hostIdle));
    await expect(region(page, "right-now")).toHaveAttribute("data-state", "idle");
    await expectAccessible(page);
    await capture(page, info, "machine-idle");
  });

  test("paused: when it ends, and Resume", async ({ page }, info) => {
    await open(page, at(hosting.hostPaused));
    // Too few ratings to show an average: in the card, and in a phone's summary.
    await expect(page.getByText(words("No ratings yet"))).toHaveCount(onPhone(info) ? 2 : 1);
    await expect(region(page, "ratings-title").locator("li")).toHaveCount(0);
    // No speed check has reached the server yet for this one.
    await expect(page.getByText(words(/Jobs use a little of your upload/))).toBeVisible();
    // Until when, and what happens to a running session: the words are the point.
    await expect(
      page.getByText(words(/Paused until 6 pm\. A session that's running finishes first\./)),
    ).toBeVisible();
    await expect(page.getByTestId("resume")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "machine-paused");
  });

  test("offline, and one whose host app needs an update", async ({ page }, info) => {
    await open(page, at(hosting.hostOffline));
    await expect(page.getByTestId("machine-chip")).toHaveAttribute("data-state", "offline");
    await expect(page.getByText(words(/^Offline · last seen/))).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "machine-offline");
    await page.goto(at(hosting.hostUpdate));
    await expect(page.getByTestId("machine-chip")).toHaveAttribute("data-state", "update");
    await expectAccessible(page);
    await capture(page, info, "machine-update");
  });

  test("pausing: a choice of how long, then the laptop is paused", async ({ page }, info) => {
    let body: unknown = null;
    // The server remembers: a read after the pause (a refetch, a refocus) says it's paused too.
    let current: hosting.Host = hosting.hostIdle;
    await open(page, at(hosting.hostIdle), {
      "/v1/hosts/[^/]+/pause": (_call, request) => {
        body = request.postDataJSON();
        current = { ...hosting.hostIdle, paused: true, pausedUntil: (body as { until: string }).until };
        return { json: current };
      },
      "/v1/hosts/[^/]+": () => ({ json: current }),
    });
    await page.getByTestId("pause").click();
    await expect(page.locator('[name="pause"]').first()).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "machine-pause-choices");
    await page.locator('[name="pause"][value="tonight"]').check();
    await page.getByTestId("pause").click();
    await expect(page.getByTestId("resume")).toBeVisible();
    await expect(page.getByText(words(/Paused until 6 pm/))).toBeVisible();
    expect(body).toEqual({ until: "2026-10-07T12:30:00.000Z" });
  });

  test("resuming", async ({ page }) => {
    let current: hosting.Host = hosting.hostPaused;
    await open(page, at(hosting.hostPaused), {
      "/v1/hosts/[^/]+/resume": () => {
        current = { ...hosting.hostPaused, paused: false, pausedUntil: null };
        return { json: current };
      },
      "/v1/hosts/[^/]+": () => ({ json: current }),
    });
    await page.getByTestId("resume").click();
    await expect(page.getByTestId("pause")).toBeVisible();
  });

  test("renaming, and removing, which asks first in a sheet that names it", async ({ page }, info) => {
    let removed = false;
    await open(page, at(hosting.hostIdle), {
      "/v1/hosts": () => ({ json: removed ? hosting.noHosts : { hosts: [hosting.hostIdle] } }),
      "/v1/hosts/[^/]+": (_call, request) => {
        if (request.method() === "DELETE") {
          removed = true;
          return { json: {}, status: 204 };
        }
        if (request.method() === "PATCH") {
          return { json: { ...hosting.hostIdle, name: (request.postDataJSON() as { name: string }).name } };
        }
        return { json: hosting.hostIdle };
      },
    });
    const renamed = "Desk PC";
    const name = page.locator('[name="name"]');
    await page.getByTestId("manage").click();
    await expect(name).toHaveValue(hosting.hostIdle.name);
    await expectAccessible(page);
    await capture(page, info, "machine-manage");
    await name.fill(renamed);
    await page.locator("form").filter({ has: name }).locator('button[type="submit"]').click();
    await expect(page.getByRole("heading", { level: 1 })).toHaveText(renamed);
    await page.getByTestId("remove").click();
    // The sheet names the laptop it removes.
    await expect(page.getByRole("dialog")).toContainText(renamed);
    await expectAccessible(page);
    await capture(page, info, "machine-remove");
    await page.getByRole("dialog").getByTestId("confirm").click();
    await expect(page).toHaveURL(`${HOST_URL}/`);
  });

  test("removing one that's running a session is refused, in words", async ({ page }, info) => {
    await open(page, at(hosting.hostRunning), {
      "/v1/hosts/[^/]+": (_call, request) =>
        request.method() === "DELETE" ? { status: 409, problem: "host-busy" } : { json: hosting.hostRunning },
    });
    await page.getByTestId("manage").click();
    await page.getByTestId("remove").click();
    await page.getByRole("dialog").getByTestId("confirm").click();
    await expect(page.getByRole("alert")).toContainText(
      words("This laptop is running a session, so that waits until it ends."),
    );
    await expectAccessible(page);
    await capture(page, info, "machine-remove-busy");
  });

  test("loading, an error with a retry, and one that was removed", async ({ page }, info) => {
    await open(page, at(hosting.hostIdle), { "/v1/hosts/[^/]+": "hold" });
    await expect(loading(page)).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "machine-loading");
    await page.unrouteAll({ behavior: "ignoreErrors" });
    await fakeApi(page, api({ "/v1/hosts/[^/]+": { status: 503 } }));
    await page.reload();
    await expect(errorRetry(page)).toBeVisible({ timeout: 15_000 });
    await expectAccessible(page);
    await capture(page, info, "machine-error");
    await page.unrouteAll({ behavior: "ignoreErrors" });
    await fakeApi(page, api({ "/v1/hosts/[^/]+": { status: 410, problem: "host-removed" } }));
    await page.reload();
    await expect(page.getByTestId("empty")).toBeVisible({ timeout: 15_000 });
    await expectAccessible(page);
  });
});

test.describe("price and limits", () => {
  const at = (host: hosting.Host) => `/laptop/price/?id=${host.id}`;

  test("the price in ₹0.60 steps, what you keep, the range others charge, the limits", async ({
    page,
  }, info) => {
    await open(page, at(hosting.hostRunning));
    await expect(price(page)).toContainText("₹10.80");
    // What the owner keeps, the fee and what renters pay: money, word for word.
    await expect(page.getByText(words(/^You keep₹8\.64 an hour/))).toBeVisible();
    // No GST is charged yet, so renters pay the price itself (ADR 0039).
    await expect(page.getByText(words(/^Renters pay₹10\.80 an hour/))).toBeVisible();
    await expect(page.getByText(words(/Platform fee \(20%\)₹2\.16/))).toBeVisible();
    await expect(page.getByText(words(/Other RTX 4080 Laptops charge ₹9\.00–12\.00 an hour/))).toBeVisible();
    await expect(page.locator('input[type="range"]')).toHaveValue("85");
    await expect(page.locator('[name="keepFree"]')).toHaveValue("20");
    await expect(page.getByText(words(/One runs at a time, so your laptop stays usable/))).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "price");
  });

  test("stepping the price, and saving it", async ({ page }) => {
    let body: unknown = null;
    await open(page, at(hosting.hostRunning), {
      "/v1/hosts/[^/]+/listing": (_call, request) => {
        body = request.postDataJSON();
        return { json: body };
      },
    });
    await page.getByTestId("raise").click();
    await page.getByTestId("raise").click();
    await expect(price(page)).toContainText("₹12.00");
    await expect(page.getByText(words(/^You keep₹9\.60 an hour/))).toBeVisible();
    await save(page).click();
    await expect(page).toHaveURL(/\/laptop\/\?id=/);
    expect(body).toEqual({
      pricePerHour: 1_200,
      gpuTempCapC: 85,

      keepFreeGb: 20,
    });
  });

  test("a disk to keep free that's out of range is said in words", async ({ page }, info) => {
    await open(page, at(hosting.hostRunning));
    await page.locator('[name="keepFree"]').fill("5");
    await expect(page.locator('[name="keepFree"]')).toHaveAttribute("aria-invalid", "true");
    await expect(save(page)).toBeDisabled();
    await expectAccessible(page);
    await capture(page, info, "price-invalid");
  });

  test("with too few others to compare, the usual range for its GPU", async ({ page }, info) => {
    await open(page, at(hosting.hostRunning), {
      "/v1/hosts/[^/]+/price-band": { json: hosting.priceBandDefault },
    });
    await expect(
      page.getByText(words(/Hosts with a GPU like yours usually charge ₹7\.20–12\.00 an hour/)),
    ).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "price-default-band");
  });

  test("a refusal from the server is said in words", async ({ page }) => {
    await open(page, at(hosting.hostRunning), {
      "/v1/hosts/[^/]+/listing": { status: 410, problem: "host-removed" },
    });
    await save(page).click();
    await expect(page.getByRole("alert")).toContainText(words("This laptop was removed."));
  });
});

test.describe("sessions it ran", () => {
  const at = (host: hosting.Host) => `/sessions/?id=${host.id}`;

  test("what ran, how long, what it earned and how it ended, never who for", async ({ page }, info) => {
    await open(page, at(hosting.hostRunning));
    const rows = page.getByRole("main").locator("tr[data-state]");
    await expect(rows.first()).toContainText(words("Fine-tuning"));
    await expect(rows.first()).toContainText(words("18 min"));
    await expect(rows.first()).toHaveAttribute("data-state", "running");
    // What was given back for lost time: money, word for word.
    await expect(page.locator('tr[data-state="lost"]')).toContainText(words("Lost, ₹0.57 given back"));
    await expect(page.locator('tr[data-state="failed"]')).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "host-sessions");
  });

  test("nothing yet, loading, and an error with a retry", async ({ page }, info) => {
    await open(page, at(hosting.hostIdle), {
      "/v1/hosts/[^/]+/sessions": { json: { sessions: [], nextCursor: null } },
    });
    await expect(page.getByTestId("empty")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "host-sessions-empty");
    await page.unrouteAll({ behavior: "ignoreErrors" });
    await fakeApi(page, api({ "/v1/hosts/[^/]+/sessions": "hold" }));
    await page.reload();
    await expect(loading(page)).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "host-sessions-loading");
    await page.unrouteAll({ behavior: "ignoreErrors" });
    await fakeApi(page, api({ "/v1/hosts/[^/]+/sessions": { status: 503 } }));
    await page.reload();
    await expect(errorRetry(page)).toBeVisible({ timeout: 15_000 });
    await expectAccessible(page);
    await capture(page, info, "host-sessions-error");
  });
});

test.describe("earnings", () => {
  test("the totals, then every credit and giveback, newest first", async ({ page }, info) => {
    await open(page, "/earnings/");
    // When payouts come: the words are the point.
    await expect(
      page.getByText(words("Paid to your UPI ID every Monday, 7 days after each session.")),
    ).toBeVisible();
    await expect(region(page, "weeks-title").getByRole("list")).toBeVisible();
    await expect(page.getByTestId("totals")).toBeVisible();
    await expect(page.locator('tr[data-kind="lost_minutes_refunded"]').first()).toBeVisible();
    await expect(region(page, "each-title").getByRole("list")).toContainText(
      words(`${hosting.GONE.name} (removed)`),
    );
    await expectAccessible(page);
    await capture(page, info, "earnings");
  });

  test("a refund to a renter is a line of its own, and a held session says so", async ({ page }, info) => {
    await open(page, "/earnings/", { "/v1/earnings": { json: hosting.withReportRefund() } });
    const refund = page.locator('tr[data-kind="refunded_to_renter"]');
    await expect(refund).toHaveCount(1);
    // Only the host's part of the refund: the platform's commission was spent first.
    await expect(refund).toContainText(
      words(`Taken back −₹0.${String(trust.REFUND_SPLIT.fromHost).padStart(2, "0")}`),
    );
    await expect(refund).not.toHaveAttribute("data-held");
    const held = page.locator("tr[data-held]");
    await expect(held.first()).toContainText(words("Held from payout while a report is open"));
    // Never who reported it, or why.
    await expect(page.locator("main")).not.toContainText(words(/Ravi|wrong output/i));
    await expectAccessible(page);
    await capture(page, info, "earnings-refund");
  });

  test("nothing earned yet, loading, and an error with a retry", async ({ page }, info) => {
    await open(page, "/earnings/", { "/v1/earnings": { json: hosting.noEarnings } });
    await expect(page.getByTestId("empty")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "earnings-empty");
    await page.unrouteAll({ behavior: "ignoreErrors" });
    await fakeApi(page, api({ "/v1/earnings": "hold" }));
    await page.reload();
    await expect(loading(page)).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "earnings-loading");
    await page.unrouteAll({ behavior: "ignoreErrors" });
    await fakeApi(page, api({ "/v1/earnings": { status: 503 } }));
    await page.reload();
    await expect(errorRetry(page)).toBeVisible({ timeout: 15_000 });
    await expectAccessible(page);
    await capture(page, info, "earnings-error");
  });
});

test.describe("payouts", () => {
  test("their own tab: available, pending, the next payout, every payout and the statement", async ({
    page,
  }, info) => {
    await open(page, "/payouts/");
    await expect(region(page, "payouts-title")).toBeVisible();
    await expect(region(page, "payout-history-title").locator('tr[data-state="failed"]')).toBeVisible();
    await expect(region(page, "where-title")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "payouts");
  });

  test("say why a host can't be paid yet, and where to fix it", async ({ page }, info) => {
    await open(page, "/payouts/", { "/v1/payouts/summary": { json: payouts.summaryNoPan } });
    // What's missing and where to fix it, in words.
    await expect(page.getByText(words("Add your PAN and a UPI ID to be paid."))).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "earnings-payouts-blocked");
  });

  test("payout details: a PAN first, then a UPI ID checked with the bank's name, then used", async ({
    page,
  }, info) => {
    await open(page, "/payout-details/", { "/v1/payout-details": { json: payouts.detailsNew } });
    await expect(page.locator('[name="pan"]')).toBeVisible();
    await expect(page.locator('[name="vpa"]')).toBeDisabled();
    await expectAccessible(page);
    await capture(page, info, "payout-details-new");

    await page.unrouteAll({ behavior: "ignoreErrors" });
    await fakeApi(page, api({ "/v1/payout-details": { json: payouts.detailsChecked } }));
    await page.reload();
    // The name the bank gave for the UPI ID.
    await expect(region(page, "upi-title").getByRole("status")).toContainText(
      payouts.detailsChecked.latestCheck!.registeredName!,
    );
    await expect(page.getByTestId("use-upi")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "payout-details-checked");

    await page.unrouteAll({ behavior: "ignoreErrors" });
    await fakeApi(page, api({ "/v1/payout-details": { json: payouts.detailsHeld } }));
    await page.reload();
    // Why the next payout waits: the words are the point.
    await expect(
      page.getByText(words(/Your payout UPI ID was changed\. No payout goes to it before/)),
    ).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "payout-details-held");
  });

  test("payout details: loading and an error with a retry", async ({ page }, info) => {
    await open(page, "/payout-details/", { "/v1/payout-details": "hold" });
    await expect(loading(page)).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "payout-details-loading");
    await page.unrouteAll({ behavior: "ignoreErrors" });
    await fakeApi(page, api({ "/v1/payout-details": { status: 503 } }));
    await page.reload();
    await expect(errorRetry(page)).toBeVisible({ timeout: 15_000 });
    await expectAccessible(page);
    await capture(page, info, "payout-details-error");
  });
});

test.describe("adding a laptop", () => {
  test("is a download and an approval, never a code", async ({ page }, info) => {
    await open(page, "/add/");
    // The three steps, a download and an approval, never a code: the words are the point.
    await expect(page.getByTestId("steps").getByRole("listitem")).toHaveText([
      words(/Download the IdleO app for Windows/),
      words(/Open it: it sets everything up/),
      words(/Approve the link in your browser/),
    ]);
    // No release yet, so there's no download to offer.
    await expect(page.getByTestId("coming-soon")).toBeVisible();
    await expect(setup(page)).toHaveCount(0);
    await expect(region(page, "needs-title").getByRole("definition")).toHaveText([
      words(HOST_WINDOWS),
      words(HOST_CARD),
      words("At least 60 GB free"),
    ]);
    await expect(page.getByTestId("smaller-cards")).toContainText(
      words("₹2.40–4.20 for 4 GB, ₹3.60–6.60 for 6 GB"),
    );
    await expect(page.getByText(words("idleo-agent link"))).toBeVisible();
    await expect(page.getByText(words(/enrolment code|one-time code|countdown/i))).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "add-download");
  });

  test("offers the Windows app with its version and size once it's released", async ({ page }, info) => {
    await open(page, "/add/", { "/v1/agent-releases/latest": { json: hosting.latestRelease } });
    await expect(setup(page)).toBeVisible();
    await expect(page.getByText(words("v0.2.0 · 6.8 MB"))).toBeVisible();
    await expect(page.getByTestId("coming-soon")).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "add-download-released");
  });
});

test.describe("linking a laptop", () => {
  const at = `/link/${hosting.LINK_ID}/`;

  test("asks which laptop, with the price already there", async ({ page }, info) => {
    await open(page, at);
    await expect(region(page, "asking-title")).toBeVisible();
    await expect(page.getByText(hosting.hostLink.machineName, { exact: true }).first()).toBeVisible();
    await expect(page.getByText(words("RTX 4080 Laptop · 12 GB"))).toBeVisible();
    await expect(page.getByText(words(/Expires in 09:/))).toBeVisible();
    await expect(page.locator('[name="name"]')).toHaveValue(hosting.hostLink.machineName);
    // 16 paise a minute is ₹9.60 an hour; the owner keeps 80% of it.
    await expect(earn(page)).toContainText(words("₹7.68 an hour (renters pay ₹9.60)"));
    await expectAccessible(page);
    await capture(page, info, "link-pending");
  });

  test("one click approves with the name and the price, and says new laptops are checked", async ({
    page,
  }, info) => {
    let body: unknown = null;
    await open(page, at, {
      "/v1/host-links/[^/]+/approve": (_call, request) => {
        body = request.postDataJSON();
        return { json: hosting.hostLinkApproved };
      },
    });
    await approve(page).click();
    await expect(region(page, "linked-title")).toBeVisible();
    expect(body).toEqual({
      name: "ASUS ROG Strix",
      pricePerHour: 960,
      gpuTempCapC: 85,
      keepFreeGb: 20,
    });
    await expect(page.getByText(words(/We check every new laptop first/))).toBeVisible();
    await expect(linkTo(region(page, "linked-title"), `/laptop/?id=${hosting.hostNew.id}`)).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "link-approved");
  });

  test("the price can be changed first, in the form a laptop has", async ({ page }, info) => {
    let body: { pricePerHour?: number } = {};
    await open(page, at, {
      "/v1/host-links/[^/]+/approve": (_call, request) => {
        body = request.postDataJSON() as typeof body;
        return { json: hosting.hostLinkApproved };
      },
    });
    await region(page, "approve-title").locator("button[aria-expanded]").click();
    await page.getByTestId("raise").click();
    await expect(earn(page)).toContainText(words("₹8.16 an hour (renters pay ₹10.20)"));
    await expectAccessible(page);
    await capture(page, info, "link-change");
    await approve(page).click();
    await expect(region(page, "linked-title")).toBeVisible();
    expect(body.pricePerHour).toBe(1_020);
  });

  test("'This isn't my laptop' denies it", async ({ page }, info) => {
    await open(page, at, {
      "/v1/host-links/[^/]+/deny": { json: { ...hosting.hostLink, state: "denied" } },
    });
    await page.getByTestId("deny").click();
    await expect(page.getByTestId("denied")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "link-denied");
  });

  test("an expired link says so and where to start again", async ({ page }, info) => {
    await open(page, at, { "/v1/host-links/[^/]+": { json: { ...hosting.hostLink, state: "expired" } } });
    // What to do next, in words.
    await expect(page.getByTestId("expired")).toContainText(words("Start again from the app on your laptop"));
    await expect(approve(page)).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "link-expired");
  });

  test("a link that isn't there is said plainly", async ({ page }, info) => {
    await open(page, at, { "/v1/host-links/[^/]+": { status: 404, problem: "not-found" } });
    await expect(page.getByTestId("missing")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "link-missing");
  });

  test("while it loads, then an error with a retry", async ({ page }, info) => {
    await open(page, at, { "/v1/host-links/[^/]+": "hold" });
    await expect(page.getByRole("status").first()).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "link-loading");
    await page.unrouteAll({ behavior: "ignoreErrors" });
    await fakeApi(page, api({ "/v1/host-links/[^/]+": { status: 503 } }));
    await page.reload();
    await expect(errorRetry(page)).toBeVisible({ timeout: 15_000 });
    await expectAccessible(page);
    await capture(page, info, "link-error");
  });
});

test.describe("the host site's other tabs (ADR 0058)", () => {
  test("Laptops: every laptop and Add a laptop", async ({ page }, info) => {
    await open(page, "/laptops/");
    await expect(laptop(page, hosting.hostRunning)).toBeVisible();
    await expect(laptop(page, hosting.hostPaused)).toHaveAttribute("data-state", "paused");
    // A row of the table on a laptop, the laptop's own link on a phone.
    const paused = onPhone(info)
      ? laptop(page, hosting.hostPaused)
      : page.locator("tr", { has: laptop(page, hosting.hostPaused) });
    await expect(paused).toContainText(words("until 6 pm"));
    await expect(
      page.getByRole("navigation").locator('a[href="/laptops/"]').filter({ visible: true }).first(),
    ).toHaveAttribute("aria-current", "page");
    await expectAccessible(page);
    await capture(page, info, "laptops");
  });

  test("Laptops, with none: what hosting is, and the one step to start", async ({ page }, info) => {
    await open(page, "/laptops/", { "/v1/hosts": { json: hosting.noHosts } });
    await expect(shownLink(page, "/add/")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "laptops-empty");
  });

  test("Help: the Windows app, what to do when something's wrong, and the notices", async ({
    page,
  }, info) => {
    await open(page, "/help/");
    await expect(region(page, "app-title")).toBeVisible();
    await expect(
      region(page, "trouble-title").locator('a[href$="/help/virtualization/other/"]'),
    ).toBeVisible();
    await expect(region(page, "notices-title")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "host-help");
  });
});
