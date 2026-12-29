import type { Locator, Page } from "@playwright/test";
import { openFolds } from "../support";
import type { Swept } from "./page";

/**
 * Presses everything on a page, as someone with time on their hands would: every link is followed and Back pressed, every
 * button and menu item pressed, every field filled, every dialog opened, pressed through and closed, every form sent empty
 * and then filled in. What each did is judged here; what broke meanwhile is the page's own (page.ts).
 */
export interface Control {
  /** Its role and name, digits aside, and which of the same it is: how it's found again after a reload. */
  key: string;
  /** Its `data-sweep` mark, until the list is made again. */
  at: number;
  role: string;
  name: string;
  tag: string;
  type: string;
  href: string | null;
  newTab: boolean;
  disabled: boolean;
  /** Says why it's disabled: a title, a description with words in it. */
  why: boolean;
  /** Already where it leads: the current page's link, the selected tab, the chosen option. */
  current: boolean;
  /** In the site's frame (its bars and menus), the same on every page. */
  frame: boolean;
  submits: boolean;
}

/** What to count from when a field only says it's a number. */
const FEW = "5";

const CONTROLS = [
  "a[href]",
  "button",
  "summary",
  "select",
  "textarea",
  "input:not([type=hidden])",
  "[role=button]",
  "[role=tab]",
  "[role=menuitem]",
  "[role=option]",
].join(",");
const DIALOG = "[role=dialog],[role=alertdialog],[role=menu],[role=listbox]";

/** Every control a person can see in `scope`, each marked `data-sweep` with its place in the list. */
async function controls(page: Page, scope: "page" | "dialog"): Promise<Control[]> {
  await openFolds(page);
  return page.evaluate(
    ({ selector, dialog, scope }) => {
      document.querySelectorAll("[data-sweep]").forEach((element) => element.removeAttribute("data-sweep"));
      const dialogs = [...document.querySelectorAll(dialog)].filter(
        (element) => element.getBoundingClientRect().height > 0,
      );
      const root: ParentNode | undefined = scope === "dialog" ? dialogs[dialogs.length - 1] : document;
      const counts = new Map<string, number>();
      const words = (element: Element | null) => (element?.textContent ?? "").replace(/\s+/g, " ").trim();
      const textOf = (ids: string | null) =>
        (ids ?? "")
          .split(/\s+/)
          .map((id) => words(id ? document.getElementById(id) : null))
          .join(" ")
          .trim();
      return [...(root?.querySelectorAll<HTMLElement>(selector) ?? [])].flatMap((element, index) => {
        const label = element.closest("label");
        const box = element.getBoundingClientRect();
        const shown = box.width > 1 && box.height > 1 ? box : label?.getBoundingClientRect();
        const style = getComputedStyle(element);
        if (
          !shown ||
          shown.height < 2 ||
          style.visibility === "hidden" ||
          !(label ?? element).checkVisibility() ||
          element.closest("[inert]")
        ) {
          return [];
        }
        element.setAttribute("data-sweep", String(index));
        const tag = element.tagName.toLowerCase();
        const input = element as HTMLInputElement;
        const type = tag === "input" || tag === "button" ? input.type : "";
        const labels = [...(input.labels ?? [])].map(words).join(" ");
        const name = (
          element.getAttribute("aria-label") ||
          textOf(element.getAttribute("aria-labelledby")) ||
          labels ||
          (tag === "select" ? "" : words(element)) ||
          element.getAttribute("title") ||
          element.getAttribute("placeholder") ||
          ""
        ).slice(0, 90);
        const role =
          element.getAttribute("role") ??
          ({ a: "link", summary: "button", select: "combobox", textarea: "textbox" }[tag] ||
            (tag === "button" ? "button" : type));
        const same = `${role}|${name.replace(/\d+/g, "#")}`;
        const nth = counts.get(same) ?? 0;
        counts.set(same, nth + 1);
        const described = textOf(element.getAttribute("aria-describedby"));
        return [
          {
            key: `${same}|${nth}`,
            at: index,
            role,
            name,
            tag,
            type,
            href: element.getAttribute("href"),
            newTab: element.getAttribute("target") === "_blank",
            disabled:
              input.disabled ||
              element.getAttribute("aria-disabled") === "true" ||
              element.closest("fieldset")?.disabled === true,
            why: !!(
              described ||
              element.closest("[title]")?.getAttribute("title") ||
              element.closest("[data-why]") ||
              element.getAttribute("aria-busy") === "true"
            ),
            current:
              (element.getAttribute("aria-current") ?? "false") !== "false" ||
              element.getAttribute("aria-selected") === "true" ||
              (element.getAttribute("aria-pressed") === "true" &&
                element.parentElement!.querySelectorAll("[aria-pressed]").length > 1) ||
              ((type === "radio" || role === "radio") &&
                (input.checked || element.getAttribute("aria-checked") === "true")),
            frame: !element.closest("main") && !element.closest(dialog) && !!document.querySelector("main"),
            submits: type === "submit" && !!input.form,
          },
        ];
      });
    },
    { selector: CONTROLS, dialog: DIALOG, scope },
  );
}

