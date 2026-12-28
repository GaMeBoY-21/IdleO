# Generated from api/problems.json by scripts/generate.py. Do not edit; run it again after the contract changes.
"""One exception class for each problem type in the API's catalog (docs/api/problems.md)."""

from __future__ import annotations

from idleo._problem import IdleoError


class ValidationFailed(IdleoError):
    """The request has invalid fields (HTTP 400)."""

    slug = "validation-failed"
    status = 400
    title = "The request has invalid fields"


class MalformedRequest(IdleoError):
    """The request can't be read (HTTP 400)."""

    slug = "malformed-request"
    status = 400
    title = "The request can't be read"


class Unauthenticated(IdleoError):
    """Sign-in required (HTTP 401)."""

    slug = "unauthenticated"
    status = 401
    title = "Sign-in required"


class AccountSuspended(IdleoError):
    """Account suspended (HTTP 403)."""

    slug = "account-suspended"
    status = 403
    title = "Account suspended"


class EmailNotVerified(IdleoError):
    """Email not verified (HTTP 403)."""

    slug = "email-not-verified"
    status = 403
    title = "Email not verified"


class InviteRequired(IdleoError):
    """Invite code required (HTTP 403)."""

    slug = "invite-required"
    status = 403
    title = "Invite code required"


class InviteInvalid(IdleoError):
    """Invite code not accepted (HTTP 400)."""

    slug = "invite-invalid"
    status = 400
    title = "Invite code not accepted"


class SideNotUnlocked(IdleoError):
    """Not open for this account yet (HTTP 403)."""

    slug = "side-not-unlocked"
    status = 403
    title = "Not open for this account yet"


class TermsNotAccepted(IdleoError):
    """Accept the Terms first (HTTP 403)."""

    slug = "terms-not-accepted"
    status = 403
    title = "Accept the Terms first"


class NoticesChanged(IdleoError):
    """The Terms or privacy notice changed (HTTP 409)."""

    slug = "notices-changed"
    status = 409
    title = "The Terms or privacy notice changed"


class AgeNotConfirmed(IdleoError):
    """Age not confirmed (HTTP 422)."""

    slug = "age-not-confirmed"
    status = 422
    title = "Age not confirmed"


class UsernameRequired(IdleoError):
    """Choose a username first (HTTP 403)."""

    slug = "username-required"
    status = 403
    title = "Choose a username first"


class UsernameTaken(IdleoError):
    """Username taken (HTTP 409)."""

    slug = "username-taken"
    status = 409
    title = "Username taken"


class UsernameReserved(IdleoError):
    """Username kept for IdleO (HTTP 422)."""

    slug = "username-reserved"
    status = 422
    title = "Username kept for IdleO"


class UsernameInvalid(IdleoError):
    """Username not allowed (HTTP 422)."""

    slug = "username-invalid"
    status = 422
    title = "Username not allowed"


class UsernameChangeTooSoon(IdleoError):
    """Username changed recently (HTTP 409)."""

    slug = "username-change-too-soon"
    status = 409
    title = "Username changed recently"


class MessageHoldsContactDetails(IdleoError):
    """Contact details held back (HTTP 422)."""

    slug = "message-holds-contact-details"
    status = 422
    title = "Contact details held back"


class MessagesBlocked(IdleoError):
    """Messages blocked (HTTP 409)."""

    slug = "messages-blocked"
    status = 409
    title = "Messages blocked"


class MessagesRestricted(IdleoError):
    """Messages restricted (HTTP 403)."""

    slug = "messages-restricted"
    status = 403
    title = "Messages restricted"


class TooManyMessages(IdleoError):
    """Too many messages (HTTP 429)."""

    slug = "too-many-messages"
    status = 429
    title = "Too many messages"


class FreshSignInRequired(IdleoError):
    """Sign in again first (HTTP 403)."""

    slug = "fresh-sign-in-required"
    status = 403
    title = "Sign in again first"


class NumberCheckRequired(IdleoError):
    """Continue with a code sent to your email (HTTP 403)."""

    slug = "number-check-required"
    status = 403
    title = "Continue with a code sent to your email"


class EmailRequired(IdleoError):
    """Add your email first (HTTP 403)."""

    slug = "email-required"
    status = 403
    title = "Add your email first"


class AccountCheckRequired(IdleoError):
    """Support has to check the account (HTTP 403)."""

    slug = "account-check-required"
    status = 403
    title = "Support has to check the account"


