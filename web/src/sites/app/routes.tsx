import { defineSite, screen } from "../frame";

/**
 * The renter app (app.idleo.in, ADR 0058): GPUs, renting one, sessions, files and credit. No hosting screen is here, and no console:
 * its old /admin/ addresses redirect to the admin site (src/sites/admin/paths.ts).
 */
const screens = {
  "/": screen(() => import("@/features/home/Home").then((m) => m.Home)),
  "/credit/": screen(() => import("@/features/credit/CreditHistory").then((m) => m.CreditHistory)),
  "/session/": screen(() => import("@/features/session/SessionDetail").then((m) => m.SessionDetail)),
  "/sessions/": screen(() => import("@/features/sessions/AllSessions").then((m) => m.AllSessions)),
  "/browse/": screen(() => import("@/features/gpus/Gpus").then((m) => m.Gpus)),
  "/start/": screen(() => import("@/features/book/Rent").then((m) => m.Rent)),
  "/files/": screen(() => import("@/features/files/MyFiles").then((m) => m.MyFiles)),
  "/welcome/": screen(() => import("@/features/home/Welcome").then((m) => m.Welcome)),
  "/account/billing/": screen(() => import("@/features/account/Billing").then((m) => m.Billing)),
  "/account/keys/": screen(() => import("@/features/account/ApiKeys").then((m) => m.ApiKeys)),
  "/account/secrets/": screen(() => import("@/features/account/Secrets").then((m) => m.Secrets)),
  "/account/reports/": screen(() => import("@/features/account/Reports").then((m) => m.Reports)),
  "/account/images/": screen(() => import("@/features/account/MyImages").then((m) => m.MyImages)),
  "/account/pan/": screen(() => import("@/features/account/YourPan").then((m) => m.YourPan)),
  "/cli-login/": screen(() => import("@/features/cli-login/CliLogin").then((m) => m.CliLogin)),
  "/messages/": screen(() => import("@/features/messages/Messages").then((m) => m.Messages)),
};

export const { App, preloadScreen } = defineSite({
  screens,
  signedIn: [
    "/",
    "/credit/",
    "/session/",
    "/sessions/",
    "/browse/",
    "/start/",
    "/files/",
    "/account/billing/",
    "/account/keys/",
    "/account/secrets/",
    "/account/reports/",
    "/account/images/",
    "/account/pan/",
    "/messages/",
  ],
  signedOut: ["/welcome/"],
  standalone: ["/cli-login/"],
});
