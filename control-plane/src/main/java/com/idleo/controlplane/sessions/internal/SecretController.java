package com.idleo.controlplane.sessions.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.BrowserSignInOnly;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.FreshSignIn;
import com.idleo.controlplane.identity.KeyScope;
import com.idleo.controlplane.identity.NeedsKeyScope;
import com.idleo.controlplane.identity.RequiresAcceptedTerms;
import com.idleo.controlplane.identity.RequiresUnlocked;
import com.idleo.controlplane.identity.Side;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * A renter's secrets for their jobs (ADR 0088). Nothing here answers with a value: a key may see the names, to name one in a
 * booking, and only a browser signed in within the last ten minutes may save one.
 */
@RestController
@RequestMapping("/v1/secrets")
class SecretController {

    static final Duration FRESH = Duration.ofMinutes(10);

    private final JobSecrets secrets;
    private final FreshSignIn fresh;

    SecretController(JobSecrets secrets, FreshSignIn fresh) {
        this.secrets = secrets;
        this.fresh = fresh;
    }

    /**
     * The caller's secrets by name.
     *
     * @param available whether secrets can be saved here yet
     * @param most the most an account keeps
     */
    record SecretList(List<JobSecrets.SavedSecret> secrets, boolean available, int most) {}

    /** A secret's value. */
    record SecretValue(
            @NotNull
            @Schema(
                    description =
                            "8 characters to 8 KB. Never shown again. The owner of the laptop a job runs on could "
                                    + "read it while the job runs: use a token that can only read, only what the job needs, and "
                                    + "revoke it afterwards. Never a password or a cloud account's admin key.")
            String value) {

        @Override
        public String toString() {
            return "SecretValue[value=(never printed)]";
        }
    }

    @NeedsKeyScope(KeyScope.SESSION_READ)
    @GetMapping
    SecretList list(@AuthenticationPrincipal CurrentUser user) {
        return new SecretList(secrets.of(user.id()), secrets.available(), JobSecrets.MOST_KEPT);
    }

    /**
     * Saves a secret under this name, in place of the one that's there. Only from a browser signed in in the last 10 minutes
     * (403 {@code fresh-sign-in-required}).
     */
    @RequiresAcceptedTerms
    @RequiresUnlocked(Side.RENTING)
    @BrowserSignInOnly
    @PutMapping("/{name}")
    JobSecrets.SavedSecret set(
            @AuthenticationPrincipal CurrentUser user,
            Authentication authentication,
            @PathVariable String name,
            @Valid @RequestBody SecretValue request) {
        if (!fresh.within(authentication, FRESH)) {
            throw ApiProblem.of(
                    Problem.FRESH_SIGN_IN_REQUIRED,
                    "Sign in again: saving a secret needs a sign-in in the last 10 minutes.");
        }
        return secrets.set(user.id(), name, request.value());
    }

    /** Deletes a secret; 409 {@code secret-in-use} while a session that hasn't ended names it. */
    @BrowserSignInOnly
    @DeleteMapping("/{name}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal CurrentUser user, @PathVariable String name) {
        secrets.delete(user.id(), name);
    }
}
