import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { api, data } from "./client";
import { ApiError } from "./errors";
import { forgetInvite } from "@/lib/invite";
import { keys } from "./queries";
import type { components } from "./schema.gen";

export type Me = components["schemas"]["MeResponse"];
export type NotificationItem = components["schemas"]["NotificationItem"];

export const notificationKeys = { choices: ["notifications"] as const };

/**
 * The person's notification choices, one entry for every kind, in the server's order. `enabled` false holds the
 * first fetch back (useAfterPaint): the screen paints before they're asked for.
 */
export function useNotifications(enabled = true) {
  return useQuery({
    queryKey: notificationKeys.choices,
    enabled,
    queryFn: () => data(api.GET("/v1/me/notifications")),
  });
}

/**
 * Saves the whole set of choices (the server replaces them), and shows what the server answers: a switch moves
 * only once its save has been accepted, never before.
 */
export function useSaveNotifications() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (items: NotificationItem[]) =>
      data(
        api.PUT("/v1/me/notifications", {
          body: { items: items.map(({ kind, email, inApp }) => ({ kind, email, inApp })) },
        }),
      ),
    onSuccess: (saved) => client.setQueryData(notificationKeys.choices, saved),
  });
}

/** Changes the display name. The account's current version is read first, because the change must say which it's of. */
export function useRenameMe() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: async (displayName: string) => {
      const current = await api.GET("/v1/me");
      const etag = current.response.headers.get("ETag");
      if (!current.response.ok || etag === null) {
        throw ApiError.of(current.response.status, current.error);
      }
      return data(api.PATCH("/v1/me", { params: { header: { "If-Match": etag } }, body: { displayName } }));
    },
    onSuccess: (me) => client.setQueryData(keys.me, me),
  });
}

/** Spends an invite code; the activated account is what the server answers. */
/** Agrees to the Terms and privacy notice in force (ADR 0037); the answer is the account, now with them accepted. */
export function useAcceptNotices() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (body: {
      termsVersion: string;
      privacyVersion: string;
      ageConfirmed: boolean;
      country?: string;
    }) => data(api.POST("/v1/me/notices", { body })),
    onSuccess: (me) => client.setQueryData(keys.me, me),
  });
}

export function useActivate() {
  const client = useQueryClient();
  return useMutation({
    mutationFn: (code: string) => data(api.POST("/v1/me/activate", { body: { code } })),
    onSuccess: (me) => {
      // Forgotten first: whoever reads the account next would otherwise find a code still waiting to be used.
      forgetInvite();
      client.setQueryData(keys.me, me);
      // The code may have brought free credit.
      void client.invalidateQueries({ queryKey: keys.wallet });
    },
  });
}

/**
 * Ends every sign-in of the person's, on every device, this one too (ADR 0062). The screen signs this browser out once
 * it's done: its own token is one of those ended.
 */
export function useSignOutEverywhere() {
  return useMutation({
    mutationFn: async () => {
      const { response, error } = await api.POST("/v1/me/sign-out-everywhere");
      if (!response.ok) {
        throw ApiError.of(response.status, error);
      }
    },
  });
}
