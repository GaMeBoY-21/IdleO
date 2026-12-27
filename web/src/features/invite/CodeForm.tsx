import { useEffect, useState } from "react";
import { useActivate } from "@/api/account";
import type { Me } from "@/api/account";
import { Button } from "@/components/ui/Button";
import { Field } from "@/components/ui/Field";
import { ApiError } from "@/api/errors";
import { forgetInvite, formatInviteCode, isCompleteInviteCode, keptInvite } from "@/lib/invite";
import { problemMessage } from "@/lib/problems";

/**
 * The one box for an invite code (ADR 0024, ADR 0058): typed in groups, checked for length before it's sent, and the
 * server's answer in words. The first code activates an account; a later one unlocks the side it hasn't. The code of an
 * invite's link (ADR 0083) is used by itself, once: refused, it's in the box with the reason; not sent, it's there to try again.
 */
export function CodeForm({
  onDone,
  label = "Use this code",
  row = false,
}: {
  onDone: (me: Me) => void;
  label?: string;
  /** Inside a page of the app: the button at the field's end, on its line. */
  row?: boolean;
}) {
  const activate = useActivate();
  const [code, setCode] = useState(() => keptInvite() ?? "");
  const [short, setShort] = useState(false);

  useEffect(() => {
    if (code === "") {
      return undefined;
    }
    const use = window.setTimeout(() =>
      activate.mutate(code, {
        onSuccess: onDone,
        onError: (error) => {
          if (error instanceof ApiError && error.type === "/problems/invite-invalid") {
            forgetInvite();
          }
        },
      }),
    );
    return () => window.clearTimeout(use);
    // What the box held when it opened, and only then.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const submit = () => {
    if (!isCompleteInviteCode(code)) {
      setShort(true);
      return;
    }
    setShort(false);
    activate.mutate(code, { onSuccess: onDone });
  };

  const error = short
    ? "Enter all 8 letters and numbers of your code."
    : activate.isError
      ? problemMessage(activate.error)
      : undefined;

  return (
    <form
      noValidate
      className={row ? "field-row" : "flex flex-col gap-4"}
      onSubmit={(event) => {
        event.preventDefault();
        submit();
      }}
    >
      <Field
        label="Invite code"
        data-testid="invite-code"
        value={code}
        placeholder="IDLE-XXXX-XXXX"
        autoComplete="off"
        autoCapitalize="characters"
        autoCorrect="off"
        spellCheck={false}
        error={error}
        onChange={(event) => {
          setCode(formatInviteCode(event.target.value));
          setShort(false);
          if (activate.isError) {
            activate.reset();
          }
        }}
      />
      <Button type="submit" large={!row} block={!row} data-testid="use-code" busy={activate.isPending}>
        {label}
      </Button>
    </form>
  );
}