class NumberRefused(IdleoError):
    """This number can't sign in to this account (HTTP 403)."""

    slug = "number-refused"
    status = 403
    title = "This number can't sign in to this account"


class LastWayIn(IdleoError):
    """That's the last way in (HTTP 409)."""

    slug = "last-way-in"
    status = 409
    title = "That's the last way in"


class EmailKept(IdleoError):
    """The email can be changed, not removed (HTTP 409)."""

    slug = "email-kept"
    status = 409
    title = "The email can be changed, not removed"


class PhoneCodesPaused(IdleoError):
    """Phone sign-in is paused for now (HTTP 503)."""

    slug = "phone-codes-paused"
    status = 503
    title = "Phone sign-in is paused for now"


class EmailCodesPaused(IdleoError):
    """Codes by email are paused for now (HTTP 503)."""

    slug = "email-codes-paused"
    status = 503
    title = "Codes by email are paused for now"


class EmailCodeNotSent(IdleoError):
    """The code couldn't be sent (HTTP 503)."""

    slug = "email-code-not-sent"
    status = 503
    title = "The code couldn't be sent"


class EmailCodeWrong(IdleoError):
    """That code isn't right (HTTP 400)."""

    slug = "email-code-wrong"
    status = 400
    title = "That code isn't right"


class EmailCodeEnded(IdleoError):
    """That code doesn't work any more (HTTP 410)."""

    slug = "email-code-ended"
    status = 410
    title = "That code doesn't work any more"


class AccountHasHistory(IdleoError):
    """Both accounts have been used (HTTP 409)."""

    slug = "account-has-history"
    status = 409
    title = "Both accounts have been used"


class SignInProofInvalid(IdleoError):
    """That sign-in can't be used (HTTP 400)."""

    slug = "sign-in-proof-invalid"
    status = 400
    title = "That sign-in can't be used"


class ExportInProgress(IdleoError):
    """An export is being made (HTTP 409)."""

    slug = "export-in-progress"
    status = 409
    title = "An export is being made"


class ExportTooSoon(IdleoError):
    """One export a day (HTTP 429)."""

    slug = "export-too-soon"
    status = 429
    title = "One export a day"


class DeletionBlocked(IdleoError):
    """The account can't be deleted yet (HTTP 409)."""

    slug = "deletion-blocked"
    status = 409
    title = "The account can't be deleted yet"


class DeletionAlreadyRequested(IdleoError):
    """Deletion already asked for (HTTP 409)."""

    slug = "deletion-already-requested"
    status = 409
    title = "Deletion already asked for"


class DeletionLinkInvalid(IdleoError):
    """That link doesn't work (HTTP 400)."""

    slug = "deletion-link-invalid"
    status = 400
    title = "That link doesn't work"


class NoDeletionPending(IdleoError):
    """No deletion to cancel (HTTP 409)."""

    slug = "no-deletion-pending"
    status = 409
    title = "No deletion to cancel"


class MessageLooksAutomated(IdleoError):
    """That looked automated (HTTP 422)."""

    slug = "message-looks-automated"
    status = 422
    title = "That looked automated"


class TooManyAttempts(IdleoError):
    """Too many attempts (HTTP 429)."""

    slug = "too-many-attempts"
    status = 429
    title = "Too many attempts"


class BrowserSignInRequired(IdleoError):
    """Sign in with a browser for this (HTTP 403)."""

    slug = "browser-sign-in-required"
    status = 403
    title = "Sign in with a browser for this"


class ApiKeyReadOnly(IdleoError):
    """This key can only read (HTTP 403)."""

    slug = "api-key-read-only"
    status = 403
    title = "This key can only read"


class ApiKeyScope(IdleoError):
    """This key wasn't made for that (HTTP 403)."""

    slug = "api-key-scope"
    status = 403
    title = "This key wasn't made for that"


class KeyLimitReached(IdleoError):
    """Over this key's monthly limit (HTTP 409)."""

    slug = "key-limit-reached"
    status = 409
    title = "Over this key's monthly limit"


class AccessDenied(IdleoError):
    """Access denied (HTTP 403)."""

    slug = "access-denied"
    status = 403
    title = "Access denied"


class NotFound(IdleoError):
    """Not found (HTTP 404)."""

    slug = "not-found"
    status = 404
    title = "Not found"


class MethodNotAllowed(IdleoError):
    """Method not allowed (HTTP 405)."""

    slug = "method-not-allowed"
    status = 405
    title = "Method not allowed"


