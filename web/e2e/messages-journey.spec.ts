import { expect, test, type APIRequestContext } from "@playwright/test";
import { laptop, token } from "./journey-support";
import { HOST_URL } from "./sites";
import { API, expectAccessible, signIn, words } from "./support";

/**
 * Messages between a renter and a host (ADR 0078), against the real local stack with real agents
 * (scripts/e2e/agent-online.sh, which activates E2E_TALK_USER with an invite code, gives it credit and turns the
 * `messages` switch on). A new person signs in and is asked for a username: the first they try is the host's, taken,
 * and they take one of the free names offered. They book, and from the session's page message its host. The host
 * (E2E_HOST_OWNER, whose laptops the stack's agents are) reads it on the host site and replies; the reply reaches the
 * renter's open conversation without a reload, and each side sees both messages in order. Along the way (ADR 0082) the
 * renter's ticks go from sent to delivered to seen, and the host replies to, edits, reacts and deletes for both, each
 * reaching the other side by itself.
 */
const talker = process.env.E2E_TALK_USER ?? "";
const host = process.env.E2E_HOST_OWNER ?? "";
test.skip(
  !talker || !host,
  "needs the local stack, E2E_HOST_OWNER and E2E_TALK_USER (scripts/e2e/agent-online.sh)",
);
test.use({ ...laptop });

/**
 * What makes each run's words its own, in letters: a long run of digits, like a time in milliseconds, reads as a phone
 * number to the contact check (identity.ContactHandles), which refuses the message.
 */
const stamp = () =>
  Date.now()
    .toString(36)
    .replace(/\d/g, (digit) => "abcdefghij"[Number(digit)]!);

const bearer = async (request: APIRequestContext, who: string) => ({
  Authorization: `Bearer ${await token(request, who)}`,
});

/** The host's username, chosen through the API if the host hasn't chosen one yet. */
async function hostUsername(request: APIRequestContext): Promise<string> {
  const headers = await bearer(request, host);
  const me = (await (await request.get(`${API}/v1/me`, { headers })).json()) as { username: string | null };
  if (me.username) {
    return me.username;
  }
  const chosen = `host_${Math.random().toString(36).slice(2, 8).replace(/\d/g, "x")}`;
  const answer = await request.put(`${API}/v1/me/username`, { headers, data: { username: chosen } });
  expect(answer.ok()).toBe(true);
  return chosen;
}