/** The control, found again and ready to press. */
async function marked(page: Page, scope: "page" | "dialog", key: string): Promise<[Control, Locator] | null> {
  const found = (await controls(page, scope)).find((control) => control.key === key);
  return found ? [found, page.locator(`[data-sweep="${found.at}"]`)] : null;
}

const dialogOpen = (page: Page): Promise<number> =>
  page.evaluate(
    (dialog) =>
      [...document.querySelectorAll(dialog)].filter((element) => element.getBoundingClientRect().height > 0)
        .length,
    DIALOG,
  );

const plain = (text: string) => text.normalize("NFD").replace(/\p{M}|[[\]~]/gu, "");

/**
 * Fields with a limit of their own: sent with nonsense, each gets a value past it, which the page must refuse with words naming
 * the limit, on the field and in the reason its button gives if it's held back; filled in, a value inside it, which goes.
 */
const LIMITS: { field: RegExp; refused: string; says: RegExp; why: RegExp; valid: string }[] = [
  { field: /keep free on my disk/i, refused: "5", says: /10 to 500 GB/, why: /disk/i, valid: "20" },
];
const limitOf = (label: string) => LIMITS.find((limit) => limit.field.test(plain(label)));

/** What goes in a field that asks for nothing in particular, a password's too. */
export const SOMETHING = "A reason a person would give";

/** Something a person could truly type in this field, by what it's called and what it takes. */
export async function plausible(field: Locator, nonsense = false): Promise<string> {
  const about = await field.evaluate((element) => {
    const input = element as HTMLInputElement;
    const label = input.labels?.[0] ?? null;
    return {
      type: input.type,
      min: input.min,
      max: input.max,
      value: input.value,
      inputMode: input.inputMode,
      confirm: label?.querySelector("span")?.textContent ?? "",
      label: `${label?.textContent ?? ""} ${input.getAttribute("aria-label") ?? ""} ${input.name} ${input.placeholder}`,
    };
  });
  // A pseudo-language's marks off (scripts/pseudo-words.ts), so a field is known by its English name.
  const label = plain(about.label);
  if (/to confirm/i.test(label) && about.confirm) {
    return about.confirm;
  }
  const limit = limitOf(label);
  if (limit) {
    return nonsense ? limit.refused : limit.valid;
  }
  const byName: [RegExp, string][] = [
    // A secret's name is an environment variable's (ADR 0088), which its field's example says.
    [/HF_TOKEN/, "HF_TOKEN"],
    [/email/i, "asha@example.com"],
    [/\bPAN\b/i, "ABCPE1234F"],
    [/UPI/i, "asha@okbank"],
    [/GSTIN/i, "29ABCDE1234F1Z5"],
    [/recovery code/i, "K7Q2M9XD4P"],
    [/authenticator|6.digit/i, "287082"],
    [/pin ?code|postal|postcode/i, "560001"],
    [/phone|mobile/i, "9876543210"],
    [/digest|sha256/i, `sha256:${"a".repeat(64)}`],
    [/image/i, "docker.io/library/python:3.13"],
    [/\bids?\b|^\s*approval\b/i, "01a1ac00-0000-7000-8000-000000000011"],
    [/currency/i, "INR"],
    [/version/i, "1.2.3"],
  ];
  const named = byName.find(([pattern]) => pattern.test(label));
  if (named && about.type !== "number") {
    return named[1];
  }
  switch (about.type) {
    case "number":
      return String(Math.min(Math.max(Number(about.min || 1), 5), Number(about.max || 1e9)));
    case "date":
      return about.max || about.min || "2026-10-06";
    case "datetime-local":
      return "2026-10-08T10:00";
    case "month":
      return "2026-09";
    case "time":
      return "10:00";
    case "url":
      return "https://example.com/";
    case "color":
      return "#336699";
  }
  if (about.inputMode === "numeric" && !/₹|\$|amount|price/i.test(label)) {
    return FEW;
  }
  if (about.inputMode === "decimal" || about.inputMode === "numeric" || /₹|amount|price|\$/i.test(label)) {
    return about.value || "100";
  }
  return SOMETHING;
}

