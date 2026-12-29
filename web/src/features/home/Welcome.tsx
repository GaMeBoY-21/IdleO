import { useLocation } from "wouter";
import { useMe, useWallet } from "@/api/queries";
import { brand } from "@/brand/brand";
import { Button } from "@/components/ui/Button";
import { Money } from "@/components/ui/Money";
import { RequireAuth } from "@/components/shell/RequireAuth";
import { SkeletonLine } from "@/components/ui/Skeleton";
import { markWelcomed } from "@/features/after-sign-in";
import { SignInFrame } from "@/features/sign-in/SignInFrame";
import { useTitle } from "@/lib/title";

/** The first screen of a new account: what this is, the credit they start with, and one way on. Never a form. */
export function Welcome() {
  useTitle("Welcome");
  // Blank until sign-in is restored: a card with only its title would grow when the rest arrives.
  return (
    <RequireAuth fallback={<div className="min-h-dvh" />}>
      <WelcomeCard />
    </RequireAuth>
  );
}

const STEPS = [
  {
    title: "Pick a GPU",
    detail: "Each is someone's own laptop. Compare memory, price and speed, and rent the one you like.",
  },
  {
    title: "Bring your code",
    detail: "Run your project folder, or fine-tune a model on your data. Upload it from your laptop.",
  },
  { title: "Get your results", detail: "Watch it run, then download what it made." },
];

function WelcomeCard() {
  const [, navigate] = useLocation();
  const me = useMe();
  const wallet = useWallet();
  const leave = (to: string) => {
    if (me.data) {
      markWelcomed(me.data.id);
    }
    navigate(to, { replace: true });
  };

  return (
    <SignInFrame
      title={`Welcome to ${brand.name}`}
      lede="Run your code on idle gaming GPUs. Pay only for the minutes it runs."
    >
      <>
        <div className="flex min-h-12 items-center justify-center rounded-card border border-hairline bg-surface-1 px-4 text-center text-body">
          {wallet.data ? (
            wallet.data.availablePaise > 0 ? (
              <p>
                You have <Money paise={wallet.data.availablePaise} className="font-semibold" /> of credit to
                start with.
              </p>
            ) : (
              <p className="text-ink-subtle">Your credit will show on your home screen.</p>
            )
          ) : (
            <SkeletonLine size="body" width="w-3/4" />
          )}
        </div>
        <ol className="flex flex-col gap-4">
          {STEPS.map((step, index) => (
            <li key={step.title} className="flex gap-4">
              <span
                aria-hidden="true"
                className="flex size-6 shrink-0 items-center justify-center rounded-full border border-hairline-strong text-caption font-medium text-ink-subtle"
              >
                {index + 1}
              </span>
              <div>
                <p className="text-body font-medium">{step.title}</p>
                <p className="text-small text-ink-subtle">{step.detail}</p>
              </div>
            </li>
          ))}
        </ol>
        <div className="flex flex-col gap-2">
          <Button block large data-testid="pick-a-gpu" onClick={() => leave("/browse/")}>
            Pick a GPU
          </Button>
          <Button block large variant="ghost" data-testid="go-home" onClick={() => leave("/")}>
            Go to your home
          </Button>
        </div>
      </>
    </SignInFrame>
  );
}
