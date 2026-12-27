import { lazy, Suspense } from "react";
import { useMe } from "@/api/queries";
import { Button } from "@/components/ui/Button";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { problemMessage } from "@/lib/problems";
import { useTitle } from "@/lib/title";
import { AuthError } from "@/auth";
import { signInMessage } from "./messages";
import { SignInFrame } from "./SignInFrame";

const Form = lazy(() =>
  import("./NewPasswordForm").then((module) => ({
    default: (props: { email: string; username: string | null; onDone: () => void }) => (
      <module.NewPasswordForm
        email={props.email}
        username={props.username}
        submit="Save password"
        large
        save={async (password) => {
          await module.setPassword(password);
          props.onDone();
        }}
        say={(failure) => (failure instanceof AuthError ? signInMessage(failure) : problemMessage(failure))}
      />
    ),
  })),
);

/**
 * "Choose a password", after a code has proved the email (ADR 0084): the last step of signing up, or what forgetting one
 * leads to. Skipping it is fine: a code signs in too.
 */
export function ChoosePassword({ onDone }: { onDone: () => void }) {
  useTitle("Choose a password");
  const me = useMe();
  return (
    <SignInFrame
      title="Choose a password"
      lede="Next time, sign in with your email and this password. A code sent to your email works too."
    >
      <div className="flex flex-col gap-2" data-testid="choose-password">
        <Suspense fallback={<FormSkeleton />}>
          {me.data?.email ? (
            <Form email={me.data.email} username={me.data.username ?? null} onDone={onDone} />
          ) : (
            <FormSkeleton />
          )}
        </Suspense>
        <Button variant="ghost" large block data-testid="skip-password" onClick={onDone}>
          Skip for now
        </Button>
      </div>
    </SignInFrame>
  );
}

function FormSkeleton() {
  return (
    <div className="flex flex-col gap-4" role="status" aria-label="Loading the password form">
      <div className="field">
        <SkeletonLine size="small" width="w-1/3" />
        <div className="h-10 pointer-coarse:h-touch rounded-control border border-hairline bg-surface-1" />
        <SkeletonLine size="caption" width="w-1/3" />
      </div>
      <div className="h-10 pointer-coarse:h-touch rounded-control border border-hairline bg-surface-1" />
    </div>
  );
}