/** Fills every field of `scope` that can be, and leaves the rest. */
async function fillIn(scope: Locator, nonsense = false): Promise<void> {
  const fields = scope.locator("input:not([type=hidden]),textarea,select");
  for (let index = 0; index < (await fields.count()); index++) {
    const field = fields.nth(index);
    const type = await field.evaluate((element) =>
      element.tagName === "SELECT" ? "select" : (element as HTMLInputElement).type,
    );
    if (!(await field.isEnabled()) || ["submit", "button", "range"].includes(type)) {
      continue;
    }
    if (type === "file") {
      await field.setInputFiles({ name: "notes.txt", mimeType: "text/plain", buffer: Buffer.from("notes") });
    } else if (type === "checkbox") {
      await field.check({ force: true, timeout: 2000 }).catch(() => undefined);
    } else if (type === "radio") {
      const name = await field.getAttribute("name");
      const chosen = scope.locator(`input[type=radio][name="${name}"]:checked`);
      if (name === null || (await chosen.count()) === 0) {
        await field.check({ force: true, timeout: 2000 }).catch(() => undefined);
      }
    } else if (type === "select") {
      const value = await field.evaluate((element) => {
        const select = element as HTMLSelectElement;
        return select.value || ([...select.options].find((one) => one.value && !one.disabled)?.value ?? "");
      });
      await field.selectOption(value, { timeout: 2000 }).catch(() => undefined);
    } else {
      // A field with a limit gets the value past it, which is the nonsense worth sending there.
      const limited = !!limitOf(
        await field.evaluate(
          (element) =>
            (element as HTMLInputElement).labels?.[0]?.textContent ??
            element.getAttribute("aria-label") ??
            "",
        ),
      );
      const text =
        nonsense && !limited && ["text", "email", "search", "tel", "url", "textarea"].includes(type);
      await field
        .fill(text ? "x?" : await plausible(field, nonsense), { timeout: 2000 })
        .catch(() => undefined);
    }
  }
}

/** Each field of `form` with a limit, holding a value past it: marked invalid, saying the limit, and the button saying why. */
async function refusedRightly(swept: Swept, form: Locator, button: Locator, called: string): Promise<void> {
  const fields = await form.evaluate((element) =>
    [...element.querySelectorAll<HTMLInputElement>("input,textarea")].map((input) => ({
      label: input.labels?.[0]?.textContent ?? input.getAttribute("aria-label") ?? "",
      value: input.value,
      invalid: input.getAttribute("aria-invalid") === "true",
      message: document.getElementById(input.getAttribute("aria-describedby") ?? "")?.textContent ?? "",
    })),
  );
  const why = await button.evaluate((element) =>
    element.getAttribute("aria-disabled") === "true" || (element as HTMLButtonElement).disabled
      ? (document.getElementById(element.getAttribute("aria-describedby") ?? "")?.textContent ?? "")
      : null,
  );
  for (const field of fields) {
    const limit = limitOf(field.label);
    if (!limit || field.value !== limit.refused) {
      continue;
    }
    const name = plain(field.label).trim();
    if (!field.invalid || !limit.says.test(plain(field.message))) {
      swept.tell(
        "form",
        `${called}: "${name}" takes ${limit.refused} without saying its limit`,
        plain(field.message),
      );
    }
    if (why !== null && !limit.why.test(plain(why))) {
      swept.tell("form", `${called}: its button is held back for "${name}" with another reason`, plain(why));
    }
  }
}

