import type { Request } from "@playwright/test";
import * as hosting from "./fixtures-hosting";
import * as payouts from "./fixtures-payouts";
import { availability } from "./fixtures-public";
import type { Answer } from "./support";

const idOf = (request: Request) => new URL(request.url()).pathname.split("/")[3]!;
const machine = (request: Request) => hosting.hostById(idOf(request));

/**
 * How a fake API answers the hosting screens (ADR 0023, ADR 0040): the machines, their telemetry and sessions,
 * earnings and payouts.
 */
export function hostingApi(): Record<string, Answer> {
  return {
    "/v1/hosts": { json: hosting.hosts },
    "/v1/host-links/[^/]+": { json: hosting.hostLink },
    "/v1/price-band": { json: hosting.priceBandDefault },
    // No release until a screen says otherwise: the Download button is "coming soon".
    "/v1/agent-releases/latest": { status: 404, problem: "no-agent-release" },
    // What a smaller card is suggested, on Add a laptop.
    "/v1/public/availability": { json: availability() },
    "/v1/earnings": { json: hosting.earnings },
    "/v1/demand": { json: hosting.demand },
    // Payouts (ADR 0040): the summary, the history and where they go.
    "/v1/payouts/summary": { json: payouts.summary },
    "/v1/payouts": { json: { payouts: payouts.payouts, nextCursor: null } },
    "/v1/payout-details": { json: payouts.detailsActive },
    // Payout details offers a passkey to someone with none.
    "/v1/me/passkeys": { json: { passkeys: [] } },
    "/v1/hosts/[^/]+/telemetry": (_call, request) => ({ json: hosting.telemetryOf(machine(request)!) }),
    "/v1/hosts/[^/]+/price-band": { json: hosting.priceBand },
    // No run from this page yet, unless a screen says otherwise: the button is on.
    "/v1/hosts/[^/]+/self-test": { json: hosting.selfTestNever },
    "/v1/hosts/[^/]+/jobs": { json: { ruledOut: [] } },
    "/v1/hosts/[^/]+/sessions": (_call, request) => ({ json: hosting.hostSessionsPage(idOf(request)) }),
    "/v1/hosts/[^/]+": (_call, request) => {
      const found = machine(request);
      return found ? { json: found } : { status: 404 };
    },
  };
}
