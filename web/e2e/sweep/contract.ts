import type { Request } from "@playwright/test";
import { readFileSync } from "node:fs";
import { parse } from "yaml";
import { NOW } from "../fixtures";
import type { Answer } from "../support";

/**
 * The API's contract (api/openapi.yaml) as the sweep's other half: it answers every write the way the server would, with a
 * body made from the operation's own response schema, and checks what the screen sent against the request's. So a form is
 * pressed to its success without a fixture for each one, and one that sends what the API doesn't take is a problem.
 */
export type Schema = {
  $ref?: string;
  type?: string | string[];
  format?: string;
  enum?: unknown[];
  example?: unknown;
  oneOf?: Schema[];
  anyOf?: Schema[];
  properties?: Record<string, Schema>;
  required?: string[];
  items?: Schema;
  additionalProperties?: Schema | boolean;
  minLength?: number;
  maxLength?: number;
  minimum?: number;
  maximum?: number;
  pattern?: string;
};
type Content = Record<string, { schema?: Schema }>;
type Parameter = { in: string; name: string; required?: boolean };
type Operation = {
  operationId: string;
  parameters?: Parameter[];
  requestBody?: { content?: Content; required?: boolean };
  responses: Record<string, { content?: Content }>;
};

const api = parse(readFileSync(new URL("../../../api/openapi.yaml", import.meta.url), "utf8")) as {
  paths: Record<string, Record<string, Operation>>;
  components: { schemas: Record<string, Schema> };
};