/** What a form says is wrong: a field marked invalid, an alert, or the browser's own check. */
const complaints = (page: Page): Promise<string[]> =>
  page.evaluate(() => {
    const said = [...document.querySelectorAll("[role=alert],[aria-invalid=true]")].map((element) => {
      const about = element.getAttribute("aria-describedby");
      const text = about ? document.getElementById(about)?.textContent : element.textContent;
      return (text ?? "").replace(/\s+/g, " ").trim();
    });
    const native = [
      ...document.querySelectorAll<HTMLInputElement>("input:invalid,textarea:invalid,select:invalid"),
    ]
      .filter((element) => element.form && !element.form.noValidate)
      .map((element) => element.validationMessage);
    return [...said, ...native].filter((text) => text !== "");
  });

export interface Pressing {
  swept: Swept;
  /** Opens the page again, as it was at first. */
  reopen: () => Promise<void>;
  /** The site's frame is pressed on one of its pages only. */
  withFrame: boolean;
  /** Whether an address leads somewhere, asked once for each. */
  leadsSomewhere: (url: string) => Promise<string | null>;
}

const MOST_ALIKE = 2;
/** The three ways a form is sent. */
const SENDING = ["empty", "with nonsense", "filled in"] as const;
type Sending = (typeof SENDING)[number];

/** Presses everything on the page that's open. */
export async function pressEverything(pressing: Pressing): Promise<void> {
  const { swept, reopen } = pressing;
  const { page } = swept;
  const home = page.url();
  const queue = worthPressing(await controls(page, "page"), pressing.withFrame);
  let fresh = true;
  for (const { key } of queue) {
    if (!fresh && (page.url() !== home || (await dialogOpen(page)) > 0)) {
      await reopen();
    }
    let found = await marked(page, "page", key);
    if (!found) {
      await reopen();
      found = await marked(page, "page", key);
    }
    if (!found) {
      // Something an earlier press changed for good, such as a notice dismissed and remembered.
      continue;
    }
    if (!fresh && found[0].tag !== "select" && !(await reachable(found[1]))) {
      await reopen();
      found = (await marked(page, "page", key)) ?? found;
    }
    fresh = await press(pressing, found[0], found[1], home);
  }
  if (page.url() !== home || !fresh) {
    await reopen();
  }
  await sendForms(pressing, "page");
}

/** Whether a press would land on it, and not on something left open over it by the one before. */
const reachable = (target: Locator): Promise<boolean> =>
  target.click({ trial: true, timeout: 1000 }).then(
    () => true,
    () => false,
  );

/** What to press: one of a frame's controls on every page is enough, and two of a list's rows say what fifty would. */
function worthPressing(all: Control[], withFrame: boolean): Control[] {
  const seen = new Map<string, number>();
  return all.filter((control) => {
    if (control.frame && !withFrame) {
      return false;
    }
    const pattern = control.href
      ? `${control.role}|${control.href.replace(/[0-9a-f-]{36}/g, "#").replace(/\d+/g, "#")}`
      : control.key.slice(0, control.key.lastIndexOf("|"));
    const count = seen.get(pattern) ?? 0;
    seen.set(pattern, count + 1);
    return count < MOST_ALIKE;
  });
}