class NotAcceptable(IdleoError):
    """Not acceptable (HTTP 406)."""

    slug = "not-acceptable"
    status = 406
    title = "Not acceptable"


class UnsupportedMediaType(IdleoError):
    """Unsupported media type (HTTP 415)."""

    slug = "unsupported-media-type"
    status = 415
    title = "Unsupported media type"


class NotificationLocked(IdleoError):
    """That notification can't be turned off (HTTP 422)."""

    slug = "notification-locked"
    status = 422
    title = "That notification can't be turned off"


class TooManyApiKeys(IdleoError):
    """Too many API keys (HTTP 409)."""

    slug = "too-many-api-keys"
    status = 409
    title = "Too many API keys"


class AuthorizationPending(IdleoError):
    """Waiting for approval (HTTP 400)."""

    slug = "authorization-pending"
    status = 400
    title = "Waiting for approval"


class HostLinkDenied(IdleoError):
    """Link denied (HTTP 400)."""

    slug = "host-link-denied"
    status = 400
    title = "Link denied"


class HostLinkExpired(IdleoError):
    """Link expired or used (HTTP 400)."""

    slug = "host-link-expired"
    status = 400
    title = "Link expired or used"


class HostLinkApproved(IdleoError):
    """Link already approved (HTTP 409)."""

    slug = "host-link-approved"
    status = 409
    title = "Link already approved"


class CliLoginExpired(IdleoError):
    """CLI sign-in expired or used (HTTP 400)."""

    slug = "cli-login-expired"
    status = 400
    title = "CLI sign-in expired or used"


class RateLimited(IdleoError):
    """Too many requests (HTTP 429)."""

    slug = "rate-limited"
    status = 429
    title = "Too many requests"


class IdempotencyKeyInvalid(IdleoError):
    """Idempotency-Key missing or invalid (HTTP 400)."""

    slug = "idempotency-key-invalid"
    status = 400
    title = "Idempotency-Key missing or invalid"


class RequestInProgress(IdleoError):
    """Request still in progress (HTTP 409)."""

    slug = "request-in-progress"
    status = 409
    title = "Request still in progress"


class SecretShownOnce(IdleoError):
    """Already created; its secret was shown once (HTTP 409)."""

    slug = "secret-shown-once"
    status = 409
    title = "Already created; its secret was shown once"


class IdempotencyKeyReused(IdleoError):
    """Idempotency-Key used for another request (HTTP 422)."""

    slug = "idempotency-key-reused"
    status = 422
    title = "Idempotency-Key used for another request"


class VersionRequired(IdleoError):
    """If-Match required (HTTP 428)."""

    slug = "version-required"
    status = 428
    title = "If-Match required"


class VersionStale(IdleoError):
    """Changed since it was read (HTTP 412)."""

    slug = "version-stale"
    status = 412
    title = "Changed since it was read"


class InsufficientCredit(IdleoError):
    """Not enough credit (HTTP 402)."""

    slug = "insufficient-credit"
    status = 402
    title = "Not enough credit"


class NoGpuFree(IdleoError):
    """No GPU is free (HTTP 409)."""

    slug = "no-gpu-free"
    status = 409
    title = "No GPU is free"


class GpuGone(IdleoError):
    """That GPU isn't free any more (HTTP 409)."""

    slug = "gpu-gone"
    status = 409
    title = "That GPU isn't free any more"


class GpuPriceChanged(IdleoError):
    """That GPU's price changed (HTTP 409)."""

    slug = "gpu-price-changed"
    status = 409
    title = "That GPU's price changed"


class GpuCannotRun(IdleoError):
    """That GPU can't run this job (HTTP 409)."""

    slug = "gpu-cannot-run"
    status = 409
    title = "That GPU can't run this job"


class OwnGpu(IdleoError):
    """That's your own laptop (HTTP 409)."""

    slug = "own-gpu"
    status = 409
    title = "That's your own laptop"


class RatesChanged(IdleoError):
    """Exchange rates changed (HTTP 409)."""

    slug = "rates-changed"
    status = 409
    title = "Exchange rates changed"


class CountryNotOpen(IdleoError):
    """Not open in your country yet (HTTP 403)."""

    slug = "country-not-open"
    status = 403
    title = "Not open in your country yet"


class CountryChangeRefused(IdleoError):
    """Your country can't be changed now (HTTP 409)."""

    slug = "country-change-refused"
    status = 409
    title = "Your country can't be changed now"


