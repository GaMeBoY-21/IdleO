/**
 * Browser tests never find or check by the product's words (web/README.md "Browser tests"): a copy change or a
 * translation must not break them. They find by role, by a stable test id (`data-testid`) or by where a link goes, and
 * check state through attributes and data. Words written into a test are refused wherever Playwright reads text:
 * - getByText, getByLabel, getByPlaceholder, getByAltText and getByTitle;
 * - getByRole's `name`, and the `hasText` and `hasNotText` of a locator or a filter;
 * - toHaveText, toContainText, toHaveAccessibleName and toHaveAccessibleDescription;
 * - a selector that reads text (`text=`, `:has-text(`, `:text(`).
 * What a test is given is never refused: a fixture's data, an amount as `formatMoney` writes it, a number. Where the
 * words are the point (legal text, money text, a message whose wording is what's tested), the test says so with
 * `words(...)` from e2e/support.ts.
 */
const FINDERS = new Set(["getByText", "getByLabel", "getByPlaceholder", "getByAltText", "getByTitle"]);
const ASSERTIONS = new Set([
  "toHaveText",
  "toContainText",
  "toHaveAccessibleName",
  "toHaveAccessibleDescription",
]);
const TEXT_SELECTOR = /(^|[\s>,])text=|:has-text\(|:text(-is|-matches)?\(/;

// A regular expression's own letters, without its escapes (\d, \s, \b and the like) and its classes' ranges.
const regexLetters = (source) => /\p{L}/u.test(source.replace(/\\[a-zA-Z]/g, "").replace(/\[[^\]]*\]/g, ""));

/** Whether an expression carries words written in the test. */
function words(node) {
  if (!node) {
    return false;
  }
  switch (node.type) {
    case "Literal":
      if (node.regex) {
        return regexLetters(node.regex.pattern);
      }
      return typeof node.value === "string" && /\p{L}/u.test(node.value);
    case "TemplateLiteral":
      return node.quasis.some((quasi) => /\p{L}/u.test(quasi.value.cooked ?? ""));
    case "BinaryExpression":
    case "LogicalExpression":
      return words(node.left) || words(node.right);
    case "ConditionalExpression":
      return words(node.consequent) || words(node.alternate);
    case "ArrayExpression":
      return node.elements.some(words);
    case "TSAsExpression":
    case "TSNonNullExpression":
      return words(node.expression);
    default:
      return false;
  }
}

const property = (object, name) =>
  object?.type === "ObjectExpression"
    ? object.properties.find(
        (entry) => entry.type === "Property" && (entry.key.name ?? entry.key.value) === name,
      )
    : undefined;

export default {
  meta: {
    type: "problem",
    docs: { description: "Browser tests find by role and test id, never by the product's words." },
    messages: {
      finder:
        "{{method}} finds by words a copy change breaks: find by role and data-testid (or where a link goes); `words(...)` only where the words are the point.",
      name: "A role's name is words a copy change breaks: scope it by a data-testid, or `words(...)` where the words are the point.",
      hasText:
        "{{option}} finds by words a copy change breaks: filter by a data-testid or by data; `words(...)` where the words are the point.",
      assertion:
        "{{method}} checks words a copy change breaks: check an attribute or data, or wrap them in `words(...)` where the words are the point.",
      selector: "A selector that reads text breaks with the copy: find by role and data-testid.",
    },
    schema: [],
  },
  create(context) {
    return {
      CallExpression(node) {
        const callee = node.callee;
        const method = callee.type === "MemberExpression" && !callee.computed ? callee.property.name : null;
        if (!method) {
          return;
        }
        const [first, second] = node.arguments;
        if (FINDERS.has(method) && words(first)) {
          context.report({ node, messageId: "finder", data: { method } });
        }
        if (method === "getByRole" && words(property(second, "name")?.value)) {
          context.report({ node, messageId: "name" });
        }
        for (const options of node.arguments) {
          for (const option of ["hasText", "hasNotText"]) {
            if (words(property(options, option)?.value)) {
              context.report({ node, messageId: "hasText", data: { option } });
            }
          }
        }
        if (ASSERTIONS.has(method) && words(first)) {
          context.report({ node, messageId: "assertion", data: { method } });
        }
        if (
          method === "locator" &&
          first?.type === "Literal" &&
          typeof first.value === "string" &&
          TEXT_SELECTOR.test(first.value)
        ) {
          context.report({ node, messageId: "selector" });
        }
      },
    };
  },
};