/** Presses one control and judges it. Returns whether the page is still as it was when it opened. */
async function press(pressing: Pressing, control: Control, target: Locator, home: string): Promise<boolean> {
  const { swept } = pressing;
  const { page } = swept;
  const called = `${control.role} "${control.name}"`;
  swept.doing = called;
  if (control.name === "") {
    swept.tell("accessibility", `a ${control.role} with no name`, control.href ?? control.key);
  }
  if (control.disabled) {
    if (!control.why) {
      swept.tell("disabled without a reason", called);
    }
    return true;
  }
  swept.pressed += 1;
  if (control.tag === "a") {
    return follow(pressing, control, target, home);
  }
  if (control.tag === "select") {
    const other = await target.evaluate((element) => {
      const select = element as HTMLSelectElement;
      return [...select.options].find((one) => !one.disabled && one.value !== select.value)?.value;
    });
    if (other !== undefined) {
      await target
        .selectOption(other)
        .catch((error: unknown) => swept.tell("dead button", called, String(error)));
      await swept.settle();
    }
    return false;
  }
  if (
    [
      "textbox",
      "text",
      "email",
      "number",
      "search",
      "tel",
      "url",
      "date",
      "password",
      "month",
      "time",
      "datetime-local",
    ].includes(control.role) ||
    control.tag === "textarea"
  ) {
    const readOnly = await target.evaluate((element) => (element as HTMLInputElement).readOnly);
    if (!readOnly) {
      await target
        .fill(await plausible(target), { timeout: 3000 })
        .catch((error: unknown) =>
          swept.tell("form", `${called} can't be filled`, String(error).slice(0, 200)),
        );
      await swept.settle(1500);
    }
    return false;
  }
  if (control.type === "file") {
    await target.setInputFiles({ name: "notes.txt", mimeType: "text/plain", buffer: Buffer.from("notes") });
    await swept.settle();
    return false;
  }
  // A form's own button is pressed with its form (sendForms).
  if (control.submits) {
    return true;
  }
  // A tick or a radio drawn by its label alone is pressed there, as a person would.
  const label = page.locator("label", { has: target });
  const drawn = await target.boundingBox();
  if (drawn && drawn.width < 5 && (await label.count()) > 0) {
    target = label.first();
  }
  const before = await swept.mark();
  const dialogs = await dialogOpen(page);
  const chose = { something: false };
  const chooser = () => {
    chose.something = true;
  };
  page.once("filechooser", chooser);
  page.once("download", chooser);
  page.once("popup", chooser);
  const failed = await target.click({ timeout: 3000 }).then(
    () => null,
    (error: unknown) =>
      String(error)
        .split("\n")
        .find((line) => /intercepts|outside|not visible|stable/.test(line)) ?? String(error).slice(0, 160),
  );
  if (failed !== null) {
    swept.tell("dead button", `${called} can't be pressed`, failed.trim());
    return false;
  }
  await swept.settle(2500, 120);
  const { any, moved } = await swept.since(before);
  page.off("filechooser", chooser);
  page.off("download", chooser);
  page.off("popup", chooser);
  if (!any && !chose.something && !control.current) {
    swept.tell("dead button", `${called} does nothing`);
    return true;
  }
  await expectDrawn(swept, called);
  if (!moved && (await dialogOpen(page)) > dialogs) {
    await pressDialog(pressing, control, home);
  }
  return false;
}

/** A page is never left blank, or on "We can't find that page", by something we drew ourselves. */
async function expectDrawn(swept: Swept, called: string): Promise<void> {
  const look = () =>
    swept.page
      .evaluate(() => ({
        text: document.body.innerText.trim().length,
        title: document.querySelector("h1")?.textContent ?? "",
      }))
      .catch(() => null);
  let shown = await look();
  for (let tries = 0; tries < 20 && (!shown || shown.text < 3); tries++) {
    await swept.page.waitForTimeout(200);
    shown = await look();
  }
  await swept.onDrawn();
  if (shown && shown.text < 3) {
    swept.tell("dead button", `${called} leaves a blank page`, swept.page.url());
  }
  if (shown && /can.t find that page/i.test(plain(shown.title))) {
    swept.tell("dead link", `${called} leads to a page that isn't there`, swept.page.url());
  }
}