class AccountUnderReview(IdleoError):
    """We're checking your account (HTTP 409)."""

    slug = "account-under-review"
    status = 409
    title = "We're checking your account"


class SessionNotCancellable(IdleoError):
    """Session can't be cancelled (HTTP 409)."""

    slug = "session-not-cancellable"
    status = 409
    title = "Session can't be cancelled"


class SessionNotRunning(IdleoError):
    """Session isn't running (HTTP 409)."""

    slug = "session-not-running"
    status = 409
    title = "Session isn't running"


class OutputsNotReady(IdleoError):
    """Outputs not ready (HTTP 409)."""

    slug = "outputs-not-ready"
    status = 409
    title = "Outputs not ready"


class InputNotAccepted(IdleoError):
    """Template takes no such input (HTTP 400)."""

    slug = "input-not-accepted"
    status = 400
    title = "Template takes no such input"


class SiteNotAllowed(IdleoError):
    """That site can't be on the job's list (HTTP 400)."""

    slug = "site-not-allowed"
    status = 400
    title = "That site can't be on the job's list"


class TokenInParameter(IdleoError):
    """That looks like a token (HTTP 400)."""

    slug = "token-in-parameter"
    status = 400
    title = "That looks like a token"


class SecretsUnavailable(IdleoError):
    """Secrets can't be saved yet (HTTP 503)."""

    slug = "secrets-unavailable"
    status = 503
    title = "Secrets can't be saved yet"


class TooManySecrets(IdleoError):
    """Too many secrets (HTTP 409)."""

    slug = "too-many-secrets"
    status = 409
    title = "Too many secrets"


class SecretInUse(IdleoError):
    """A session is using this secret (HTTP 409)."""

    slug = "secret-in-use"
    status = 409
    title = "A session is using this secret"


class InputNotUsable(IdleoError):
    """That isn't what this input needs (HTTP 422)."""

    slug = "input-not-usable"
    status = 422
    title = "That isn't what this input needs"


class InputRequired(IdleoError):
    """Input required (HTTP 400)."""

    slug = "input-required"
    status = 400
    title = "Input required"


class InputTooLarge(IdleoError):
    """Input too large (HTTP 400)."""

    slug = "input-too-large"
    status = 400
    title = "Input too large"


class UploadNotReady(IdleoError):
    """Upload not ready (HTTP 409)."""

    slug = "upload-not-ready"
    status = 409
    title = "Upload not ready"


class UploadPartsInvalid(IdleoError):
    """Upload parts don't make the file (HTTP 400)."""

    slug = "upload-parts-invalid"
    status = 400
    title = "Upload parts don't make the file"


class UploadInUse(IdleoError):
    """Upload in use (HTTP 409)."""

    slug = "upload-in-use"
    status = 409
    title = "Upload in use"


class UploadQuotaExceeded(IdleoError):
    """Upload quota reached (HTTP 409)."""

    slug = "upload-quota-exceeded"
    status = 409
    title = "Upload quota reached"


class StorageFull(IdleoError):
    """Storage is full (HTTP 409)."""

    slug = "storage-full"
    status = 409
    title = "Storage is full"


class TooManyNewSessions(IdleoError):
    """Too many new sessions (HTTP 429)."""

    slug = "too-many-new-sessions"
    status = 429
    title = "Too many new sessions"


class TooManySessions(IdleoError):
    """Too many sessions at once (HTTP 409)."""

    slug = "too-many-sessions"
    status = 409
    title = "Too many sessions at once"


class TooManyStreams(IdleoError):
    """Too many open streams (HTTP 429)."""

    slug = "too-many-streams"
    status = 429
    title = "Too many open streams"


class PaymentsUnavailable(IdleoError):
    """Payments unavailable (HTTP 503)."""

    slug = "payments-unavailable"
    status = 503
    title = "Payments unavailable"


class TopUpOutOfLimits(IdleoError):
    """Top-up outside the limits (HTTP 422)."""

    slug = "top-up-out-of-limits"
    status = 422
    title = "Top-up outside the limits"


class TooManyFailedPayments(IdleoError):
    """Too many failed payments (HTTP 429)."""

    slug = "too-many-failed-payments"
    status = 429
    title = "Too many failed payments"


class PaymentNotVerified(IdleoError):
    """Payment not verified (HTTP 422)."""

    slug = "payment-not-verified"
    status = 422
    title = "Payment not verified"


