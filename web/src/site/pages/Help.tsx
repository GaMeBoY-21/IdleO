import { brand } from "@/brand/brand";
import { MAKERS, type MakerHelp } from "../help";
import { CONTACT, DOCS, HELP_VIRTUALIZATION } from "../paths";
import { link } from "../ui";
import { Reading } from "./Reading";

/** "your ASUS laptop", or "your laptop" for a maker the setup app doesn't know. */
export const laptop = (maker: MakerHelp) =>
  maker.slug === "other" ? "your laptop" : `your ${maker.name} laptop`;

/**
 * One maker's "Show me how" page (ADR 0033): turning on virtualization, which renters' jobs need, from Windows itself
 * or with the key at start-up, then the setting in that maker's menu. Plain text and numbered steps, with the other
 * makers in the list beside it.
 */
export function Help({ maker }: { maker: MakerHelp }) {
  return (
    <Reading
      label="Laptop makers"
      groups={[
        { title: "Hosting", links: [{ href: `${DOCS}hosting/`, label: "Host guide" }] },
        {
          title: "Your laptop",
          links: MAKERS.map((one) => ({
            href: `${HELP_VIRTUALIZATION}${one.slug}/`,
            label: one.slug === "other" ? "Another make" : one.name,
            name: one.slug !== "other",
          })),
        },
      ]}
      path={`${HELP_VIRTUALIZATION}${maker.slug}/`}
      title={`Turn on virtualization on ${laptop(maker)}`}
      sections={[
        { id: "open-the-menu", text: "1. Open the startup menu" },
        { id: "in-the-menu", text: "2. In the menu" },
        { id: "save-and-restart", text: "3. Save and restart" },
      ]}
    >
      <div>
        <p>
          {brand.name} runs renters&apos; jobs in a Linux space of their own, which needs one setting in your
          laptop&apos;s startup menu turned on. It takes a few minutes and one restart. Close your other
          programs first.
        </p>
        <h2 id="open-the-menu">1. Open the startup menu</h2>
        <p>
          From Windows: Settings, then System, then Recovery. Next to Advanced startup, choose Restart now.
          Then choose Troubleshoot, Advanced options, UEFI Firmware Settings, and Restart. Or restart and
          press {maker.key} as soon as the screen goes dark.
        </p>
        <h2 id="in-the-menu">2. In the menu</h2>
        <ol>
          {maker.steps.map((step) => (
            <li key={step}>{step}</li>
          ))}
        </ol>
        <p>
          The names in the menu differ a little between models. If you can&apos;t find the setting, the
          laptop&apos;s manual or its maker&apos;s support site has it under &quot;virtualization&quot;.
        </p>
        <h2 id="save-and-restart">3. Save and restart</h2>
        <p>
          Press F10 (or choose Save and Exit), then confirm. When Windows is back, open {brand.name}&apos;s
          setup again: it carries on from where it stopped.
        </p>
        <p>
          Still stuck?{" "}
          <a href={CONTACT} className={link}>
            Contact us
          </a>{" "}
          and say which laptop you have.
        </p>
      </div>
    </Reading>
  );
}
