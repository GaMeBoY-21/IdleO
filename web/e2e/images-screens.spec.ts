import { expect, test, type Locator, type Page, type Request } from "@playwright/test";
import * as data from "./fixtures";
import { gpuApi, RTX_4080 } from "./fixtures-gpus";
import * as images from "./fixtures-images";
import * as payouts from "./fixtures-payouts";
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
 * A renter's own images (ADR 0042), every state, light and dark, phone and laptop: Account, My images (each check's
 * progress, what it found with its warnings, blocked and not checked, no verified PAN, nothing yet, an error), the
 * known-vulnerabilities list, Remove; and renting's "Use my own image" step (a checked image to choose, a new reference to
 * check, a private registry's token, the check's progress and warnings, and why it can't be used without a PAN).
 * Zero axe violations, no console errors. The API answers from fixtures.
 */
const OWN_IMAGE = `/start/?gpu=${RTX_4080.id}&service=run-code&template=custom-image`;
type QuoteBody = { maxPricePerHour?: number | null; maxSpendPaise: number; vramNeededMb?: number };

const signedIn = (overrides: Record<string, Answer> = {}): Record<string, Answer> => ({
  "/v1/me": { json: data.me(), etag: '"3"' },
  "/v1/me/notifications": { json: data.notificationChoices() },
  "/v1/templates": { json: data.templates },
  "/v1/wallet": { json: data.asha.wallet },
  "/v1/sessions": { json: data.sessionsPage(data.asha.sessions) },
  "/v1/availability": { json: data.availability },
  "/v1/uploads": { json: data.uploadsPage() },
  "/v1/session-quotes": (_call, request) => data.quoteAnswer(request.postDataJSON() as QuoteBody),
  "/v1/images": { json: images.imageList() },
  ...gpuApi(),
  ...overrides,
});

const warning = (code: string) => images.readyImage.result!.warnings.find((w) => w.code === code)!.message;
const myImages = (page: Page) =>
  region(page, "images-title")
    .getByRole("listitem")
    .filter({ has: page.locator(":scope > [data-state]") });

/** The token the test types: it must never be shown back. */
const TOKEN = "ghp_readonly_secret";
/** What an image's check found, and its state. */
const findings = (item: Locator) => item.locator(":scope > [data-state]");

let finish: () => void;
test.beforeEach(async ({ page }) => {
  finish = watchConsole(page);
  await page.clock.setFixedTime(data.NOW);
});
test.afterEach(() => finish());

