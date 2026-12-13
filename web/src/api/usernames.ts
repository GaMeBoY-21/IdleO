import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useEffect, useState } from "react";
import { api, data } from "./client";
import { keys } from "./queries";
import type { components } from "./schema.gen";

export type UsernameCheck = components["schemas"]["UsernameAvailability"];

/** How long typing must pause before the name is checked: the check is limited per person (ADR 0077). */
export const CHECK_AFTER_MS = 400;

/** The shortest and longest a username can be; the server says everything else. */
export const SHORTEST = 3;
export const LONGEST = 20;

/** The name as it's stored: lowercase, without the spaces around it. */
export const normalised = (typed: string) => typed.trim().toLowerCase();

/** `value`, once it has stopped changing for `ms`. */
function useSettled(value: string, ms: number): string {
  const [settled, setSettled] = useState(value);
  useEffect(() => {
    const timer = setTimeout(() => setSettled(value), ms);
    return () => clearTimeout(timer);
  }, [value, ms]);
  return settled;
}

/**
 * Whether `typed` can be had, asked once typing pauses; a name too short or too long isn't asked about. `checking` is
 * true from the first key until the answer for what's typed now is in.
 */
export function useUsernameCheck(typed: string) {
  const name = normalised(typed);
  const settled = useSettled(name, CHECK_AFTER_MS);
  const askable = settled.length >= SHORTEST && settled.length <= LONGEST;
  const check = useQuery({
    queryKey: ["username-check", settled],
    queryFn: () =>
      data(api.GET("/v1/usernames/{name}/availability", { params: { path: { name: settled } } })),
    enabled: askable,
    staleTime: 30_000,
    retry: false,
  });
  const current = settled === name && askable;
  return {
    answer: current ? check.data : undefined,
    checking: name.length >= SHORTEST && name.length <= LONGEST && (!current || check.isFetching),
    error: current ? check.error : null,
  };
}

/** Chooses or changes the account's username; the account is read again after. */
export function useChooseUsername() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (username: string) =>
      data(
        api.PUT("/v1/me/username", {
          body: { username },
          params: { header: { "Idempotency-Key": crypto.randomUUID() } },
        }),
      ),
    onSuccess: () => client.invalidateQueries({ queryKey: keys.me }),
  });
}