class RefundAlreadyRequested(IdleoError):
    """A refund is already on its way (HTTP 409)."""

    slug = "refund-already-requested"
    status = 409
    title = "A refund is already on its way"


class NothingToRefund(IdleoError):
    """No bought credit to refund (HTTP 422)."""

    slug = "nothing-to-refund"
    status = 422
    title = "No bought credit to refund"


class BillingDetailsRequired(IdleoError):
    """Billing details needed (HTTP 409)."""

    slug = "billing-details-required"
    status = 409
    title = "Billing details needed"


class PanRequired(IdleoError):
    """Verified PAN needed (HTTP 409)."""

    slug = "pan-required"
    status = 409
    title = "Verified PAN needed"


class VerifiedPanRequired(IdleoError):
    """Verify your PAN to use your own image (HTTP 403)."""

    slug = "verified-pan-required"
    status = 403
    title = "Verify your PAN to use your own image"


class ImageNotReady(IdleoError):
    """Image not checked yet (HTTP 409)."""

    slug = "image-not-ready"
    status = 409
    title = "Image not checked yet"


class ImageBlocked(IdleoError):
    """Image blocked (HTTP 422)."""

    slug = "image-blocked"
    status = 422
    title = "Image blocked"


class PayoutsUnavailable(IdleoError):
    """Payouts unavailable (HTTP 503)."""

    slug = "payouts-unavailable"
    status = 503
    title = "Payouts unavailable"


class PanNotVerified(IdleoError):
    """PAN not verified yet (HTTP 409)."""

    slug = "pan-not-verified"
    status = 409
    title = "PAN not verified yet"


class PanAlreadyVerified(IdleoError):
    """PAN already verified (HTTP 409)."""

    slug = "pan-already-verified"
    status = 409
    title = "PAN already verified"


class TooManyUpiChecks(IdleoError):
    """Too many UPI ID checks (HTTP 429)."""

    slug = "too-many-upi-checks"
    status = 429
    title = "Too many UPI ID checks"


class UpiCheckNotUsable(IdleoError):
    """That check can't be used (HTTP 409)."""

    slug = "upi-check-not-usable"
    status = 409
    title = "That check can't be used"


class PayoutInProgress(IdleoError):
    """A payout is on its way (HTTP 409)."""

    slug = "payout-in-progress"
    status = 409
    title = "A payout is on its way"


class HostBusy(IdleoError):
    """The host is running a session (HTTP 409)."""

    slug = "host-busy"
    status = 409
    title = "The host is running a session"


class HostRemoved(IdleoError):
    """The host was removed (HTTP 410)."""

    slug = "host-removed"
    status = 410
    title = "The host was removed"


class HostNoGpu(IdleoError):
    """The host hasn't reported a GPU (HTTP 409)."""

    slug = "host-no-gpu"
    status = 409
    title = "The host hasn't reported a GPU"


class HostOffline(IdleoError):
    """The host isn't connected (HTTP 409)."""

    slug = "host-offline"
    status = 409
    title = "The host isn't connected"


class SelfTestRunning(IdleoError):
    """A self-test is already running (HTTP 409)."""

    slug = "self-test-running"
    status = 409
    title = "A self-test is already running"


class SelfTestLimit(IdleoError):
    """Too many self-tests today (HTTP 429)."""

    slug = "self-test-limit"
    status = 429
    title = "Too many self-tests today"


class PauseTooLong(IdleoError):
    """The pause is too long (HTTP 400)."""

    slug = "pause-too-long"
    status = 400
    title = "The pause is too long"


class NoAgentRelease(IdleoError):
    """No release yet (HTTP 404)."""

    slug = "no-agent-release"
    status = 404
    title = "No release yet"


class InstallEventsFull(IdleoError):
    """Too many events for this install (HTTP 422)."""

    slug = "install-events-full"
    status = 422
    title = "Too many events for this install"


class RequestTooLarge(IdleoError):
    """The request is too large (HTTP 413)."""

    slug = "request-too-large"
    status = 413
    title = "The request is too large"


class SessionNotRateable(IdleoError):
    """This session can't be rated (HTTP 409)."""

    slug = "session-not-rateable"
    status = 409
    title = "This session can't be rated"


class RatingClosed(IdleoError):
    """Too late to rate this session (HTTP 409)."""

    slug = "rating-closed"
    status = 409
    title = "Too late to rate this session"


