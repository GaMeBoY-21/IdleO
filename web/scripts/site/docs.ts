// The docs' pages (ADR 0029): the Markdown written by hand in docs/site/, and four pages generated from the code when
// the site is built, so they can't drift from it: the services from templates/catalog.yaml, the command line from the
// CLI's own definition (docs/site/generated/cli.md, which the CLI's tests keep current), the Python SDK from its
// docstrings (docs/site/generated/sdk.md, which the SDK's tests keep current) and the API from api/openapi.yaml (on two pages: its operations and its schemas).
import { readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { Marked, type Tokens } from "marked";
import { parse } from "yaml";
import { brand } from "../../src/brand/brand.ts";
import type { DocPage, ServiceInfo } from "../../src/site/context.ts";
import { WHO_CAN_SEE } from "../../src/lib/who-can-see.ts";
import { API_OPERATIONS, API_SCHEMAS } from "../../src/site/paths.ts";
import { apiReference, apiSchemas, loadSpec } from "./openapi.ts";

const slug = (text: string): string =>
  text
    .toLowerCase()
    .replace(/<[^>]*>/g, "")
    .replace(/[^a-z0-9]+/g, "-")
    .replace(/^-|-$/g, "");

/** Markdown to HTML, with an id on each heading so a section can be linked to. The text is our own, in this repository. */
const marked = new Marked({
  gfm: true,
  renderer: {
    heading(
      this: { parser: { parseInline: (tokens: Tokens.Generic[]) => string } },
      { tokens, depth, text }: Tokens.Heading,
    ) {
      return `<h${depth} id="${slug(text)}">${this.parser.parseInline(tokens)}</h${depth}>\n`;
    },
  },
});

/** Each cell knows its column's name, which a phone draws beside it, a row being a block of its own there (site.css); with two columns the second needs none. */
const labelled = (html: string): string =>
  html.replace(/<table>[\s\S]*?<\/table>/g, (table) => {
    const names = [...table.matchAll(/<th[^>]*>([\s\S]*?)<\/th>/g)].map(([, name]) =>
      name!.replace(/<[^>]*>/g, ""),
    );
    if (names.length < 3) {
      return table;
    }
    return table.replace(/<tr>(?:(?!<\/tr>)[\s\S])*<\/tr>/g, (row) => {
      let column = 0;
      return row.replaceAll(/<td(?=[ >])/g, () => `<td data-label="${names[column++] ?? ""}"`);
    });
  });

/**
 * A table that's wider than the screen scrolls inside its own box, which a keyboard can reach and a screen reader names
 * (the box is a group with a label), so a wide API table never widens the page. A code block that's wider scrolls inside
 * itself, and a keyboard can reach it too.
 */
const scrolling = (html: string): string =>
  labelled(html)
    .replaceAll(
      "<table>",
      '<div class="table-scroll" role="group" aria-label="Table, scrolls sideways" tabindex="0"><table>',
    )
    .replaceAll("</table>", "</table></div>")
    .replaceAll(
      "<pre>",
      '<div class="code"><button type="button" data-copy="" aria-label="Copy the code">Copy</button><pre tabindex="0">',
    )
    .replaceAll("</pre>", "</pre></div>");

export const toHtml = (markdown: string): string => scrolling(marked.parse(markdown, { async: false }));

/** The product's name, which hand-written pages write as `{{product}}`: one constant, `brand.name`, renames them all. */
export const PRODUCT_PLACEHOLDER = "{{product}}";
export const withProductName = (markdown: string): string =>
  markdown.replaceAll(PRODUCT_PLACEHOLDER, brand.name);
/** The services that can be booked now, which hand-written pages write as `{{services}}`: "**Run your code**". */
export const SERVICES_PLACEHOLDER = "{{services}}";
/** Who can see a job's files, the one statement (src/lib/who-can-see.ts), which hand-written pages write as `{{who-can-see}}`. */
export const WHO_CAN_SEE_PLACEHOLDER = "{{who-can-see}}";
const whoCanSee = WHO_CAN_SEE.map(({ point, detail }) => `- **${point}** ${detail}`).join("\n");
/** The app's address, which hand-written pages write as `{{app}}` for a link into it (the app has its own address). */
export const APP_PLACEHOLDER = "{{app}}";

interface Source {
  title: string;
  description: string;
  order: number;
  path: string;
  markdown: string;
}

function readSources(directory: string, appUrl: string, services: ServiceInfo[]): Source[] {
  const open = new Intl.ListFormat("en").format(
    services.filter((service) => service.open).map((service) => `**${service.name}**`),
  );
  return readdirSync(directory)
    .filter((file) => file.endsWith(".md") && file !== "README.md")
    .map((file) => {
      const text = readFileSync(join(directory, file), "utf8");
      const match = /^---\n([\s\S]*?)\n---\n([\s\S]*)$/.exec(text);
      if (!match) {
        throw new Error(`docs/site/${file} has no front matter (title, description, order, path)`);
      }
      const meta = parse(match[1]!) as Partial<Source>;
      for (const key of ["title", "description", "order", "path"] as const) {
        if (meta[key] === undefined) {
          throw new Error(`docs/site/${file}'s front matter is missing ${key}`);
        }
      }
      return {
        ...(meta as Omit<Source, "markdown">),
        markdown: withProductName(match[2]!)
          .replaceAll(APP_PLACEHOLDER, appUrl.replace(/\/+$/, ""))
          .replaceAll(SERVICES_PLACEHOLDER, open)
          .replaceAll(WHO_CAN_SEE_PLACEHOLDER, whoCanSee),
      };
    });
}

/** The catalog's plain words with every path, file name and variable in them set as code. */
const asCode = (text: string): string =>
  text.replace(
    /(?<![\w`/])(\/(?:bin|work)\/[\w./-]*[\w/](?: -c)?|[\w-]+\.(?:safetensors|jsonl|json|csv)|[A-Z]+(?:_[A-Z]+)+)(?![\w`])/g,
    "`$1`",
  );
/** A sentence's capital, unless it starts with a file's name. */
const sentence = (text: string): string =>
  text.startsWith("`") ? text : `${text[0]!.toUpperCase()}${text.slice(1)}`;

/** What each service takes and gives, as Markdown. */
export function servicesMarkdown(services: ServiceInfo[]): string {
  const out = [
    "We provide the GPU. You bring your own model, data and code: none of these services supplies a model, and each one's inputs are yours.",
    "",
  ];
  for (const service of [...services].sort((a, b) => Number(b.open) - Number(a.open))) {
    out.push(
      `## ${service.name}`,
      "",
      ...(service.open ? [] : ["> This one can't be booked yet. What it will take is below.", ""]),
      `${sentence(service.tagline)}.${service.description ? ` ${asCode(service.description)}` : ""}`,
      "",
    );
    if (service.inputs.length > 0) {
      out.push(
        "### What you bring",
        "",
        "| Input | What it is | How | Required | Up to |",
        "| --- | --- | --- | --- | --- |",
      );
      for (const input of service.inputs) {
        const how = input.accepts
          .map((accepts) => (accepts === "upload" ? "upload" : "https link"))
          .join(" or ");
        out.push(
          `| ${input.label} (\`${input.name}\`) | ${input.kind === "folder" ? "A folder, or a zip of one" : "One file"}. ${asCode(input.help)} | ${how} | ${input.required ? "yes" : "no"} | ${input.maxSizeGb === null ? "" : `${input.maxSizeGb} GiB`} |`,
        );
      }
      out.push("");
    }
    if (service.questions.length > 0) {
      out.push("### What you choose", "");
      for (const question of service.questions) {
        out.push(
          `- **${question.label}**${question.choices.length ? `${/[?:]$/.test(question.label) ? "" : ":"} ${question.choices.join("; ")}` : ""}${question.help ? `. ${asCode(question.help)}` : ""}`,
        );
      }
      out.push("");
    }
    if (service.youGet) {
      out.push("### What you get", "", `${sentence(asCode(service.youGet))}.`, "");
    }
  }
  out.push(
    "## How your inputs reach the job",
    "",
    "- An upload is put in the job's sandbox before it starts, in a folder named for the input, with your file paths kept.",
    "- A link is an https address the job fetches itself, inside its sandbox. We never fetch it for you.",
    "- The laptop's owner could look at any of it while the job runs: see [who can see a job](/docs/faq/#who-can-see-my-files-and-results).",
    "- Settings you choose reach the job as environment variables named `SESSION_PARAM_<NAME>`. Never put a secret in one.",
    "",
  );
  return out.join("\n");
}

export interface DocsInput {
  /** docs/site/ */
  docsDir: string;
  /** The CLI's reference, as the CLI wrote it. */
  cliMarkdown: string;
  /** The Python SDK's reference, as its own script wrote it. */
  sdkMarkdown: string;
  /** api/openapi.yaml */
  openapiPath: string;
  services: ServiceInfo[];
  /** The app's address (`IDLEO_APP_URL`), for the links into it. */
  appUrl: string;
}

/** Every docs page, in the order they're listed. */
export function buildDocs(input: DocsInput): DocPage[] {
  const hand = readSources(input.docsDir, input.appUrl, input.services);
  const spec = loadSpec(input.openapiPath);
  const generated: Source[] = [
    {
      title: "Services",
      description: "What each service takes and gives, made from the catalog of services.",
      order: 2,
      path: "/docs/services/",
      markdown: servicesMarkdown(input.services),
    },
    {
      title: "Command line",
      description: "Every command and flag of the command line, made from the program's own definition.",
      order: 3,
      path: "/docs/cli/",
      markdown: input.cliMarkdown,
    },
    {
      title: "Python SDK",
      description:
        "Run, follow and download sessions from a Python script or a notebook, made from the SDK's own code.",
      order: 4,
      path: "/docs/sdk/",
      markdown: input.sdkMarkdown,
    },
    {
      title: "API reference",
      description:
        "Every operation of the renter and host API, grouped by what it acts on, made from the API contract.",
      order: 5,
      path: API_OPERATIONS,
      markdown: apiReference(spec),
    },
    {
      title: "API schemas",
      description:
        "The data the renter and host API takes and gives, every schema with its fields, made from the API contract.",
      order: 5.5,
      path: API_SCHEMAS,
      markdown: apiSchemas(spec),
    },
  ];
  return [...hand, ...generated]
    .sort((a, b) => a.order - b.order)
    .map((source) => ({
      path: source.path,
      title: source.title,
      description: source.description,
      html: toHtml(source.markdown),
    }));
}
