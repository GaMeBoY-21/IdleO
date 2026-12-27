import { expect, test, type Page } from "@playwright/test";
import * as data from "./fixtures";
import * as hosting from "./fixtures-hosting";
import * as payouts from "./fixtures-payouts";
import { hostingApi } from "./hosting-api";
import { HOST_URL } from "./sites";
import {
  capture,
  expectAccessible,
  fakeApi,
  linkTo,
  region,
  signIn,
  watchConsole,
  words,
  type Answer,
} from "./support";

/**
 * One account, two sides (ADR 0058): a site whose side the account hasn't unlocked says so, takes a code, and leads to
 * the other site; never a dead end. The API answers from fixtures.
 */
let checkConsole: () => void;
test.beforeEach(async ({ page }) => {
  checkConsole = watchConsole(page);
  await page.clock.setFixedTime(data.NOW);
});
test.afterEach(() => checkConsole());

function api(
  unlocked: ("renting" | "hosting")[],
  overrides: Record<string, Answer> = {},
): Record<string, Answer> {
  // The account as the server has it: both sides once a code has unlocked the other.
  let now = unlocked;
  return {
    "/v1/me/activate": () => {
      now = ["renting", "hosting"];
      return { json: data.me(undefined, undefined, now) };
    },
    "/v1/me": () => ({ json: data.me(undefined, undefined, now) }),
    "/v1/templates": { json: data.templates },
    "/v1/wallet": { json: data.asha.wallet },
    "/v1/sessions": { json: data.sessionsPage(data.asha.sessions) },
    ...hostingApi(),
    ...overrides,
  };
}

const unlockOn = async (page: Page, site: string, unlocked: ("renting" | "hosting")[]) => {
  await fakeApi(page, api(unlocked));
  await signIn(page, "asha", "/", site);
};

test("the host site, for an account that can only rent, says so and takes a code", async ({ page }, info) => {
  await unlockOn(page, HOST_URL, ["renting"]);
  const unlock = region(page, "unlock-title");
  await expect(unlock).toBeVisible();
  await expect(page.getByTestId("invite-code")).toBeVisible();
  // The renter app, one link away: never a dead end.
  await expect(unlock.locator("p a")).toHaveAttribute("href", /\/$/);
  await expectAccessible(page);
  await capture(page, info, "hosting-locked");

  await page.getByTestId("invite-code").fill("IDLE7K2Q9XMD");
  await page.getByTestId("use-code").click();
  await expect(unlock).toHaveCount(0);
});

test("the renter app, for an account that can only host, says so the other way round", async ({
  page,
}, info) => {
  await unlockOn(page, "", ["hosting"]);
  await expect(region(page, "unlock-title")).toBeVisible();
  await expect(page.getByTestId("use-code")).toBeVisible();
  await expect(linkTo(region(page, "unlock-title"), `${HOST_URL}/`)).toBeVisible();
  await expectAccessible(page);
  await capture(page, info, "renting-locked");
});

test("a short code is caught before it's sent", async ({ page }) => {
  await unlockOn(page, HOST_URL, ["renting"]);
  await page.getByTestId("invite-code").fill("IDLE7K");
  await page.getByTestId("use-code").click();
  await expect(page.getByTestId("invite-code")).toHaveAttribute("aria-invalid", "true");
});

test("a new renter's Home has the getting-started checklist, the test job next", async ({ page }, info) => {
  await fakeApi(page, api(["renting", "hosting"], { "/v1/sessions": { json: data.sessionsPage([]) } }));
  await signIn(page, "asha");
  const checklist = region(page, "first-run-title");
  await expect(checklist).toContainText(words("2 of 3 done"));
  await expect(linkTo(checklist, "/browse/?service=diagnostics&template=cuda-smoke-test")).toBeVisible();
  await expectAccessible(page);
  await capture(page, info, "home-first-run");
});

test("a new host's home has the six setup steps, the Windows app first", async ({ page }, info) => {
  await fakeApi(
    page,
    api(["renting", "hosting"], {
      "/v1/hosts": { json: hosting.noHosts },
      "/v1/payout-details": { json: payouts.detailsNew },
    }),
  );
  await signIn(page, "asha", "/", HOST_URL);
  const checklist = region(page, "host-first-run-title");
  await expect(checklist).toContainText(words("1 of 6 done"));
  await expect(checklist.getByRole("listitem")).toHaveCount(6);
  await expect(linkTo(checklist, "/add/")).toBeVisible();
  await expectAccessible(page);
  await capture(page, info, "hosting-first-run");
});