async function follow(pressing: Pressing, control: Control, target: Locator, home: string): Promise<boolean> {
  const { swept, leadsSomewhere } = pressing;
  const { page } = swept;
  const called = `link "${control.name}"`;
  const href = control.href ?? "";
  if (href === "" || href === "#" || /^javascript:/i.test(href)) {
    swept.tell("dead link", `${called} goes nowhere`, `href="${href}"`);
    return true;
  }
  if (!URL.canParse(href, page.url())) {
    swept.tell("dead link", `${called} has an address that isn't one`, `href="${href}" on ${page.url()}`);
    return true;
  }
  const url = new URL(href, page.url());
  if (url.protocol === "mailto:" || url.protocol === "tel:") {
    return true;
  }
  const here = new URL(page.url());
  if (url.hash !== "" && url.pathname === here.pathname && url.origin === here.origin) {
    const id = decodeURIComponent(url.hash.slice(1));
    if (!(await page.evaluate((one) => !!document.getElementById(one), id))) {
      swept.tell("dead link", `${called} points at #${id}, which isn't on the page`);
    }
    return true;
  }
  // Another site's, or a new tab's: whether it answers is enough, and this page stays.
  if (url.origin !== here.origin || control.newTab || (await target.getAttribute("download")) !== null) {
    const wrong = await leadsSomewhere(url.href);
    if (wrong) {
      swept.tell("dead link", `${called}: ${wrong}`, url.href);
    }
    return true;
  }
  if (control.current) {
    return true;
  }
  const title = await page
    .locator("h1")
    .first()
    .textContent({ timeout: 1000 })
    .catch(() => null);
  const failed = await target.click({ timeout: 3000 }).then(
    () => null,
    (error: unknown) =>
      String(error)
        .split("\n")
        .find((line) => /intercepts|outside|not visible/.test(line)) ?? String(error).slice(0, 160),
  );
  if (failed !== null) {
    swept.tell("dead link", `${called} can't be pressed`, failed.trim());
    return false;
  }
  await swept.settle(3000, 120);
  await expectDrawn(swept, called);
  if (page.url() === home) {
    // It led back here, as a redirect or a filter already on would.
    return false;
  }
  swept.doing = `Back, after ${called}`;
  await page.goBack({ timeout: 5000 }).catch(() => undefined);
  await swept.settle(3000, 120);
  if (page.url() !== home) {
    swept.tell("back", `Back after ${called} doesn't return here`, page.url());
  } else if (title !== null) {
    const now = await page
      .locator("h1")
      .first()
      .textContent({ timeout: 3000 })
      .catch(() => null);
    if (now !== title) {
      swept.tell("back", `Back after ${called} shows "${now}", not "${title}"`);
    }
  }
  return page.url() === home;
}

/** A dialog or menu that a press opened: everything in it, then its forms, then Esc, which closes it and gives focus back. */
async function pressDialog(pressing: Pressing, opener: Control, home: string): Promise<void> {
  const { swept, reopen } = pressing;
  const { page } = swept;
  const open = async (how?: Sending): Promise<boolean> => {
    if (!how && page.url() === home && (await dialogOpen(page)) > 0) {
      return true;
    }
    await reopen();
    if (how === "filled in") {
      // What it confirms may be written on the page behind it.
      await fillIn(page.locator("main").first());
    }
    const found = await marked(page, "page", opener.key);
    if (!found) {
      return false;
    }
    await found[1].click({ timeout: 3000 }).catch(() => undefined);
    await swept.settle(2000, 120);
    return (await dialogOpen(page)) > 0;
  };
  const inside = worthPressing(await controls(page, "dialog"), true);
  const open0 = await dialogOpen(page);
  await page.keyboard.press("Escape");
  await swept.settle(1200, 250);
  if ((await dialogOpen(page)) >= open0) {
    swept.tell("dialog", `Esc doesn't close what "${opener.name}" opens`);
    await reopen();
  } else if (await page.evaluate(() => document.activeElement === document.body)) {
    swept.tell("dialog", `closing what "${opener.name}" opens drops focus on the page`);
  }
  for (const { key } of inside) {
    if (!(await open())) {
      return;
    }
    const found = await marked(page, "dialog", key);
    if (!found) {
      continue;
    }
    const [control, target] = found;
    swept.doing = `${control.role} "${control.name}", in what "${opener.name}" opens`;
    if (control.disabled) {
      if (!control.why) {
        swept.tell("disabled without a reason", `${control.role} "${control.name}"`, swept.doing);
      }
      continue;
    }
    if (control.submits) {
      continue;
    }
    swept.pressed += 1;
    if (control.tag === "a") {
      await follow(pressing, control, target, home);
      continue;
    }
    if (["input", "textarea", "select"].includes(control.tag)) {
      // Filled in with their form, below; here only that they can be reached.
      if (!(await target.isEditable().catch(() => true))) {
        continue;
      }
    }
    if (control.tag === "button" || control.tag === "summary" || control.role === "menuitem") {
      const before = await swept.mark();
      await target
        .click({ timeout: 3000 })
        .catch((error: unknown) =>
          swept.tell("dead button", `${swept.doing} can't be pressed`, String(error).slice(0, 160)),
        );
      await swept.settle(2500, 150);
      if (!(await swept.since(before)).any && !control.current) {
        swept.tell("dead button", `${swept.doing} does nothing`);
      }
      await expectDrawn(swept, swept.doing);
    }
  }
  if (await open()) {
    await sendForms(pressing, "dialog", open);
  }
}