test("a renter messages the host from the session page, and the host replies on the host site", async ({
  browser,
  page,
  request,
}) => {
  const taken = await hostUsername(request);

  // The username step, the first name taken.
  await page.goto("/sign-in/");
  const form = page.getByTestId("email-form");
  await form.getByRole("textbox").fill(`${talker}@example.com`);
  await form.getByRole("button").click();
  await page.waitForURL("**/username/**");
  const field = page.getByTestId("username");
  await field.fill(taken);
  await expect(field).toHaveAttribute("aria-invalid", "true");
  const offered = page.getByTestId("username-suggestions").getByRole("button");
  await expect(offered.first()).toBeVisible();
  const suggestion = ((await offered.first().textContent()) ?? "").replace(/^@/, "");
  await offered.first().click();
  await expect(field).toHaveValue(suggestion);
  await expect(page.getByTestId("username-free")).toContainText(suggestion);
  await page.getByTestId("use-this-username").click();
  await page.waitForURL((url) => url.pathname !== "/username/");

  // A booking that really runs (the smoke test ends by itself in seconds): the conversation opens once it has started.
  const renter = await bearer(request, talker);
  const booked = await request.post(`${API}/v1/sessions`, {
    headers: { ...renter, "Idempotency-Key": `${talker}-messages` },
    data: { templateId: "cuda-smoke-test", maxSpendPaise: 10_000 },
  });
  expect(booked.status(), await booked.text()).toBe(201);
  const session = ((await booked.json()) as { id: string }).id;
  await expect
    .poll(
      async () =>
        (
          (await (await request.get(`${API}/v1/sessions/${session}`, { headers: renter })).json()) as {
            state: string;
          }
        ).state,
      { timeout: 180_000 },
    )
    .toMatch(/^(COMPLETED|STOPPED|FAILED)$/);

  // From the session's page to its conversation, with the session attached.
  await page.goto(`/session/?id=${session}`);
  const toHost = page.getByTestId("message-other");
  await expect(toHost).toBeVisible({ timeout: 30_000 });
  await toHost.click();
  await page.waitForURL("**/messages/**");
  const question = `Is the session on your laptop going well? ${stamp()}`;
  await page.getByTestId("composer").fill(question);
  await page.getByTestId("composer").press("Enter");
  const renterLines = page.getByTestId("message");
  await expect(renterLines.last()).toHaveAttribute("data-mine", "yes");
  await expect(renterLines.last()).toContainText(words(question));
  await expect(page.getByTestId("composer")).toHaveValue("");
  // The host has no app open yet: the server has it, and that's all.
  const tick = renterLines.last().getByTestId("tick");
  await expect(tick).toHaveAttribute("data-state", "sent");
  await expectAccessible(page);

  // The host reads it on the host site, its count in the nav, and replies.
  const hostContext = await browser.newContext({ ...laptop });
  const hostPage = await hostContext.newPage();
  await signIn(hostPage, host, "/messages/", HOST_URL);
  const thread = hostPage.getByTestId("thread").filter({ hasText: words(`@${suggestion}`) });
  await expect(thread).toBeVisible({ timeout: 30_000 });
  // Their app has it, though nobody has opened the conversation.
  await expect(tick).toHaveAttribute("data-state", "delivered", { timeout: 30_000 });
  await thread.click();
  const hostLines = hostPage.getByTestId("message");
  await expect(hostLines.last()).toHaveAttribute("data-mine", "no");
  await expect(hostLines.last()).toContainText(words(question));
  await hostPage.bringToFront();
  await expect(tick).toHaveAttribute("data-state", "seen", { timeout: 30_000 });
  // A reply quotes what it answers.
  await hostLines.last().getByTestId("message-actions").click();
  await hostPage.getByTestId("action-reply").click();
  const reply = `It's going fine, thanks. ${stamp()}`;
  await hostPage.getByTestId("composer").fill(reply);
  await hostPage.getByTestId("send").click();
  await expect(hostLines.last()).toHaveAttribute("data-mine", "yes");
  await expectAccessible(hostPage);

  // The reply reaches the renter's open conversation by itself; both see the two, in order.
  await expect(renterLines.last()).toHaveAttribute("data-mine", "no", { timeout: 30_000 });
  await expect(renterLines.last()).toContainText(words(reply));
  await expect(renterLines.nth(-2)).toContainText(words(question));
  await expect(renterLines.last().getByTestId("quote")).toContainText(words(question));
  // The renter has it on screen, so the host sees two ticks in the accent.
  await page.bringToFront();
  await expect(hostLines.last().getByTestId("tick")).toHaveAttribute("data-state", "seen", {
    timeout: 30_000,
  });

  // A reaction, then an edit, then deleted for both: each reaches the renter's open conversation by itself.
  await renterLines.last().getByTestId("message-actions").click();
  await page.getByTestId("react-option").first().click();
  await expect(hostLines.last().getByTestId("reaction")).toBeVisible({ timeout: 30_000 });
  await hostLines.last().getByTestId("message-actions").click();
  await hostPage.getByTestId("action-edit").click();
  const better = `It's going very well, thanks. ${stamp()}`;
  await hostPage.getByTestId("composer").fill(better);
  await hostPage.getByTestId("send").click();
  await expect(renterLines.last()).toContainText(words(better), { timeout: 30_000 });
  await expect(renterLines.last().getByTestId("edited")).toBeVisible();
  await hostPage.reload();
  await expect(hostLines.last()).toContainText(words(better));
  await expect(hostLines.nth(-2)).toContainText(words(question));
  await hostLines.last().getByTestId("message-actions").click();
  await hostPage.getByTestId("action-delete").click();
  await hostPage.getByTestId("delete-both").click();
  await expect(hostLines.last().getByTestId("deleted")).toBeVisible();
  await expect(renterLines.last().getByTestId("deleted")).toBeVisible({ timeout: 30_000 });
  await expect(renterLines.last()).not.toContainText(words(better));
  await hostContext.close();
});
