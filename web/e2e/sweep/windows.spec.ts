import AxeBuilder from "@axe-core/playwright";
import { expect, test, type Page } from "@playwright/test";
import { appendFileSync, existsSync, mkdirSync } from "node:fs";
import { fileURLToPath, pathToFileURL } from "node:url";
import { overlaps } from "./layout";

/**
 * The Windows app's two windows (ADR 0061): setup, every step and every failure, and the IdleO window, each tab in each state, in
 * Windows' light and dark. They're the programs' own pages, which the preview example builds with a stand-in for Rust
 * (`cargo run -p setup --example preview`, from agent/): each fits its window, reads well, and every button on it asks
 * the program for something. The programs themselves, and the tray, are tested in Rust; a real laptop's behaviour is laptop day's.
 */
test.skip(!process.env.SWEEP_DIR, "only through e2e/sweep/run.ts (SWEEP_DIR)");

const WINDOWS = [
  { name: "setup", width: 720, height: 520 },
  { name: "window", width: 400, height: 600 },
] as const;

type Preview = { names: string[]; show: (name: string) => boolean; asked?: unknown[] };
declare global {
  interface Window {
    idleoPreview: Preview;
  }
}

const fileOf = (name: string) =>
  fileURLToPath(new URL(`../../../agent/target/preview/${name}.html`, import.meta.url));

