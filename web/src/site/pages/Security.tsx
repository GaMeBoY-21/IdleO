import { brand } from "@/brand/brand";
import { band, column, heading, link, muted, sectionTitle } from "../ui";

/** The domain the sites are on (scripts/domain.ts, written in by vite.site.config.ts). */
const domain = import.meta.env.IDLEO_DOMAIN;
const contact = `security@${domain}`;

const list = `${muted} flex max-w-prose list-disc flex-col gap-2 ps-6`;

/**
 * How to report a security problem (ADR 0062), and what we do with a report: the page security.txt names as its
 * Policy. Plain words, the rules a researcher can follow without a lawyer, and nothing promised we can't keep.
 */
export function Security() {
  const mail = (
    <a className={link} href={`mailto:${contact}`} translate="no">
      {contact}
    </a>
  );
  return (
    <section className={`${column} ${band} flex flex-col gap-8`}>
      <div className="flex flex-col gap-4">
        <h1 className={heading}>Security</h1>
        <p className={`${muted} max-w-prose`}>
          Found a security problem in {brand.name}? Write to {mail}. We&apos;d much rather hear it from you
          than from anyone else.
        </p>
      </div>
      <div className="flex flex-col gap-4">
        <h2 className={sectionTitle}>What to send</h2>
        <ul className={list}>
          <li>
            What you found, and where: the website, the app, the host site, the API, the host app or the
            command line.
          </li>
          <li>The steps to see it again, and what someone could do with it.</li>
          <li>How to reach you.</li>
        </ul>
        <p className={`${muted} max-w-prose`}>
          Leave other people&apos;s data out of the report: a screenshot with it covered is enough.
        </p>
      </div>
      <div className="flex flex-col gap-4">
        <h2 className={sectionTitle}>What we promise</h2>
        <ul className={list}>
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
      </div>
      <div className="flex flex-col gap-4">
        <h2 className={sectionTitle}>The rules</h2>
        <ul className={list}>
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
      </div>
      <div className="flex flex-col gap-4">
        <h2 className={sectionTitle}>What&apos;s covered</h2>
        <p className={`${muted} max-w-prose`}>
          {domain}, app.{domain}, host.{domain}, admin.{domain} and api.{domain}; the {brand.name} host app
          for Windows; and the idleo command line and Python SDK. Not covered: a scanner&apos;s report with
          nothing shown to be at risk, a missing header that changes nothing, and anything that needs a device
          already broken into.
        </p>
        <p className={`${muted} max-w-prose`}>
          The same, for tools:{" "}
          <a className={link} href="/.well-known/security.txt" translate="no">
            /.well-known/security.txt
          </a>
          .
        </p>
      </div>
    </section>
  );
}
