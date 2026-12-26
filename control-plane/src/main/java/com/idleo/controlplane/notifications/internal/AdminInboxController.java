package com.idleo.controlplane.notifications.internal;

import com.idleo.controlplane.AdminPermission;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.identity.CurrentUser;
import jakarta.validation.Valid;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the console told this admin, for the admin site's bell (ADR 0026's addendum): the notices that lead to a console
 * page, and none of their own as a renter or a host, which stay in {@link InboxController}. Every admin has it, and
 * reads only their own.
 */
@RestController
@ConditionalOnWebApplication
@RequestMapping("/admin/v1/notifications")
class AdminInboxController {

    private final NotificationStore store;

    AdminInboxController(NotificationStore store) {
        this.store = store;
    }

    /** The admin's notices from the console, newest first, a page at a time. */
    @RequiresPermission(AdminPermission.SELF)
    @GetMapping
    InboxController.InboxPage list(
            @AuthenticationPrincipal CurrentUser admin,
            @RequestParam(required = false) @Nullable String cursor,
            @RequestParam(defaultValue = "" + InboxController.DEFAULT_PAGE) int limit) {
        return InboxController.page(store, admin.id(), NotificationStore.Side.CONSOLE, cursor, limit);
    }

    /** Marks one of them read, or every one up to one: as {@code POST /v1/notifications/read}, for these alone. */
    @RequiresPermission(AdminPermission.SELF)
    @PostMapping("/read")
    InboxController.Unread read(
            @AuthenticationPrincipal CurrentUser admin, @Valid @RequestBody InboxController.ReadRequest request) {
        return InboxController.markRead(store, admin.id(), NotificationStore.Side.CONSOLE, request);
    }
}