test.describe("My images", () => {
  test("lists each image with where its check stands and what it found", async ({ page }, info) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha", "/account/images/");
    const items = myImages(page);
    await expect(items).toHaveCount(4);
    await expect(items.nth(0)).toContainText(images.readyImage.reference);
    await expect(findings(items.nth(0))).toHaveAttribute("data-state", "ready");
    await expect(items.nth(0)).toContainText(words("8.4 GB"));
    await expect(items.nth(0)).toContainText(warning("secret"));
    await expect(items.nth(0)).toContainText(warning("root_user"));
    await expect(findings(items.nth(1))).toHaveAttribute("data-state", "checking");
    await expect(items.nth(1)).toContainText(words("3.1 of 8.4 GB"));
    await expect(findings(items.nth(2))).toHaveAttribute("data-state", "blocked");
    await expect(items.nth(2)).toContainText(images.blockedImage.detail!);
    await expect(findings(items.nth(3))).toHaveAttribute("data-state", "failed");
    await expect(items.nth(3)).toContainText(images.notCheckedImage.detail!);
    await expectAccessible(page);
    await capture(page, info, "my-images");
  });

  test("the known vulnerabilities of an image are listed, most severe first", async ({ page }, info) => {
    await fakeApi(
      page,
      signedIn({
        "/v1/images/[^/]+/vulnerabilities": { json: images.vulnerabilities },
      }),
    );
    await signIn(page, "asha", `/account/images/?id=${images.readyImage.id}`);
    const list = region(page, "vulnerabilities-title");
    await expect(list).toContainText(words("1 critical, 1 high, 0 medium, 0 low."));
    const found = list.getByRole("listitem");
    await expect(found.nth(0)).toContainText(words("critical · CVE-2024-0001 · openssl 3.0.2"));
    await expect(found.nth(0)).toContainText(words("Fixed in 3.0.13."));
    await expect(found.nth(1)).toContainText(words("high · CVE-2024-0042 · zlib 1.2.11"));
    await expectAccessible(page);
    await capture(page, info, "my-images-vulnerabilities");
  });

  test("without a verified PAN it says why and where to give one", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/images": { json: images.noPan } }));
    await signIn(page, "asha", "/account/images/");
    await expect(page.getByText(images.noPan.whyNot!, { exact: false })).toBeVisible();
    // In the renter app itself, not on the host site.
    await expect(linkTo(page, "/account/pan/")).toBeVisible();
    await expect(page.getByTestId("empty")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "my-images-no-pan");
  });

  test("a renter gives their PAN in the renter app, the same form as a host's", async ({ page }, info) => {
    let given: unknown = null;
    await fakeApi(
      page,
      signedIn({
        "/v1/payout-details/pan": (_call: number, request: Request) => {
          given = request.postDataJSON();
          return { json: { ...payouts.detailsNew, pan: payouts.detailsChecked.pan } };
        },
        "/v1/payout-details": { json: payouts.detailsNew },
      }),
    );
    await signIn(page, "asha", "/account/pan/");
    const pan = region(page, "pan-title");
    await expect(pan).toBeAttached();
    await expectAccessible(page);
    await capture(page, info, "your-pan");
    await pan.locator('[name="pan"]').fill("abcpe1234f");
    await pan.locator('[name="name"]').fill("Asha Rao");
    await pan.locator('button[type="submit"]').click();
    await expect.poll(() => given).toEqual({ pan: "ABCPE1234F", name: "Asha Rao" });
  });

  test("switched off for everyone, it says so and doesn't ask for a PAN", async ({ page }) => {
    await fakeApi(page, signedIn({ "/v1/images": { json: images.notEnabled } }));
    await signIn(page, "asha", "/account/images/");
    await expect(page.getByText(images.notEnabled.whyNot!)).toBeVisible();
    await expect(linkTo(page, "/account/pan/")).toHaveCount(0);
    await expectAccessible(page);
  });

  test("with nothing yet it says how to check one", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/images": { json: images.imageList([]) } }));
    await signIn(page, "asha", "/account/images/");
    await expect(page.getByTestId("empty")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "my-images-empty");
  });

  test("loading shows the rows' own height, and an error offers a retry", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/images": "hold" }));
    await signIn(page, "asha", "/account/images/");
    await expect(region(page, "images-title").getByRole("status")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "my-images-loading");

    await page.unroute(/.*/);
    await fakeApi(page, signedIn({ "/v1/images": { status: 500, problem: "server-error" } }));
    await page.goto("/account/images/");
    await expect(page.getByTestId("error").getByRole("button")).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "my-images-error");
  });

  test("Remove asks twice, then the image is gone", async ({ page }) => {
    let removed = false;
    await fakeApi(
      page,
      signedIn({
        "/v1/images": () => ({
          json: images.imageList(
            removed ? [images.downloadingImage] : [images.readyImage, images.downloadingImage],
          ),
        }),
        "/v1/images/[^/]+": (_call, request) => {
          if (request.method() === "DELETE") {
            removed = true;
            return { json: {}, status: 204 };
          }
          return { json: images.readyImage };
        },
      }),
    );
    await signIn(page, "asha", "/account/images/");
    const row = myImages(page).filter({ hasText: images.readyImage.reference });
    await row.getByTestId("remove").click();
    await expect(row.getByTestId("remove")).toHaveAttribute("data-state", "sure");
    await row.getByTestId("remove").click();
    await expect(page.getByText(images.readyImage.reference)).toHaveCount(0);
  });

  test("is reached from Account", async ({ page }) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha", "/account/");
    await linkTo(page, "/account/images/").filter({ visible: true }).first().click();
    await expect(page).toHaveURL(/\/account\/images\/$/);
    await expect(region(page, "images-title")).toBeVisible();
  });
});

const imageStep = (page: Page) => region(page, "own-image");
const imageOption = (page: Page, reference: string) =>
  imageStep(page).locator(`button[value="${reference}"]`);