class ReportWindowClosed(IdleoError):
    """Too late to report this session (HTTP 409)."""

    slug = "report-window-closed"
    status = 409
    title = "Too late to report this session"


class ReportAlreadyOpen(IdleoError):
    """This session already has an open report (HTTP 409)."""

    slug = "report-already-open"
    status = 409
    title = "This session already has an open report"


class ReportAlreadyMade(IdleoError):
    """This session has already been reported (HTTP 409)."""

    slug = "report-already-made"
    status = 409
    title = "This session has already been reported"


class AdminCodeInvalid(IdleoError):
    """Code not accepted (HTTP 400)."""

    slug = "admin-code-invalid"
    status = 400
    title = "Code not accepted"


class SecondFactorExists(IdleoError):
    """Second factor already set up (HTTP 409)."""

    slug = "second-factor-exists"
    status = 409
    title = "Second factor already set up"


class SecondFactorMissing(IdleoError):
    """Second factor not set up (HTTP 409)."""

    slug = "second-factor-missing"
    status = 409
    title = "Second factor not set up"


class AdminPermissionRequired(IdleoError):
    """You don't have the permission for this (HTTP 403)."""

    slug = "admin-permission-required"
    status = 403
    title = "You don't have the permission for this"


class StepUpRequired(IdleoError):
    """Confirm it's you (HTTP 403)."""

    slug = "step-up-required"
    status = 403
    title = "Confirm it's you"


class PasskeyNotAccepted(IdleoError):
    """Passkey not accepted (HTTP 400)."""

    slug = "passkey-not-accepted"
    status = 400
    title = "Passkey not accepted"


class ActionRefused(IdleoError):
    """Action refused (HTTP 409)."""

    slug = "action-refused"
    status = 409
    title = "Action refused"


class Paused(IdleoError):
    """Paused (HTTP 503)."""

    slug = "paused"
    status = 503
    title = "Paused"


class Maintenance(IdleoError):
    """Down for maintenance (HTTP 503)."""

    slug = "maintenance"
    status = 503
    title = "Down for maintenance"


class StorageUnavailable(IdleoError):
    """Storage unavailable (HTTP 503)."""

    slug = "storage-unavailable"
    status = 503
    title = "Storage unavailable"


class InternalError(IdleoError):
    """Internal error (HTTP 500)."""

    slug = "internal-error"
    status = 500
    title = "Internal error"


__all__ = [
    "ValidationFailed",
    "MalformedRequest",
    "Unauthenticated",
    "AccountSuspended",
    "EmailNotVerified",
    "InviteRequired",
    "InviteInvalid",
    "SideNotUnlocked",
    "TermsNotAccepted",
    "NoticesChanged",
    "AgeNotConfirmed",
    "UsernameRequired",
    "UsernameTaken",
    "UsernameReserved",
    "UsernameInvalid",
    "UsernameChangeTooSoon",
    "MessageHoldsContactDetails",
    "MessagesBlocked",
    "MessagesRestricted",
    "TooManyMessages",
    "FreshSignInRequired",
    "NumberCheckRequired",
    "EmailRequired",
    "AccountCheckRequired",
    "NumberRefused",
    "LastWayIn",
    "EmailKept",
    "PhoneCodesPaused",
    "EmailCodesPaused",
    "EmailCodeNotSent",
    "EmailCodeWrong",
    "EmailCodeEnded",
    "AccountHasHistory",
    "SignInProofInvalid",
    "ExportInProgress",
    "ExportTooSoon",
    "DeletionBlocked",
    "DeletionAlreadyRequested",
    "DeletionLinkInvalid",
    "NoDeletionPending",
    "MessageLooksAutomated",
    "TooManyAttempts",
    "BrowserSignInRequired",
    "ApiKeyReadOnly",
    "ApiKeyScope",
    "KeyLimitReached",
    "AccessDenied",
    "NotFound",
    "MethodNotAllowed",
    "NotAcceptable",
    "UnsupportedMediaType",
    "NotificationLocked",
    "TooManyApiKeys",
    "AuthorizationPending",
    "HostLinkDenied",
    "HostLinkExpired",
    "HostLinkApproved",
    "CliLoginExpired",
    "RateLimited",
    "IdempotencyKeyInvalid",
    "RequestInProgress",
    "SecretShownOnce",
    "IdempotencyKeyReused",
    "VersionRequired",
    "VersionStale",
    "InsufficientCredit",
    "NoGpuFree",
    "GpuGone",
    "GpuPriceChanged",
    "GpuCannotRun",
    "OwnGpu",
    "RatesChanged",
    "CountryNotOpen",
    "CountryChangeRefused",
    "AccountUnderReview",
    "SessionNotCancellable",
    "SessionNotRunning",
    "OutputsNotReady",
    "InputNotAccepted",
    "SiteNotAllowed",
    "TokenInParameter",
    "SecretsUnavailable",
    "TooManySecrets",
    "SecretInUse",
    "InputNotUsable",
    "InputRequired",
    "InputTooLarge",
    "UploadNotReady",
    "UploadPartsInvalid",
    "UploadInUse",
    "UploadQuotaExceeded",
    "StorageFull",
    "TooManyNewSessions",
    "TooManySessions",
    "TooManyStreams",
    "PaymentsUnavailable",
    "TopUpOutOfLimits",
    "TooManyFailedPayments",
    "PaymentNotVerified",
    "RefundAlreadyRequested",
    "NothingToRefund",
    "BillingDetailsRequired",
    "PanRequired",
    "VerifiedPanRequired",
    "ImageNotReady",
    "ImageBlocked",
    "PayoutsUnavailable",
    "PanNotVerified",
    "PanAlreadyVerified",
    "TooManyUpiChecks",
    "UpiCheckNotUsable",
    "PayoutInProgress",
    "HostBusy",
    "HostRemoved",
    "HostNoGpu",
    "HostOffline",
    "SelfTestRunning",
    "SelfTestLimit",
    "PauseTooLong",
    "NoAgentRelease",
    "InstallEventsFull",
    "RequestTooLarge",
    "SessionNotRateable",
    "RatingClosed",
    "ReportWindowClosed",
    "ReportAlreadyOpen",
    "ReportAlreadyMade",
    "AdminCodeInvalid",
    "SecondFactorExists",
    "SecondFactorMissing",
    "AdminPermissionRequired",
    "StepUpRequired",
    "PasskeyNotAccepted",
    "ActionRefused",
    "Paused",
    "Maintenance",
    "StorageUnavailable",
    "InternalError",
]