/** What's wrong with the screen as it's drawn. */
async function look(page: Page): Promise<string[]> {
  const drawn = await page.evaluate(() => {
    const problems: string[] = [];
    const shown = (element: Element) => {
      const box = element.getBoundingClientRect();
      return box.width > 0 && box.height > 0 && getComputedStyle(element).visibility !== "hidden";
    };
    if (document.documentElement.scrollWidth > innerWidth) {
      problems.push(`scrolls sideways by ${document.documentElement.scrollWidth - innerWidth} px`);
    }
    const text = document.body.innerText;
    if (text.trim().length < 3) {
      problems.push("is blank");
    }
    for (const found of text.match(/\b[a-z]+(?:_[a-z]+)+\b|\{\d\}|undefined|\bnull\b|NaN|\[object/g) ?? []) {
      problems.push(`shows "${found}"`);
    }
    for (const button of document.querySelectorAll<HTMLElement>("button,a[href],input,select")) {
      if (!shown(button) || button.closest("[aria-hidden=true]")) {
        continue;
      }
      const box = button.getBoundingClientRect();
      // Beyond the window's foot it must be reachable: something around it scrolls.
      let scroller: Element | null = button;
      while (scroller && !/auto|scroll/.test(getComputedStyle(scroller).overflowY)) {
        scroller = scroller.parentElement;
      }
      const scrolls =
        scroller ?? (document.documentElement.scrollHeight > innerHeight ? document.body : null);
      if (box.right > innerWidth + 1 || (box.bottom > innerHeight + 1 && !scrolls)) {
        problems.push(`"${button.innerText || button.getAttribute("aria-label")}" is out of the window`);
      }
    }
    for (const element of document.querySelectorAll<HTMLElement>("body *")) {
      const style = getComputedStyle(element);
      if (
        shown(element) &&
        element.children.length === 0 &&
        element.innerText.trim() &&
        /hidden|clip/.test(style.overflowX) &&
        element.clientWidth > 1 &&
        element.scrollWidth > element.clientWidth + 1 &&
        !element.title
      ) {
        problems.push(`"${element.innerText.slice(0, 50)}" is cut off`);
      }
    }
    return problems;
  });
  const axe = await new AxeBuilder({ page })
    .withTags(["wcag2a", "wcag2aa", "wcag21aa", "wcag22aa"])
    .analyze();
  return [
    ...drawn,
    ...(await overlaps(page)).map((one) => `has text over text: ${one}`),
    ...axe.violations.map((one) => `${one.id}: ${one.nodes[0]?.html.slice(0, 120)}`),
  ];
}

for (const { name, width, height } of WINDOWS) {
  for (const theme of ["dark", "light"] as const) {
    test(`the ${name === "setup" ? "setup" : "IdleO"} window, ${theme}`, async ({ browser }, info) => {
      test.setTimeout(900_000);
      expect(
        existsSync(fileOf(name)),
        "build it first: cargo run -p setup --example preview, from agent/",
      ).toBe(true);
      const context = await browser.newContext({
        viewport: { width, height },
        colorScheme: theme,
        reducedMotion: "reduce",
      });
      const page = await context.newPage();
      page.setDefaultTimeout(5000);
      const problems: { kind: string; what: string; detail: string }[] = [];
      let pressed = 0;
      let screen = "";
      const tell = (what: string, detail: string = theme) =>
        problems.push({ kind: "windows app", what: `${name}, ${screen}: ${what}`, detail });
      page.on("pageerror", (error) => tell(error.message));
      page.on("console", (message) => {
        if (message.type() === "error") {
          tell(message.text());
        }
      });
      const open = async (which: string) => {
        await page.goto(pathToFileURL(fileOf(name)).href);
        await page.evaluate((one) => {
          const asked: unknown[] = [];
          window.idleoPreview.asked = asked;
          const ipc = (window as unknown as { ipc: { postMessage: (text: string) => void } }).ipc;
          const post = ipc.postMessage.bind(ipc);
          ipc.postMessage = (text) => {
            asked.push(text);
            post(text);
          };
          window.idleoPreview.show(one);
        }, which);
        await page.evaluate(() => document.fonts.ready);
      };
      await page.goto(pathToFileURL(fileOf(name)).href);
      const screens = await page.evaluate(() => window.idleoPreview.names);
      expect(screens.length).toBeGreaterThan(15);
      for (screen of screens) {
        await open(screen);
        for (const problem of await look(page)) {
          tell(problem);
        }
        const controls = page.locator(
          "button:visible,a[href]:visible,input:visible,select:visible,summary:visible",
        );
        // Two of each kind of control say what a week of the same row would.
        const alike = new Map<string, number>();
        const count = await controls.count();
        for (let index = 0; index < count; index++) {
          await page.evaluate((one) => {
            window.idleoPreview.asked!.length = 0;
            window.idleoPreview.show(one);
          }, screen);
          const control = controls.nth(index);
          if ((await controls.count()) <= index) {
            // A press before this one is still remembered, as a choice of theme is: the screen from the start.
            await open(screen);
          }
          const about = await control.evaluate((element) => ({
            name: (
              element.getAttribute("aria-label") ||
              document.getElementById(element.getAttribute("aria-labelledby") ?? "")?.innerText ||
              (element as HTMLInputElement).labels?.[0]?.innerText ||
              (element as HTMLElement).innerText ||
              ""
            ).trim(),
            tag: element.tagName,
            type: (element as HTMLInputElement).type,
            off: (element as HTMLButtonElement).disabled,
            here: element.getAttribute("aria-selected") === "true" || (element as HTMLInputElement).checked,
          }));
          if (!about.name) {
            tell(`a ${about.tag.toLowerCase()} with no name`);
          }
          const kind = `${about.tag} ${about.type} ${about.name.replace(/\b(Mon|Tues|Wednes|Thurs|Fri|Satur|Sun)day\b/g, "a day")}`;
          alike.set(kind, (alike.get(kind) ?? 0) + 1);
          if (about.off || alike.get(kind)! > 2) {
            continue;
          }
          const before = await page.evaluate(() => document.body.innerHTML);
          if (about.tag === "SELECT") {
            await control.selectOption({ index: 1 });
          } else if (["range", "number", "time"].includes(about.type)) {
            await control.focus();
            await page.keyboard.press("ArrowUp");
            await control.blur();
          } else {
            await control.click({ timeout: 3000, force: about.tag === "INPUT" }).catch((error: unknown) => {
              tell(`"${about.name}" can't be pressed`, String(error).slice(0, 160));
            });
          }
          pressed += 1;
          await page.waitForTimeout(60);
          const did = await page.evaluate((was) => {
            return (window.idleoPreview.asked?.length ?? 0) > 0 || document.body.innerHTML !== was;
          }, before);
          const value = about.tag === "INPUT" || about.tag === "SELECT";
          if (!did && !value && !about.here) {
            tell(`"${about.name}" does nothing`);
          }
        }
      }
      mkdirSync(process.env.SWEEP_DIR!, { recursive: true });
      appendFileSync(
        `${process.env.SWEEP_DIR}/page-${process.pid}.jsonl`,
        `${JSON.stringify({ site: "windows app", path: name, state: theme, project: info.project.name, pressed, problems })}\n`,
      );
      console.log(`${name}, ${theme}: ${screens.length} screens, ${pressed} controls`);
      await context.close();
      expect([...new Set(problems.map(({ what }) => what))]).toEqual([]);
    });
  }
}