const paths = Object.keys(api.paths)
  // A path with its words written out before one with a value in their place: /v1/uploads/usage before /v1/uploads/{id}.
  .sort((a, b) => (a.match(/\{/g) ?? []).length - (b.match(/\{/g) ?? []).length)
  .map((path) => ({ path, pattern: new RegExp(`^${path.replace(/\{[^}]+\}/g, "[^/]+")}$`) }));

const resolve = (schema: Schema): Schema =>
  schema.$ref ? resolve(api.components.schemas[schema.$ref.split("/").pop()!]!) : schema;

const typesOf = (schema: Schema): string[] =>
  schema.type === undefined ? [] : Array.isArray(schema.type) ? schema.type : [schema.type];

export function operationOf(method: string, pathname: string): Operation | undefined {
  return paths
    .filter(({ pattern }) => pattern.test(pathname))
    .map(({ path }) => api.paths[path]![method.toLowerCase()])
    .find((operation) => operation !== undefined);
}

/** A value the schema allows, as plain as it can be: every field there, every list with one thing in it. */
export function sample(given: Schema, name = "", depth = 0): unknown {
  const schema = resolve(given);
  if (schema.example !== undefined) {
    return schema.example;
  }
  if (schema.enum) {
    return schema.enum[0];
  }
  const choice = (schema.oneOf ?? schema.anyOf)?.find((one) => !typesOf(resolve(one)).includes("null"));
  if (choice) {
    return sample(choice, name, depth);
  }
  const type = typesOf(schema).find((one) => one !== "null");
  if (schema.properties || type === "object") {
    return depth > 5
      ? {}
      : Object.fromEntries(
          Object.entries(schema.properties ?? {}).map(([field, inner]) => [
            field,
            sample(inner, field, depth + 1),
          ]),
        );
  }
  switch (type) {
    case "array":
      return depth > 5 || !schema.items ? [] : [sample(schema.items, name, depth + 1)];
    case "integer":
    case "number":
      // What a browser needs to make a passkey: ES256, and time to make it in.
      if (name === "algorithms") {
        return -7;
      }
      if (name === "timeoutMs") {
        return 60_000;
      }
      return Math.max(schema.minimum ?? 1, 1);
    case "boolean":
      return true;
    default:
      return text(schema, name);
  }
}

function text(schema: Schema, name: string): string {
  switch (schema.format) {
    case "uuid":
      return "01a1a7bf-0000-7000-8000-0000000000aa";
    case "date-time":
      return NOW.toISOString();
    case "date":
      return NOW.toISOString().slice(0, 10);
    case "uri":
    case "uri-reference":
      return "http://localhost:9100/a-file";
  }
  if (/url$/i.test(name)) {
    return "http://localhost:9100/a-file";
  }
  if (name === "rpId") {
    // A passkey is made for the page's own domain or the browser refuses it.
    return "localhost";
  }
  if (/currency$/i.test(name)) {
    return "INR";
  }
  if (/timeZone$/i.test(name)) {
    return "Asia/Kolkata";
  }
  if (/language$/i.test(name)) {
    return "en";
  }
  if (/country$/i.test(name)) {
    return "IN";
  }
  if (/email$/i.test(name)) {
    return "asha@example.com";
  }
  return /(At|Until)$/.test(name) ? NOW.toISOString() : "Sample".padEnd(schema.minLength ?? 0, "x");
}

/** What's wrong with a value by its schema, each with where it is; nothing when it fits. */
export function faults(value: unknown, given: Schema, at = "body"): string[] {
  const schema = resolve(given);
  const choices = schema.oneOf ?? schema.anyOf;
  if (choices) {
    const each = choices.map((one) => faults(value, one, at));
    return each.some((found) => found.length === 0) ? [] : each[each.length - 1]!;
  }
  const types = typesOf(schema);
  if (value === null || value === undefined) {
    return types.length === 0 || types.includes("null") || schema.enum?.includes(null)
      ? []
      : [`${at} is ${String(value)}, not ${types.join(" or ")}`];
  }
  const is = Array.isArray(value) ? "array" : typeof value;
  const whole = types.includes("integer") && Number.isInteger(value);
  if (types.length > 0 && !types.includes(is) && !whole) {
    return [`${at} is ${is}, not ${types.join(" or ")}`];
  }
  if (schema.enum && !schema.enum.includes(value)) {
    return [`${at} is ${JSON.stringify(value)}, not one of ${schema.enum.join(", ")}`];
  }
  if (typeof value === "string") {
    return [
      ...(value.length < (schema.minLength ?? 0) ? [`${at} is shorter than ${schema.minLength}`] : []),
      ...(value.length > (schema.maxLength ?? Infinity) ? [`${at} is longer than ${schema.maxLength}`] : []),
      ...(schema.pattern && !new RegExp(schema.pattern).test(value) ? [`${at} isn't ${schema.pattern}`] : []),
      ...(schema.format === "uuid" && !/^[0-9a-f-]{36}$/i.test(value) ? [`${at} isn't an id`] : []),
      ...(schema.format === "date-time" && Number.isNaN(Date.parse(value)) ? [`${at} isn't a time`] : []),
    ];
  }
  if (typeof value === "number") {
    return value < (schema.minimum ?? -Infinity) || value > (schema.maximum ?? Infinity)
      ? [`${at} is ${value}, outside ${schema.minimum ?? ""} to ${schema.maximum ?? ""}`]
      : [];
  }
  if (Array.isArray(value)) {
    const { items } = schema;
    return items ? value.flatMap((item, index) => faults(item, items, `${at}[${index}]`)) : [];
  }
  if (typeof value === "object") {
    const fields = value as Record<string, unknown>;
    const missing = (schema.required ?? []).filter((field) => fields[field] === undefined);
    return [
      ...missing.map((field) => `${at}.${field} is missing`),
      ...Object.entries(fields)
        .filter(([, inner]) => inner !== undefined)
        .flatMap(([field, inner]) => {
          const known = schema.properties?.[field];
          if (known) {
            return faults(inner, known, `${at}.${field}`);
          }
          return schema.properties && !schema.additionalProperties
            ? [`${at}.${field} isn't a field the API has`]
            : [];
        }),
    ];
  }
  return [];
}

/** What's wrong with a request by the contract: the operation, what it must carry, and its body. */
export function requestFaults(request: Request): string[] {
  const url = new URL(request.url());
  const operation = operationOf(request.method(), url.pathname);
  if (!operation) {
    return ["no such operation in api/openapi.yaml"];
  }
  const headers = request.headers();
  const required = (operation.parameters ?? []).filter((one) => one.required);
  const body = operation.requestBody?.content?.["application/json"]?.schema;
  let sent: unknown;
  try {
    sent = request.postDataJSON() as unknown;
  } catch {
    return ["a body that isn't JSON"];
  }
  return [
    ...required
      .filter((one) => one.in === "header" && !(one.name.toLowerCase() in headers))
      .map((one) => `no ${one.name} header`),
    ...required
      .filter((one) => one.in === "query" && !url.searchParams.has(one.name))
      .map((one) => `no ${one.name} in the address`),
    ...(body && (sent !== null || operation.requestBody?.required) ? faults(sent, body) : []),
  ];
}

/** The contract's own answer to a write: its success status, and a body its schema allows. */
export function successOf(
  request: Request,
  reads: Record<string, Answer>,
): { json: unknown; status: number; etag: string } {
  const { pathname } = new URL(request.url());
  const operation = operationOf(request.method(), pathname);
  const success = Object.entries(operation?.responses ?? {}).find(([code]) => code.startsWith("2"));
  const status = Number(success?.[0] ?? "204");
  const schema = success?.[1].content?.["application/json"]?.schema;
  const etag = '"4"';
  if (!schema) {
    return { status, json: null, etag };
  }
  // A write that answers with what the same address reads (a name changed, a price set) gives back the fixture's own.
  const read = operationOf("GET", pathname)?.responses["200"]?.content?.["application/json"]?.schema;
  if (read?.$ref && read.$ref === schema.$ref) {
    const key = Object.keys(reads).find((pattern) => new RegExp(`^${pattern}$`).test(pathname));
    const answer = key ? reads[key] : undefined;
    const given = typeof answer === "function" ? answer(1, request) : answer;
    if (given && typeof given === "object" && "json" in given) {
      return { status, json: given.json, etag };
    }
  }
  return { status, json: sample(schema), etag };
}
