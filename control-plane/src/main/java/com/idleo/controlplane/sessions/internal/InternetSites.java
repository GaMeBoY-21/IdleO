package com.idleo.controlplane.sessions.internal;

import com.google.common.net.InternetDomainName;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.IDN;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.core.io.ClassPathResource;
import tools.jackson.databind.json.JsonMapper;

/**
 * The internet a job reaches (ADR 0081): the names its runner resolves, and nothing else. "Packages and models", the
 * default, is {@code api/internet-sites.json}, the one copy of the list, which the runner holds too (for an agent from
 * before lists were sent). Every session's list is sent with its start: the default list unless its renter chose "No
 * internet", then its https inputs' sites, then the names its renter added under Advanced.
 */
final class InternetSites {

    /** The most names a renter adds to one booking. */
    static final int MOST_ADDED = 10;

    /** A group of the default list: one site's names, as a template asks for them. */
    record Group(String id, String name, List<String> sites) {}

    private static final List<Group> GROUPS = load();

    private InternetSites() {}

    private static List<Group> load() {
        try (var in = new ClassPathResource("api/internet-sites.json").getInputStream()) {
            var groups = new ArrayList<Group>();
            for (var group : JsonMapper.builder().build().readTree(in).path("groups")) {
                var sites = new ArrayList<String>();
                for (var site : group.path("sites")) {
                    sites.add(site.path("name").asString());
                }
                groups.add(new Group(
                        group.path("id").asString(), group.path("name").asString(), List.copyOf(sites)));
            }
            if (groups.isEmpty()) {
                throw new IllegalStateException("api/internet-sites.json names no site");
            }
            return List.copyOf(groups);
        } catch (IOException e) {
            throw new UncheckedIOException("api/internet-sites.json isn't in the jar", e);
        }
    }

    /** The group {@code id}, if the list has it. */
    static Optional<Group> group(String id) {
        return GROUPS.stream().filter(group -> group.id().equals(id)).findFirst();
    }

    /**
     * The names a session's job may look up. A link input brings its site; and when that site is in a group of the default
     * list, the group's other names too, since a download there is redirected to them (a Hugging Face link to its CDN).
     */
    static List<String> names(SessionStore.JobInternet internet, List<SessionStore.Input> inputs) {
        var names = new LinkedHashSet<String>();
        if (!internet.none()) {
            GROUPS.forEach(group -> names.addAll(group.sites()));
        }
        for (var input : inputs) {
            if (input.url() == null) {
                continue;
            }
            var host = URI.create(input.url()).getHost();
            if (host == null) {
                continue;
            }
            var site = host.toLowerCase(Locale.ROOT);
            names.add(site);
            GROUPS.stream()
                    .filter(group -> group.sites().stream().anyMatch(listed -> allows(listed, site)))
                    .forEach(group -> names.addAll(group.sites()));
        }
        names.addAll(internet.sites());
        return List.copyOf(names);
    }

    /** Whether {@code listed} covers {@code name}: itself, or for {@code *.example.org} one label before example.org. */
    static boolean allows(String listed, String name) {
        if (!listed.startsWith("*.")) {
            return listed.equals(name);
        }
        int dot = name.indexOf('.');
        return dot > 0 && name.substring(dot + 1).equals(listed.substring(2));
    }

    /** A renter's name as kept (lower-case, its letters in ASCII), or why it can't be on a list. */
    sealed interface Checked {
        record Site(String name) implements Checked {}

        record Refused(String why) implements Checked {}
    }

    /**
     * A name the renter typed: a site's whole name under a public suffix (example.org, files.example.org), or {@code *.}
     * and one level above such a name (*.example.org). Never an address, a name only a home network has (.local,
     * .internal), or a whole public suffix (*.co.uk, *.github.io), which would be everyone's sites.
     */
    static Checked check(String typed) {
        var name = typed.strip().toLowerCase(Locale.ROOT);
        if (name.endsWith(".")) {
            name = name.substring(0, name.length() - 1);
        }
        var wildcard = name.startsWith("*.");
        var base = wildcard ? name.substring(2) : name;
        if (base.contains("*")) {
            return new Checked.Refused("A wildcard is only *. and one level, at the start: *.example.org.");
        }
        try {
            base = IDN.toASCII(base, IDN.USE_STD3_ASCII_RULES);
        } catch (IllegalArgumentException e) {
            return new Checked.Refused("This isn't a site's name. Give one like example.org.");
        }
        if (!InternetDomainName.isValid(base)) {
            return new Checked.Refused("This isn't a site's name. Give one like example.org, never an address.");
        }
        var domain = InternetDomainName.from(base);
        if (!domain.isUnderPublicSuffix()) {
            return new Checked.Refused(
                    domain.isPublicSuffix()
                            ? "This is a whole public suffix, which is everyone's sites. Name the site: example.org."
                            : "This isn't a site on the internet. Give one like example.org.");
        }
        return new Checked.Site(wildcard ? "*." + base : base);
    }
}
