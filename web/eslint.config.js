import js from "@eslint/js";
import { defineConfig } from "eslint/config";
import jsxA11y from "eslint-plugin-jsx-a11y";
import reactHooks from "eslint-plugin-react-hooks";
import globals from "globals";
import tseslint from "typescript-eslint";
import adminOneLook from "./eslint-rules/admin-one-look.js";
import oneComponent from "./eslint-rules/one-component.js";
import noCopyLocators from "./eslint-rules/no-copy-locators.js";
import designTokens from "./eslint-rules/design-tokens.js";

const SIGN_IN_SDKS = ["firebase", "firebase/*", "@firebase/*", "oidc-client-ts"];

export default defineConfig(
  {
    ignores: [
      "dist",
      "dist-ssr",
      "dist-site",
      "dist-site-ssr",
      "dist-site-motion",
      "dist-site-local-motion",
      "dist-firebase",
      "dist-host",
      "dist-host-ssr",
      "dist-firebase-host",
      "dist-firebase-ssr",
      "dist-firebase-host-ssr",
      "dist-admin",
      "dist-admin-ssr",
      "dist-firebase-admin",
      "dist-firebase-admin-ssr",
      "dist-local",
      "dist-site-local",
      "dist-website",
      "dist-website-local",
      "dist-pseudo*",
      "node_modules",
      "src/api/schema.gen.ts",
      "test-results",
      "playwright-report",
      ".lighthouseci",
    ],
  },
  js.configs.recommended,
  {
    files: ["**/*.{ts,tsx}"],
    extends: [tseslint.configs.strictTypeChecked],
    languageOptions: {
      globals: { ...globals.browser, ...globals.node },
      parserOptions: { projectService: true, tsconfigRootDir: import.meta.dirname },
    },
    plugins: {
      "react-hooks": reactHooks,
      "jsx-a11y": jsxA11y,
      idleo: {
        rules: {
          "design-tokens": designTokens,
          "admin-one-look": adminOneLook,
          "one-component": oneComponent,
          "no-copy-locators": noCopyLocators,
        },
      },
    },
    rules: {
      ...reactHooks.configs.recommended.rules,
      ...jsxA11y.flatConfigs.strict.rules,
      "idleo/design-tokens": "error",
      "idleo/admin-one-look": "error",
      "idleo/one-component": "error",
      // ADR 0018: the provider SDKs are used only inside src/auth/.
      "no-restricted-imports": [
        "error",
        {
          patterns: [
            { group: SIGN_IN_SDKS, message: "Sign-in SDKs are used only inside src/auth/ (ADR 0018)." },
          ],
        },
      ],
      "@typescript-eslint/restrict-template-expressions": ["error", { allowNumber: true }],
      "@typescript-eslint/no-confusing-void-expression": ["error", { ignoreArrowShorthand: true }],
      "@typescript-eslint/no-non-null-assertion": "off",
    },
  },
  {
    files: ["**/*.js"],
    languageOptions: { globals: globals.node },
  },
  {
    // Test doubles are async without awaiting, and assertions read mocks off objects.
    files: ["**/*.test.{ts,tsx}", "src/test/**"],
    rules: { "@typescript-eslint/require-await": "off", "@typescript-eslint/unbound-method": "off" },
  },
  {
    files: ["src/auth/**"],
    rules: { "no-restricted-imports": "off" },
  },
  {
    // The only places that may name colours: the tokens, the brand (its accent), and Google's own mark.
    files: [
      "src/design/tokens.ts",
      "src/brand/**",
      "src/features/sign-in/GoogleMark.tsx",
      "**/*.test.ts",
      "**/*.test.tsx",
    ],
    rules: { "idleo/design-tokens": "off" },
  },
  {
    files: ["eslint-rules/**", "*.config.{js,ts}", "scripts/**", "e2e/**"],
    rules: { "idleo/design-tokens": "off" },
  },
  {
    // Browser tests find by role and test id, never by the product's words (web/README.md "Browser tests").
    files: [
      "e2e/support.ts",
      "e2e/journey-support.ts",
      "e2e/journey-stream.ts",
      "e2e/screens.spec.ts",
      "e2e/credit-screens.spec.ts",
      "e2e/account-screens.spec.ts",
      "e2e/book-screens.spec.ts",
      "e2e/session-screens.spec.ts",
      "e2e/keys-screens.spec.ts",
      "e2e/images-screens.spec.ts",
      "e2e/notifications-screens.spec.ts",
      "e2e/files-screens.spec.ts",
      "e2e/joining-screens.spec.ts",
      "e2e/reports-screens.spec.ts",
      "e2e/payments-journey.spec.ts",
      "e2e/account-journey.spec.ts",
      "e2e/privacy-journey.spec.ts",
      "e2e/journey.spec.ts",
      "e2e/hosting-journey.spec.ts",
      "e2e/payouts-journey.spec.ts",
      "e2e/firebase.spec.ts",
      "e2e/layout-shift.spec.ts",
      "e2e/dev-servers.spec.ts",
      "e2e/performance.spec.ts",
      "e2e/hosting-screens.spec.ts",
      "e2e/public-screens.spec.ts",
      "e2e/sweep/landing.spec.ts",
      "e2e/lighthouse.spec.ts",
      "e2e/admin-screens.spec.ts",
      "e2e/admin-console.spec.ts",
      "e2e/admin-actions.spec.ts",
      "e2e/admin-frames.spec.ts",
      "e2e/console-budgets.spec.ts",
      "e2e/recording.spec.ts",
      "e2e/recording-laptop.spec.ts",
      "e2e/admin-first-load.spec.ts",
      "e2e/full-screens.spec.ts",
      "e2e/messages-journey.spec.ts",
      "e2e/public-lighthouse.spec.ts",
      "e2e/sweep/sweep.spec.ts",
      "e2e/sweep/windows.spec.ts",
      "e2e/ui-review.spec.ts",
      "e2e/admin-access.spec.ts",
      "e2e/admin-queues.spec.ts",
      "e2e/admin-roles.spec.ts",
    ],
    rules: { "idleo/no-copy-locators": "error" },
  },
);
