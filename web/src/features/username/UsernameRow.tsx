import { useEffect, useRef, useState } from "react";
import { ApiError } from "@/api/errors";
import { normalised, SHORTEST, useChooseUsername, useUsernameCheck } from "@/api/usernames";
import { Banner } from "@/components/ui/Banner";
import { Button } from "@/components/ui/Button";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { ConfirmWithPasskey } from "@/features/account/ConfirmWithPasskey";
import { ROW } from "@/features/account/NameRow";
import { problemMessage } from "@/lib/problems";
import { formatDay } from "@/lib/time";
import { UsernameField } from "./UsernameField";

const FRESH = "/problems/fresh-sign-in-required";

/**
 * Account's Profile row for the username (ADR 0077): it changes at most once every 30 days, after a fresh sign-in, and the
 * old name is never anyone's again, so the row says when it can next change and asks before it does.
 */
export function UsernameRow({
  username,
  changeableFrom,
}: {
  /** Undefined until the account is in. */
  username: string | null | undefined;
  changeableFrom: string | null | undefined;
}) {
  const [editing, setEditing] = useState(false);
  const [typed, setTyped] = useState("");
  const check = useUsernameCheck(editing ? typed : "");
  const choose = useChooseUsername();
  const field = useRef<HTMLInputElement>(null);
  // The server says when it can next change only while that's still ahead.
  const waiting = changeableFrom != null;

  useEffect(() => {
    if (editing) {
      field.current?.focus();
    }
  }, [editing]);

  const close = () => {
    setEditing(false);
    setTyped("");
    choose.reset();
  };

  if (!editing) {
    return (
      <div className={ROW}>
        <div className="flex min-w-0 flex-1 flex-col gap-1">
          <p className="text-small font-medium text-ink-subtle">Username</p>
          {username === undefined ? (
            <SkeletonLine size="card" width="w-1/2" />
          ) : (
            <p className="text-body break-words text-ink">{username ? `@${username}` : "Not chosen yet"}</p>
          )}
          {/* A line whatever it says, so nothing below moves as the account arrives. */}
          <p className="min-h-4.5 text-caption text-ink-subtle">
            {waiting
              ? `You can change it from ${formatDay(changeableFrom)}.`
              : "It can change once every 30 days."}
          </p>
        </div>
        {username !== undefined && !waiting && (
          <Button variant="secondary" aria-label="Change your username" onClick={() => setEditing(true)}>
            Change
          </Button>
        )}
      </div>
    );
  }

  const name = normalised(typed);
  const fresh = choose.error instanceof ApiError && choose.error.type === FRESH;
  const refused = choose.isError && !fresh ? problemMessage(choose.error) : undefined;
  const save = () => choose.mutate(name, { onSuccess: close });

  return (
    <form
      noValidate
      className="flex flex-col gap-4 py-4"
      onSubmit={(event) => {
        event.preventDefault();
        if (name === username) {
          close();
          return;
        }
        if (name.length >= SHORTEST && !choose.isPending) {
          save();
        }
      }}
    >
      <UsernameField
        ref={field}
        value={typed}
        onChange={(value) => {
          setTyped(value);
          choose.reset();
        }}
        answer={check.answer}
        checking={check.checking}
        error={check.error}
        refused={refused}
      />
      <p className="text-caption text-ink-subtle">
        Others you rent with will see this. Don&apos;t use your real name. You can change it again after 30
        days, and your old name won&apos;t be anyone&apos;s again.
      </p>
      {fresh && (
        <>
          <Banner tone="warning">{problemMessage(choose.error)}</Banner>
          <ConfirmWithPasskey onConfirmed={save} />
        </>
      )}
      <div className="flex gap-2">
        <Button
          type="submit"
          busy={choose.isPending}
          disabled={check.answer !== undefined && check.answer.status !== "available"}
        >
          Save
        </Button>
        <Button variant="quiet" onClick={close} disabled={choose.isPending}>
          Cancel
        </Button>
      </div>
    </form>
  );
}
