// Every English sentence the sites show (ADR 0066, locales/README.md), one JSON string a line, for scripts/words.py: the text of each
// element as src/words/jsx-runtime.ts meets it, and every other piece of text that reads like words rather than code.
import { globSync, readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import ts from "typescript";

const web = fileURLToPath(new URL("../", import.meta.url));
const found = new Set<string>();

/** Words, not a class list, a path, a key or a pattern: it starts with a capital or an acronym, or it's several words with a
 * sentence's marks, or words around a value ("{0} min ago"). */
const reads = (text: string): boolean =>
  /\p{L}{2}/u.test(text) &&
  !/=>|[{}]\s|[:)]\s?\S*;|;$|\bvar\(|^https?:/.test(text.replace(/\{\d\}/g, "0")) &&
  (/^(\{\d\} ?)?\p{Lu}(\p{Ll}|\s)/u.test(text) ||
    /^\p{Lu}[\p{Lu}\d]+s? (?=.*\p{Ll})[\p{L}(]/u.test(text) ||
    (/\{\d\}/.test(text) && /^(· )?(\{\d\}\+?|\p{L}+)((,|:| ·)? (\{\d\}\+?|\p{L}+))+$/u.test(text)) ||
    /^\p{Lu}{2,}s$/u.test(text) ||
    // A few small words, told from a class list by the ones only a sentence has: "not yet", "their tickets".
    /^(?=.*\b(not|yet|no|never|the|their|its|your|by|of|for|an?)\b)\p{Ll}+( \p{Ll}+)+$/u.test(text) ||
    /^\d+ (· |\p{Ll}{3})/u.test(text) ||
    (/\s/.test(text) &&
      /^[\p{L}\d{]/u.test(text) &&
      /[.,!?'’]|\s\p{Ll}+\s/u.test(text) &&
      !/[a-z]-[a-z0-9[]+(\s|$)/.test(text)));

const add = (text: string) => {
  const bare = text.replace(/\s+/g, " ").trim();
  if (bare !== "" && !/\{\d\d\}/.test(bare) && /\p{L}{2}/u.test(bare.replace(/\{\d\}/g, ""))) {
    found.add(bare);
  }
};

/** A template's text with `{0}` for each value in it. */
const template = (node: ts.TemplateExpression): string =>
  node.head.text + node.templateSpans.map((span, index) => `{${index}}${span.literal.text}`).join("");

/** Whether a piece of text is shown as it stands, however few letters it has: an element's, or one `say` is given. */
function shown(node: ts.Node): boolean {
  const { parent } = node;
  // What a shared piece puts into its sentences: "We couldn't load {0}.", "ended {0}".
  if (ts.isJsxAttribute(parent)) {
    return ["what", "prefix"].includes(parent.name.getText());
  }
  if (ts.isJsxExpression(parent)) {
    return ts.isJsxElement(parent.parent) || ts.isJsxFragment(parent.parent);
  }
  if (ts.isCallExpression(parent)) {
    // count(n, "day") says its noun (src/lib/format.ts).
    return ["say", "count"].includes(parent.expression.getText());
  }
  if (ts.isTemplateSpan(parent)) {
    return reads(template(parent.parent)) || shown(parent.parent);
  }
  const chosen = ts.isConditionalExpression(parent)
    ? parent.condition !== node
    : ts.isBinaryExpression(parent)
      ? [
          ts.SyntaxKind.QuestionQuestionToken,
          ts.SyntaxKind.BarBarToken,
          ts.SyntaxKind.AmpersandAmpersandToken,
        ].includes(parent.operatorToken.kind)
      : ts.isParenthesizedExpression(parent);
  return chosen && shown(parent);
}

/** JSX's own rule for text across lines: each line trimmed, joined by a space. */
const jsxText = (text: string): string =>
  /\n/.test(text)
    ? text
        .split("\n")
        .map((line, index, all) =>
          (index > 0 ? line.trimStart() : line).replace(index < all.length - 1 ? /\s+$/ : /$^/, ""),
        )
        .filter((line) => line !== "")
        .join(" ")
    : text;

const CODE = new Set([
  "className",
  "id",
  "key",
  "href",
  "type",
  "name",
  "d",
  "viewBox",
  "style",
  "role",
  "rel",
  "autoComplete",
  "htmlFor",
]);
const decode = (text: string) =>
  text.replace(
    /&apos;|&rsquo;|&lsquo;|&ldquo;|&rdquo;|&quot;|&amp;|&nbsp;|&larr;|&rarr;|&hellip;|&mdash;|&ndash;|&middot;/g,
    (entity) =>
      ({
        "&apos;": "'",
        "&rsquo;": "’",
        "&lsquo;": "‘",
        "&ldquo;": "“",
        "&rdquo;": "”",
        "&hellip;": "…",
        "&mdash;": "—",
        "&ndash;": "–",
        "&middot;": "·",
        "&quot;": '"',
        "&amp;": "&",
        "&nbsp;": " ",
        "&larr;": "←",
        "&rarr;": "→",
      })[entity]!,
  );

function visit(node: ts.Node): void {
  if (ts.isImportDeclaration(node) || ts.isTypeNode(node)) {
    return;
  }
  if (ts.isJsxElement(node) || ts.isJsxFragment(node)) {
    let hole = 0;
    const sentence = node.children
      .map((child) => {
        if (ts.isJsxText(child)) {
          return decode(jsxText(child.text));
        }
        if (ts.isJsxExpression(child) && child.expression && ts.isStringLiteralLike(child.expression)) {
          return child.expression.text;
        }
        return ts.isJsxExpression(child) && !child.expression ? "" : `{${hole++}}`;
      })
      .join("");
    add(sentence);
  } else if (
    ts.isJsxAttribute(node) &&
    ts.isIdentifier(node.name) &&
    CODE.has(node.name.text) &&
    // A component's `name` is a label; an element's is a field's.
    !(node.name.text === "name" && /^[A-Z]/.test(node.parent.parent.tagName.getText()))
  ) {
    return;
  } else if (ts.isStringLiteralLike(node) && (reads(node.text) || shown(node))) {
    add(node.text);
    // count(n, "day") with no plural makes "days".
    const call = node.parent;
    if (ts.isCallExpression(call) && call.expression.getText() === "count" && call.arguments.length === 2) {
      add(`${node.text}s`);
    }
  } else if (ts.isTemplateExpression(node) && (reads(template(node)) || shown(node))) {
    add(template(node));
  }
  ts.forEachChild(node, visit);
}

for (const file of globSync("src/**/*.{ts,tsx}", { cwd: web })) {
  if (!/\.(test|gen)\.|\/(gallery|test|motion|words)\//.test(file)) {
    visit(ts.createSourceFile(file, readFileSync(web + file, "utf8"), ts.ScriptTarget.Latest, true));
  }
}
for (const text of [...found].sort()) {
  console.log(JSON.stringify(text));
}
