import { ApiError } from "@/api/errors";
import { AuthError } from "@/auth";
import { problemMessage } from "@/lib/problems";
import { signInMessage } from "./messages";

/** What went wrong with a code by email (ADR 0084), and what to do next. The words never say whether an email has an account. */
export function codeMessage(error: unknown): string {
  if (error instanceof ApiError) {
    switch (error.type) {
      case "/problems/rate-limited":
        // Another within 30 seconds, or more than an hour's worth: the refusal doesn't say which.
        return "Use the newest code we sent, or wait a minute and ask again. After several codes, the wait is an hour.";
      case "/problems/validation-failed":
        return "We can't send to that address. Check it and try again.";
      default:
        return problemMessage(error);
    }
  }
  if (error instanceof AuthError) {
    // The code was right but its sign-in wasn't finished, and it works once.
    return error.code === "link-expired" || error.code === "link-used" || error.code === "wrong-email"
      ? "That code doesn't work any more. Send a new one."
      : (signInMessage(error) ?? "");
  }
  return problemMessage(error);
}
