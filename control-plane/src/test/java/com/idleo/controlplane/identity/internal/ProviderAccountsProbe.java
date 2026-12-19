package com.idleo.controlplane.identity.internal;

import com.idleo.controlplane.identity.SignInAccounts;
import java.util.List;

/** What the development sign-in provider was asked to delete or lock down, for tests outside this package (ADR 0037, 0068). */
public final class ProviderAccountsProbe {

    private ProviderAccountsProbe() {}

    public static List<SignInAccounts.ProviderAccount> recorded(SignInAccounts accounts) {
        return ((ProviderAccounts) accounts).recorded();
    }

    /** Each lockdown asked of the development server: the account's subject, the ways kept, whether sessions ended. */
    public static List<String> lockdowns(SignInAccounts accounts) {
        return ((ProviderAccounts) accounts)
                .lockdowns().stream()
                        .map(lockdown ->
                                lockdown.account().subject() + " keeps " + new java.util.TreeSet<>(lockdown.keep())
                                        + (lockdown.endSessions() ? ", ends sessions" : ""))
                        .toList();
    }
}
