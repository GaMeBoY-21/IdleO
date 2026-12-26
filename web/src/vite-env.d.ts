/// <reference types="vite/client" />

interface ImportMetaEnv {
  readonly VITE_API_URL?: string;
  readonly VITE_STORAGE_URL?: string;
  readonly VITE_CHECKOUT_URL?: string;
  readonly VITE_HOST_RUNBOOK_URL?: string;
  readonly VITE_GRAFANA_URL?: string;
  readonly VITE_AUTH?: string;
  readonly VITE_OIDC_ISSUER?: string;
  readonly VITE_OIDC_CLIENT_ID?: string;
  readonly VITE_FIREBASE_API_KEY?: string;
  readonly VITE_FIREBASE_AUTH_DOMAIN?: string;
  readonly VITE_FIREBASE_PROJECT_ID?: string;
  /** The public website's address, written in by vite.config.ts from IDLEO_SITE_URL (ADR 0029). */
  readonly IDLEO_SITE_URL?: string;
  /** The renter app's and the host site's addresses (ADR 0058), for the links from one site to the other. */
  readonly IDLEO_APP_URL?: string;
  readonly IDLEO_HOST_URL?: string;
  readonly IDLEO_ADMIN_URL?: string;
  /** The domain the sites are on, for the website alone (vite.site.config.ts, scripts/domain.ts). */
  readonly IDLEO_DOMAIN?: string;
  /** Which site this build is (src/sites/sites.ts), for the vitals its visits report. */
  readonly IDLEO_WEB_SITE?: string;
  readonly IDLEO_PHONE_SIGN_IN?: string;
  readonly IDLEO_PASSWORD_SIGN_IN?: string;
  /** The release this build is, from IDLEO_RELEASE, which real visits' vitals and errors name (ADR 0036). */
  readonly IDLEO_RELEASE?: string;
}

interface ImportMeta {
  readonly env: ImportMetaEnv;
}

/** The reader's language (ADR 0066, scripts/words-plugin.ts). */
declare module "virtual:words" {
  /** A sentence of ours in the reader's language; as it is in English, or with no translation of it. */
  export const say: (english: string) => string;
  export const speak: (table: Record<string, string>) => void;
  /** Each language there is a file for, beside English. */
  export const languages: Record<string, () => Promise<{ default: Record<string, string> }>>;
}
