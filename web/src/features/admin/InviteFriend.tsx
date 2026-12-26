import { useQueryClient } from "@tanstack/react-query";
import { MessageCircle, Share2 } from "lucide-react";
import { useState } from "react";
import { brand } from "@/brand/brand";
import { Button, buttonClasses } from "@/components/ui/Button";
import { CopyButton } from "@/components/ui/CopyButton";
import { formatMoney, currencySign, parseMoney } from "@/lib/money";
import { appLink, hostLink } from "@/lib/site-links";
import { formatDay } from "@/lib/time";
import { ActionSheet, SheetProblem } from "./ActionSheet";
import { ADMIN, adminApi, adminData } from "./api";
import { useCreditAllowance } from "./GiveCredit";
import { KINDS, type Unlocks } from "./inviteKinds";
import { useCan } from "./permissions";
import { Section, SmallField, SmallSelect } from "./ui";

/** How long a friend's invite is good for; one that brings credit is always this long (InviteService). */
const DAYS = 30;
/** Free credit is rupees here, whatever the friend's currency turns out to be: it's converted when it's given. */
const CURRENCY = "INR";

interface Invitation {
  note: string;
  message: string;
}

const WHAT: Record<Unlocks, string> = {
  both: "you can rent a GPU by the minute, or earn from your own when it's idle",
  renting: "you can rent a GPU by the minute",
  hosting: "you can earn from your GPU when it's idle",
};

/**
 * The message a friend is sent, with one link (ADR 0083). The code is after the `#`, which a browser never sends, so no
 * server or preview has it; a hosting invite opens the host site.
 */
export function invitation(code: string, unlocks: Unlocks, paise: number, expiresAt: string | null): string {
  const link = (unlocks === "hosting" ? hostLink : appLink)(`/join/#${code}`);
  const credit = paise > 0 ? ` Your invite comes with ${formatMoney(paise, CURRENCY)} of free credit.` : "";
  const until = expiresAt ? `, until ${formatDay(expiresAt)}` : "";
  return `Join me on ${brand.name}: ${WHAT[unlocks]}.${credit} This link is just for you, and works once${until}: ${link}`;
}

/** The sheet that makes one friend's invite: who it's for, what it opens, and the free credit it brings. */
export function InviteFriend({
  open,
  onOpenChange,
  onMade,
}: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  onMade: (made: Invitation) => void;
}) {
  const client = useQueryClient();
  const can = useCan();
  const mayGive = can("money.adjust");
  const [unlocks, setUnlocks] = useState<Unlocks>("both");
  const [credit, setCredit] = useState("100");
  const allowance = useCreditAllowance(open);
  const brings = mayGive && unlocks !== "hosting";
  const paise = brings ? (credit.trim() === "" ? 0 : parseMoney(credit, CURRENCY)) : 0;
  const may = allowance.data;
  return (
    <ActionSheet
      open={open}
      onOpenChange={(next) => {
        if (!next) {
          setUnlocks("both");
          setCredit("100");
        }
        onOpenChange(next);
      }}
      title="Invite a friend"
      change={`One link, for one person, good for ${DAYS} days. You send it to them yourself.`}
      confirm="Make the invite"
      ask={{
        label: "Who it's for",
        hint: "So you know it in the list. They don't see it.",
        problem: (text) => (text.trim().length < 2 ? "Say who it's for: a name is enough." : null),
      }}
      extra={
        <div className="flex flex-col gap-2">
          <div className="flex flex-wrap gap-2">
            <SmallSelect
              label="Opens"
              name="unlocks"
              value={unlocks}
              onChange={(value) => setUnlocks(value as Unlocks)}
              options={KINDS}
            />
            {brings && (
              <SmallField
                label={`Free credit in ${currencySign(CURRENCY)}`}
                name="credit"
                value={credit}
                onChange={setCredit}
                inputMode="decimal"
                width="w-32"
              />
            )}
          </div>
          <p className="text-caption text-ink-subtle">
            {unlocks === "hosting"
              ? "Free credit is for renting, so an invite for hosting alone brings none."
              : !mayGive
                ? "Free credit needs the money.adjust permission, so this invite brings none."
                : may
                  ? `Added when they join; 0 for none. At most ${formatMoney(may.atOncePaise, may.currency)}, and you have ${formatMoney(may.leftPaise, may.currency)} left to give in these 24 hours.`
                  : "Added when they join; 0 for none."}
          </p>
        </div>
      }
      onConfirm={async (note) => {
        if (paise === null) {
          throw new SheetProblem("Give the credit in rupees, like 100 or 12.50, or 0 for none.");
        }
        const made = await adminData(
          paise > 0
            ? adminApi.POST("/admin/v1/invites/with-credit", {
                body: { note, creditPaise: paise, unlocks: unlocks === "renting" ? "renting" : "both" },
              })
            : adminApi.POST("/admin/v1/invites", { body: { count: 1, note, unlocks, expiresInDays: DAYS } }),
        );
        if ("codes" in made) {
          onMade({ note, message: invitation(made.codes[0]!, unlocks, paise, made.expiresAt ?? null) });
        }
        await client.invalidateQueries({ queryKey: [ADMIN, "invites"] });
      }}
    />
  );
}

/** The message, ready to send, shown once: only the code's hash is kept, so nobody can show the link again. */
export function InvitationReady({ made, onDone }: { made: Invitation; onDone: () => void }) {
  return (
    <Section
      title={`Your invite for ${made.note}`}
      action={
        <Button variant="quiet" onClick={onDone} data-testid="invitation-done">
          Done
        </Button>
      }
    >
      <p className="text-small text-ink-subtle">
        Send it now: it&apos;s shown only this once. If you lose it, cancel the invite below and make another.
      </p>
      <p
        className="max-w-prose rounded-card border border-hairline bg-surface-1 p-4 text-body break-words"
        data-testid="invitation"
        translate="no"
      >
        {made.message}
      </p>
      <div className="flex flex-wrap gap-2">
        <CopyButton text={made.message} label="Copy message" />
        <a
          href={`https://wa.me/?text=${encodeURIComponent(made.message)}`}
          target="_blank"
          rel="noopener noreferrer"
          data-testid="whatsapp"
          className={buttonClasses("secondary")}
        >
          <MessageCircle aria-hidden="true" className="size-4" strokeWidth={1.75} />
          WhatsApp
        </a>
        {typeof navigator.share === "function" && (
          <Button
            variant="secondary"
            data-testid="share"
            // Closing the share sheet without sending rejects: there's nothing to say about it.
            onClick={() => void navigator.share({ text: made.message }).catch(() => undefined)}
          >
            <Share2 aria-hidden="true" className="size-4" strokeWidth={1.75} />
            Share
          </Button>
        )}
      </div>
    </Section>
  );
}
