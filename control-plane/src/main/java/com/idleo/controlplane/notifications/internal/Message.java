package com.idleo.controlplane.notifications.internal;

import com.idleo.controlplane.AccountProfile;
import com.idleo.controlplane.When;
import com.idleo.controlplane.Words;

/**
 * What a person is told: a short title, a body of a sentence or two in plain words, and where it leads, a path on one
 * of the web app's sites (ADR 0058): the renter app's, the host site's for a host's own laptops, earnings and payouts, or
 * the admin site's for the console's. A link under {@value #CONSOLE} is the console's, whoever wrote the message: this is
 * the one place that says what an admin notice is, and {@link NotificationStore} asks the same of its rows.
 */
record Message(String title, String body, String link, Site site) {

    /** Every console path, and no other, starts with this: a notice that leads there is an admin notice. */
    static final String CONSOLE = "/admin/";

    Message {
        if (link.startsWith(CONSOLE)) {
            site = Site.ADMIN;
        }
    }

    /** The site a message's link is a path on. */
    enum Site {
        APP("app"),
        HOST("host"),
        ADMIN("admin");

        private final String code;

        Site(String code) {
            this.code = code;
        }

        String code() {
            return code;
        }

        static Site of(String code) {
            return switch (code) {
                case "host" -> HOST;
                case "admin" -> ADMIN;
                default -> APP;
            };
        }
    }

    /** A message whose link is a path on the renter app, or in the console. */
    Message(String title, String body, String link) {
        this(title, body, link, Site.APP);
    }

    /** The same in its reader's language, its moments in their time zone (ADR 0066). */
    Message to(AccountProfile reader, Words words) {
        return new Message(
                words.in(reader.language(), When.said(title, reader)),
                words.in(reader.language(), When.said(body, reader)),
                link,
                site);
    }

    /** The same, leading to a path on the host site. */
    Message onHostSite() {
        return new Message(title, body, link, Site.HOST);
    }
}
