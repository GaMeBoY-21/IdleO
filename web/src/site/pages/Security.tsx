import { brand } from "@/brand/brand";
import type { LegalPage } from "../context";
import { SECURITY, WHO_CAN_SEE_ANSWER } from "../paths";
import { link } from "../ui";
import { legalList } from "./Legal";
import { Reading } from "./Reading";

/** The domain the sites are on (scripts/domain.ts, written in by vite.site.config.ts). */
const domain = import.meta.env.IDLEO_DOMAIN;
const contact = `security@${domain}`;

const SECTIONS = [
  { id: "what-to-send", text: "What to send" },
  { id: "what-we-promise", text: "What we promise" },
  { id: "the-rules", text: "The rules" },
  { id: "whats-covered", text: "What's covered" },
  { id: "the-sandbox", text: "What the sandbox does" },
];

/**
 * How to report a security problem (ADR 0062), and what we do with a report: the page security.txt names as its
 * Policy. Plain words, the rules a researcher can follow without a lawyer, and nothing promised we can't keep.
 */
export function Security({ legal }: { legal: LegalPage[] }) {
  const mail = (
    <a className={link} href={`mailto:${contact}`} translate="no">
      {contact}
    </a>
  );
  return (
    <Reading label="Legal" groups={legalList(legal)} path={SECURITY} title="Security" sections={SECTIONS}>
      <div>
        <p>
          Found a security problem in {brand.name}? Write to {mail}. We&apos;d much rather hear it from you
          than from anyone else.
        </p>

        <h2 id="what-to-send">What to send</h2>
        <ul>
          <li>
            What you found, and where: the website, the app, the host site, the API, the host app or the
            command line.
          </li>
          <li>The steps to see it again, and what someone could do with it.</li>
          <li>How to reach you.</li>
        </ul>
        <p>Leave other people&apos;s data out of the report: a screenshot with it covered is enough.</p>

        <h2 id="what-we-promise">What we promise</h2>
        <ul>
          <li>An answer within 3 working days, and news at least every 7 days until it&apos;s fixed.</li>
          <li>What puts money or people&apos;s data at risk is fixed first.</li>
          <li>
            No legal action over research done in good faith within the rules below, and we&apos;ll say so to
            anyone who asks.
          </li>
          <li>
            With your agreement, our thanks by name once it&apos;s fixed. There&apos;s no paid reward yet.
          </li>
        </ul>

        <h2 id="the-rules">The rules</h2>
        <ul>
          <li>
            Test only with accounts and laptops that are yours. Never reach into another person&apos;s
            account, session, files or money; if you do by accident, stop there and tell us.
          </li>
          <li>
            Hosts&apos; computers and home networks belong to the people who host on {brand.name}: never
            attack them.
          </li>
          <li>No denial of service, no spam, and no tricking our people or anyone who uses {brand.name}.</li>
          <li>Payments only in Razorpay&apos;s test mode; never a card or UPI ID that isn&apos;t yours.</li>
          <li>
            Keep it between us until it&apos;s fixed, or for 90 days after your report if that&apos;s sooner,
            unless we agree another date together.
          </li>
        </ul>

        <h2 id="whats-covered">What&apos;s covered</h2>
        <p>
          {domain}, app.{domain}, host.{domain}, admin.{domain} and api.{domain}; the {brand.name} host app
          for Windows; and the idleo command line and Python SDK. Not covered: a scanner&apos;s report with
          nothing shown to be at risk, a missing header that changes nothing, and anything that needs a device
          already broken into. A host with administrator rights can look at a job while it runs on their own
          laptop: we know, and{" "}
          <a className={link} href={WHO_CAN_SEE_ANSWER}>
            we say so
          </a>
          . A job that gets out of its sandbox is covered.
        </p>

        <h2 id="the-sandbox">What the sandbox does</h2>
        <p>
          A renter&apos;s job runs on a host&apos;s laptop in a container, inside a Linux space of its own. It
          keeps the job away from the laptop&apos;s folders, the home network, other renters&apos; jobs and
          every site that isn&apos;t on the job&apos;s list. It doesn&apos;t keep the laptop&apos;s owner away
          from the job.
        </p>
        <p>
          No sandbox is perfect, and we don&apos;t promise this one is. The job shares the graphics card with
          Windows, so a flaw in Windows, its Linux layer, the NVIDIA driver or our own rules could let one
          out. We attack it ourselves whenever we change it.
        </p>
        <p>
          The same, for tools:{" "}
          <a className={link} href="/.well-known/security.txt" translate="no">
            /.well-known/security.txt
          </a>
          .
        </p>
      </div>
    </Reading>
  );
}
