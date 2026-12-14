import { lazy, Suspense } from "react";
import { useAfterFirstScreen } from "@/lib/after-first-screen";

const MessagesCount = lazy(() => import("./MessagesCount"));

/** The slot for the unread count on Messages (ADR 0078): its code and its stream wait until the first screen is drawn. */
export function MessagesBadge() {
  return (
    useAfterFirstScreen() && (
      <Suspense>
        <MessagesCount />
      </Suspense>
    )
  );
}
