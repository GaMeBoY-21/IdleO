package com.idleo.controlplane.privacy.internal;

import com.idleo.controlplane.ApiProblem;
import com.idleo.controlplane.Problem;
import com.idleo.controlplane.identity.BrowserSignInOnly;
import com.idleo.controlplane.identity.CurrentUser;
import com.idleo.controlplane.identity.FreshSignIn;
import com.idleo.controlplane.identity.OpenToWaitingUsers;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Moving an email or number here from another, empty account of the person's ({@link AccountMoves}, ADR 0068). */
@RestController
class AccountMovesController {

    private final AccountMoves moves;
    private final FreshSignIn fresh;

    AccountMovesController(AccountMoves moves, FreshSignIn fresh) {
        this.moves = moves;
        this.fresh = fresh;
    }

    /** @param otherSignIn an ID token from signing in to the other account just now */
    record MoveRequest(@NotBlank @Size(max = 8192) String otherSignIn) {}

    /**
     * Closes the other account, when it's empty, so its email or number can be linked to this one: 204. 403 {@code
     * fresh-sign-in-required} unless this sign-in is fresh too; 400 {@code sign-in-proof-invalid} for a token that isn't a
     * recent sign-in to another account; 409 {@code account-has-history} when the other account has been used; 403 {@code
     * account-check-required} while support must check this one. Only in a browser.
     */
    @OpenToWaitingUsers
    @BrowserSignInOnly
    @PostMapping("/v1/me/account-moves")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void move(
            @AuthenticationPrincipal CurrentUser user,
            Authentication authentication,
            @Valid @RequestBody MoveRequest request) {
        if (!fresh.within(authentication, Deletions.FRESH)) {
            throw ApiProblem.of(
                    Problem.FRESH_SIGN_IN_REQUIRED,
                    "Sign in again or use your passkey, then try this within 10 minutes.");
        }
        moves.move(user.id(), request.otherSignIn());
    }
}
