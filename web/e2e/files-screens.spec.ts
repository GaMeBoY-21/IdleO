import { expect, test } from "@playwright/test";
import * as data from "./fixtures";
import {
  capture,
  expectAccessible,
  fakeApi,
  linkTo,
  signIn,
  watchConsole,
  words,
  type Answer,
} from "./support";

/**
 * My files (ADR 0022) in every state, light and dark, phone and laptop: the renter's uploads with their size, files
 * and last use; deleting one, asked once more in its row; one a running session uses, which can't be deleted yet;
 * nothing yet; loading; and an error with a retry. Reached from its tab on a phone and the sidebar on a laptop.
 */
function api(overrides: Record<string, Answer> = {}): Record<string, Answer> {
  return {
    "/v1/me": { json: data.me() },
    "/v1/templates": { json: data.templates },
    "/v1/wallet": { json: data.asha.wallet },
    "/v1/sessions": { json: data.sessionsPage(data.asha.sessions) },
    "/v1/uploads": { json: data.uploadsPage() },
    ...overrides,
  };
}

let checkConsole: () => void;
test.beforeEach(async ({ page }) => {
  checkConsole = watchConsole(page);
  await page.clock.setFixedTime(data.NOW);
});
test.afterEach(() => checkConsole());

const list = (page: import("@playwright/test").Page) =>
  page
    .getByRole("main")
    .getByRole("list")
    .filter({ has: page.getByTestId("delete") });
/** A file's row, by its place in the list: llama-3-70b first, my-llm-7b third. */
const row = (page: import("@playwright/test").Page, index: number) =>
  list(page).getByRole("listitem").nth(index);

test("my files, from its tab or the sidebar", async ({ page }, info) => {
  await fakeApi(page, api());
  await signIn(page, "asha", "/");
  // Its tab on a phone, the sidebar on a laptop: whichever shows.
  await page.getByRole("navigation").locator('a[href="/files/"]').filter({ visible: true }).first().click();
  await expect(page).toHaveURL(/\/files\/$/);
  await expect(list(page).getByRole("listitem")).toHaveCount(4);
  await expect(row(page, 0)).toContainText(words("llama-3-70b/38 GB · 31 files · uploaded 2 h ago"));
  await expect(row(page, 2)).toContainText(words("my-llm-7b/4.6 GB · 4 files · last used 22 min ago"));
  await expectAccessible(page);
  await capture(page, info, "files");
});

test("deleting one asks once more, in its row", async ({ page }, info) => {
  let deleted = false;
  await fakeApi(
    page,
    api({
      "/v1/uploads/[^/]+": (_call, request) => {
        if (request.method() === "DELETE") {
          deleted = true;
          return { json: {} };
        }
        return { status: 404 };
      },
      "/v1/uploads": () => ({ json: data.uploadsPage(deleted ? data.myFiles.slice(1) : data.myFiles) }),
    }),
  );
  await signIn(page, "asha", "/files/");
  await row(page, 0).getByTestId("delete").click();
  await expect(row(page, 0).getByTestId("confirm")).toBeVisible();
  await expectAccessible(page);
  await capture(page, info, "files-delete");
  await row(page, 0).getByTestId("confirm").click();
  await expect(list(page).getByRole("listitem")).toHaveCount(3);
});

test("one a running session uses can't be deleted yet", async ({ page }, info) => {
  await fakeApi(page, api({ "/v1/uploads/[^/]+": { status: 409, problem: "upload-in-use" } }));
  await signIn(page, "asha", "/files/");
  await row(page, 2).getByTestId("delete").click();
  await row(page, 2).getByTestId("confirm").click();
  // Why it can't, and when it can: the words are the point.
  await expect(row(page, 2).getByRole("alert")).toHaveText(
    words("A session that hasn't ended uses this upload. You can delete it once the session ends."),
  );
  await expectAccessible(page);
  await capture(page, info, "files-in-use");
});

test("nothing yet", async ({ page }, info) => {
  await fakeApi(page, api({ "/v1/uploads": { json: data.uploadsPage([]) } }));
  await signIn(page, "asha", "/files/");
  await expect(page.getByTestId("empty")).toBeVisible();
  await expect(linkTo(page.getByTestId("empty"), "/book/")).toBeVisible();
  await expectAccessible(page);
  await capture(page, info, "files-empty");
});

test("loading, then an error with a retry", async ({ page }, info) => {
  await fakeApi(page, api({ "/v1/uploads": "hold" }));
  await signIn(page, "asha", "/files/");
  await expect(page.getByRole("main").getByRole("status")).toBeVisible();
  await expectAccessible(page);
  await capture(page, info, "files-loading");
  await page.unrouteAll({ behavior: "ignoreErrors" });
  await fakeApi(page, api({ "/v1/uploads": { status: 503 } }));
  await page.reload();
  await expect(page.getByTestId("error").getByRole("button")).toBeVisible({ timeout: 15_000 });
  await expectAccessible(page);
  await capture(page, info, "files-error");
});
