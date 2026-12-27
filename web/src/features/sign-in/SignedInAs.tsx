import { signOut } from "@/auth";

/** At the foot of a step of joining: whose account it is, and the way out of it. */
export function SignedInAs({ email }: { email: string | null }) {
  return (
    <p className="text-center text-caption text-ink-subtle">
      {email ? `Signed in as ${email}. ` : ""}
      <button type="button" className="underline pointer-coarse:min-h-touch" onClick={() => void signOut()}>
        Sign out
      </button>
    </p>
  );
}
