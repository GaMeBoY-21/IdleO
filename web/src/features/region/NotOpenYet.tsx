import { useState } from "react";
import { useJoinWaitlist } from "@/api/markets";
import { Button } from "@/components/ui/Button";
import { Field } from "@/components/ui/Field";
import { countryName } from "@/lib/countries";
import { problemMessage } from "@/lib/problems";

/**
 * Someone in a country that isn't open yet (ADR 0066): said plainly, with a way to hear when it is. The address is used for
 * that one email and then deleted.
 */
export function NotOpenYet({
  country,
  side,
  email: known,
}: {
  country: string;
  side: "renting" | "hosting";
  email?: string | null;
}) {
  const join = useJoinWaitlist();
  const [email, setEmail] = useState(known ?? "");
  const name = countryName(country);
  return (
    <section aria-labelledby="not-open" className="flex flex-col gap-4">
      <h2 id="not-open" className="text-section">
        IdleO isn&apos;t open in {name} yet
      </h2>
      {join.isSuccess ? (
        <p role="status" className="text-body text-ink-subtle">
          We&apos;ll email you once when it opens, then delete your address.
        </p>
      ) : (
        <form
          className="flex flex-col gap-4"
          onSubmit={(event) => {
            event.preventDefault();
            join.mutate({ country, side, email: email.trim() });
          }}
        >
          <p className="text-body text-ink-subtle">
            Leave your email and we&apos;ll tell you when you can{" "}
            {side === "renting" ? "rent a GPU" : "earn from your laptop"} there. We use it for nothing else.
          </p>
          <Field
            label="Email"
            type="email"
            autoComplete="email"
            required
            value={email}
            onChange={(event) => setEmail(event.target.value)}
            error={join.isError ? problemMessage(join.error) : undefined}
          />
          <Button type="submit" large block busy={join.isPending}>
            Tell me when it opens
          </Button>
        </form>
      )}
    </section>
  );
}