PROBLEMS: dict[str, type[IdleoError]] = {
    "validation-failed": ValidationFailed,
    "malformed-request": MalformedRequest,
    "unauthenticated": Unauthenticated,
    "account-suspended": AccountSuspended,
    "email-not-verified": EmailNotVerified,
    "invite-required": InviteRequired,
    "invite-invalid": InviteInvalid,
    "side-not-unlocked": SideNotUnlocked,
    "terms-not-accepted": TermsNotAccepted,
    "notices-changed": NoticesChanged,
    "age-not-confirmed": AgeNotConfirmed,
    "username-required": UsernameRequired,
    "username-taken": UsernameTaken,
    "username-reserved": UsernameReserved,
    "username-invalid": UsernameInvalid,
    "username-change-too-soon": UsernameChangeTooSoon,
    "message-holds-contact-details": MessageHoldsContactDetails,
    "messages-blocked": MessagesBlocked,
    "messages-restricted": MessagesRestricted,
    "too-many-messages": TooManyMessages,
    "fresh-sign-in-required": FreshSignInRequired,
    "number-check-required": NumberCheckRequired,
    "email-required": EmailRequired,
    "account-check-required": AccountCheckRequired,
    "number-refused": NumberRefused,
    "last-way-in": LastWayIn,
    "email-kept": EmailKept,
    "phone-codes-paused": PhoneCodesPaused,
    "email-codes-paused": EmailCodesPaused,
    "email-code-not-sent": EmailCodeNotSent,
    "email-code-wrong": EmailCodeWrong,
    "email-code-ended": EmailCodeEnded,
    "account-has-history": AccountHasHistory,
    "sign-in-proof-invalid": SignInProofInvalid,
    "export-in-progress": ExportInProgress,
    "export-too-soon": ExportTooSoon,
    "deletion-blocked": DeletionBlocked,
    "deletion-already-requested": DeletionAlreadyRequested,
    "deletion-link-invalid": DeletionLinkInvalid,
    "no-deletion-pending": NoDeletionPending,
    "message-looks-automated": MessageLooksAutomated,
    "too-many-attempts": TooManyAttempts,
    "browser-sign-in-required": BrowserSignInRequired,
    "api-key-read-only": ApiKeyReadOnly,
    "api-key-scope": ApiKeyScope,
    "key-limit-reached": KeyLimitReached,
    "access-denied": AccessDenied,
    "not-found": NotFound,
    "method-not-allowed": MethodNotAllowed,
    "not-acceptable": NotAcceptable,
    "unsupported-media-type": UnsupportedMediaType,
    "notification-locked": NotificationLocked,
    "too-many-api-keys": TooManyApiKeys,
    "authorization-pending": AuthorizationPending,
    "host-link-denied": HostLinkDenied,
    "host-link-expired": HostLinkExpired,
    "host-link-approved": HostLinkApproved,
    "cli-login-expired": CliLoginExpired,
    "rate-limited": RateLimited,
    "idempotency-key-invalid": IdempotencyKeyInvalid,
    "request-in-progress": RequestInProgress,
    "secret-shown-once": SecretShownOnce,
    "idempotency-key-reused": IdempotencyKeyReused,
    "version-required": VersionRequired,
    "version-stale": VersionStale,
    "insufficient-credit": InsufficientCredit,
    "no-gpu-free": NoGpuFree,
    "gpu-gone": GpuGone,
    "gpu-price-changed": GpuPriceChanged,
    "gpu-cannot-run": GpuCannotRun,
    "own-gpu": OwnGpu,
    "rates-changed": RatesChanged,
    "country-not-open": CountryNotOpen,
    "country-change-refused": CountryChangeRefused,
    "account-under-review": AccountUnderReview,
    "session-not-cancellable": SessionNotCancellable,
    "session-not-running": SessionNotRunning,
    "outputs-not-ready": OutputsNotReady,
    "input-not-accepted": InputNotAccepted,
    "site-not-allowed": SiteNotAllowed,
    "token-in-parameter": TokenInParameter,
    "secrets-unavailable": SecretsUnavailable,
    "too-many-secrets": TooManySecrets,
    "secret-in-use": SecretInUse,
    "input-not-usable": InputNotUsable,
    "input-required": InputRequired,
    "input-too-large": InputTooLarge,
    "upload-not-ready": UploadNotReady,
    "upload-parts-invalid": UploadPartsInvalid,
    "upload-in-use": UploadInUse,
    "upload-quota-exceeded": UploadQuotaExceeded,
    "storage-full": StorageFull,
    "too-many-new-sessions": TooManyNewSessions,
    "too-many-sessions": TooManySessions,
    "too-many-streams": TooManyStreams,
    "payments-unavailable": PaymentsUnavailable,
    "top-up-out-of-limits": TopUpOutOfLimits,
    "too-many-failed-payments": TooManyFailedPayments,
    "payment-not-verified": PaymentNotVerified,
    "refund-already-requested": RefundAlreadyRequested,
    "nothing-to-refund": NothingToRefund,
    "billing-details-required": BillingDetailsRequired,
    "pan-required": PanRequired,
    "verified-pan-required": VerifiedPanRequired,
    "image-not-ready": ImageNotReady,
    "image-blocked": ImageBlocked,
    "payouts-unavailable": PayoutsUnavailable,
    "pan-not-verified": PanNotVerified,
    "pan-already-verified": PanAlreadyVerified,
    "too-many-upi-checks": TooManyUpiChecks,
    "upi-check-not-usable": UpiCheckNotUsable,
    "payout-in-progress": PayoutInProgress,
    "host-busy": HostBusy,
    "host-removed": HostRemoved,
    "host-no-gpu": HostNoGpu,
    "host-offline": HostOffline,
    "self-test-running": SelfTestRunning,
    "self-test-limit": SelfTestLimit,
    "pause-too-long": PauseTooLong,
    "no-agent-release": NoAgentRelease,
    "install-events-full": InstallEventsFull,
    "request-too-large": RequestTooLarge,
    "session-not-rateable": SessionNotRateable,
    "rating-closed": RatingClosed,
    "report-window-closed": ReportWindowClosed,
    "report-already-open": ReportAlreadyOpen,
    "report-already-made": ReportAlreadyMade,
    "admin-code-invalid": AdminCodeInvalid,
    "second-factor-exists": SecondFactorExists,
    "second-factor-missing": SecondFactorMissing,
    "admin-permission-required": AdminPermissionRequired,
    "step-up-required": StepUpRequired,
    "passkey-not-accepted": PasskeyNotAccepted,
    "action-refused": ActionRefused,
    "paused": Paused,
    "maintenance": Maintenance,
    "storage-unavailable": StorageUnavailable,
    "internal-error": InternalError,
}