test.describe("Rent: Use my own image", () => {
  test("offers the checked images, and choosing one fills the request", async ({ page }, info) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha", OWN_IMAGE);
    await expect(imageStep(page)).toBeVisible();
    const ready = imageOption(page, images.readyImage.reference);
    await expect(ready).toContainText(words("CUDA 12.4"));
    await expect(imageOption(page, images.downloadingImage.reference)).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "rent-own-image");
    await ready.click();
    await expect(ready).toHaveAttribute("aria-pressed", "true");
    await expectAccessible(page);
    await capture(page, info, "rent-own-image-chosen");
  });

  test("a new reference is checked, shows its progress, and is chosen once it's ready", async ({
    page,
  }, info) => {
    let polls = 0;
    await fakeApi(
      page,
      signedIn({
        "/v1/images": (_call, request) =>
          request.method() === "POST"
            ? { json: { ...images.downloadingImage, id: images.readyImage.id }, status: 201 }
            : { json: images.imageList([]) },
        "/v1/images/[^/]+": () => {
          polls += 1;
          return {
            json:
              polls < 2
                ? images.downloadingImage
                : { ...images.readyImage, reference: images.downloadingImage.reference },
          };
        },
      }),
    );
    await signIn(page, "asha", OWN_IMAGE);
    await imageStep(page).locator('[name="reference"]').fill(images.downloadingImage.reference);
    await imageStep(page).getByTestId("check").click();
    await expect(imageStep(page).locator('[data-state="checking"]')).toContainText(words("3.1 of 8.4 GB"));
    await capture(page, info, "rent-own-image-checking");
    await expect(imageStep(page).locator('[data-testid="state-chip"][data-state="ready"]')).toBeVisible();
    await expect(imageStep(page).getByText(warning("root_user"))).toBeVisible();
    await expectAccessible(page);
    await capture(page, info, "rent-own-image-ready");
  });

  test("a private registry takes a user name and a read-only token, which is never shown back", async ({
    page,
  }) => {
    let sent: unknown = null;
    await fakeApi(
      page,
      signedIn({
        "/v1/images": (_call, request) => {
          if (request.method() === "POST") {
            sent = request.postDataJSON();
            return { json: { ...images.downloadingImage, privateRegistry: true }, status: 201 };
          }
          return { json: images.imageList([]) };
        },
        "/v1/images/[^/]+": { json: { ...images.downloadingImage, privateRegistry: true } },
      }),
    );
    await signIn(page, "asha", OWN_IMAGE);
    const step = imageStep(page);
    await step.locator('[name="reference"]').fill("ghcr.io/asha/private:v1");
    await step.locator('[name="private"]').check();
    await step.locator('[name="username"]').fill("asha");
    await step.locator('[name="token"]').fill(TOKEN);
    await step.getByTestId("check").click();
    await expect(step.locator('[data-state="checking"]')).toBeVisible();
    expect(sent).toEqual({
      reference: "ghcr.io/asha/private:v1",
      registryUsername: "asha",
      registryToken: TOKEN,
    });
    await expect(page.getByText(TOKEN)).toHaveCount(0);
    await expect(step.locator('[name="token"]')).toHaveValue("");
  });

  test("without a verified PAN it says why instead of offering the form", async ({ page }, info) => {
    await fakeApi(page, signedIn({ "/v1/images": { json: images.noPan } }));
    await signIn(page, "asha", OWN_IMAGE);
    await expect(imageStep(page).getByText(images.noPan.whyNot!, { exact: false })).toBeVisible();
    await expect(imageStep(page).getByTestId("check")).toHaveCount(0);
    await expectAccessible(page);
    await capture(page, info, "rent-own-image-no-pan");
  });

  test("running your code has the choice between its own template and your image", async ({ page }) => {
    await fakeApi(page, signedIn());
    await signIn(page, "asha", `/start/?gpu=${RTX_4080.id}&service=run-code`);
    const own = page.getByRole("main").locator('button[value="custom-image"]');
    await expect(own).toBeVisible();
    await own.click();
    await expect(page).toHaveURL(/template=custom-image/);
    await expect(imageStep(page)).toBeVisible();
  });
});