/**
 * Every form: sent empty and then with nonsense, each of which goes or says what's wrong, and never sends what the API would
 * only refuse; then filled in, which goes.
 */
async function sendForms(
  pressing: Pressing,
  scope: "page" | "dialog",
  reach: (how: Sending) => Promise<boolean> = async () => {
    await pressing.reopen();
    return true;
  },
): Promise<void> {
  const { swept } = pressing;
  const { page } = swept;
  const root = scope === "page" ? page.locator("body") : page.locator(DIALOG).last();
  const forms = root.locator("form:visible");
  const count = await forms.count();
  for (let index = 0; index < count; index++) {
    for (const how of SENDING) {
      const filled = how === "filled in";
      if (!(await reach(how))) {
        return;
      }
      const form = forms.nth(index);
      // One that says why it can't be pressed yet is a plain button until it can (components/ui/Button.tsx).
      const button = form
        .locator("button[type=submit]:visible,input[type=submit]:visible,button[aria-disabled=true]:visible")
        .last();
      if ((await form.count()) === 0 || (await button.count()) === 0) {
        break;
      }
      const name = (await button.textContent())?.replace(/\s+/g, " ").trim() ?? "";
      const called = `the form "${name}", ${how}`;
      swept.doing = called;
      if (how !== "empty") {
        // What the form folds away ("Change" the price) is filled in too: open each part first.
        const folded = form.locator("button[type=button][aria-expanded=false]:visible");
        for (let fold = await folded.count(); fold > 0; fold--) {
          await folded
            .first()
            .click({ timeout: 2000 })
            .catch(() => undefined);
        }
        await fillIn(form, how === "with nonsense");
        await swept.settle(1200);
      }
      if ((await button.count()) === 0) {
        swept.tell("form", `${called}: filling it in takes it away`, page.url());
        break;
      }
      if (how === "with nonsense") {
        await refusedRightly(swept, form, button, called);
      }
      const off = await button.evaluate(
        (element) =>
          (element as HTMLButtonElement).disabled || element.getAttribute("aria-disabled") === "true",
      );
      if (off) {
        const why = await button.evaluate(
          (element) =>
            !!element.getAttribute("aria-describedby") ||
            !!element.closest("[title],[data-why]") ||
            element.getAttribute("aria-busy") === "true",
        );
        if (!why) {
          swept.tell("disabled without a reason", `${called}: its button is off and doesn't say why`);
        } else if (filled) {
          swept.tell(
            "form",
            `${called} can't be sent`,
            await button.evaluate(
              (element) =>
                document.getElementById(element.getAttribute("aria-describedby") ?? "")?.textContent ?? "",
            ),
          );
        }
        continue;
      }
      const before = await swept.mark();
      swept.pressed += 1;
      await button
        .click({ timeout: 3000 })
        .catch((error: unknown) =>
          swept.tell("form", `${called}: its button can't be pressed`, String(error).slice(0, 160)),
        );
      await swept.settle(3000, 150);
      const said = await complaints(page).catch(() => [] as string[]);
      const { any } = await swept.since(before);
      // A search for nothing has nothing to do.
      const search = (await form.getAttribute("role", { timeout: 500 }).catch(() => null)) === "search";
      if (!any && said.length === 0 && !search) {
        swept.tell("form", `${called} does nothing and says nothing`);
      }
      if (filled && said.length > 0 && !swept.refusing) {
        swept.tell("form", `${called} is refused`, said.join(" / ").slice(0, 300));
      }
      await expectDrawn(swept, called);
    }
  }
}
