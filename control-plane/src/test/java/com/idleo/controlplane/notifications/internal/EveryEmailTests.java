package com.idleo.controlplane.notifications.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.idleo.controlplane.AccountProfile;
import com.idleo.controlplane.HourlyPrice;
import com.idleo.controlplane.Money;
import com.idleo.controlplane.Words;
import com.idleo.controlplane.scheduling.GpuFree;
import com.idleo.controlplane.sessions.SessionOutcomes.Outcome;
import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * Every email there is, as its reader gets it: each message the code can write, with everything it might be given, in a
 * currency with no, two and three decimals. Nothing is missing, nothing is a code, and every link is a page that a site has.
 */
class EveryEmailTests {

    private static final UUID ID = UUID.fromString("0199f0a2-7c1e-7d3a-9b2f-3c4d5e6f7a8b");
    private static final Path WEB = Path.of("../web/src/sites");

    private static final List<AccountProfile> READERS = List.of(
            AccountProfile.INDIA,
            new AccountProfile("DE", Currency.getInstance("EUR"), Locale.ENGLISH, ZoneId.of("Europe/Berlin")),
            new AccountProfile("JP", Currency.getInstance("JPY"), Locale.ENGLISH, ZoneId.of("Asia/Tokyo")),
            new AccountProfile("BH", Currency.getInstance("BHD"), Locale.ENGLISH, ZoneId.of("Asia/Bahrain")));

    private final Messages messages =
            new Messages(new EndingWords(JsonMapper.builder().build()));
    private final EmailContent content = new EmailContent(
            new NotificationProperties(
                    URI.create("https://app.example.invalid/"),
                    URI.create("https://host.example.invalid/"),
                    URI.create("https://admin.example.invalid/"),
                    new NotificationProperties.Email("IdleO <notifications@mail.example.invalid>", null)),
            new Words());

    static Stream<Method> everyMessage() {
        return Arrays.stream(Messages.class.getDeclaredMethods())
                .filter(method -> method.getReturnType() == Message.class && !method.isSynthetic());
    }

    /** What each parameter might be: each is tried while the others are their first. */
    private static List<Object> given(Parameter parameter, AccountProfile reader) {
        var type = parameter.getType();
        if (type == Money.class) {
            return List.of(
                    Money.of(12_345_678, reader.currency()),
                    Money.of(0, reader.currency()),
                    Money.of(1, reader.currency()));
        }
        if (type == Outcome.class) {
            return List.of(
                    new Outcome(ID, ID, "Fine-tune a model", "FAILED", null, null, null),
                    new Outcome(ID, ID, null, "FAILED", "exit_code_137", "credit_exhausted", Instant.EPOCH),
                    new Outcome(ID, ID, "Run your code", "NO_HOST_FREE", "no_candidate", null, null));
        }
        if (type == String.class) {
            var about = parameter.getDeclaringExecutable().getName() + "." + parameter.getName();
            return switch (about) {
                case "stopped.reason" -> List.of("max_spend_reached", "credit_exhausted");
                case "imageBlocked.reason" -> List.of("admin", "check");
                case "reportAnswered.reason", "payoutReturned.why" ->
                    List.of("The host's GPU dropped out <twice> & more.");
                default -> List.of("ASUS ROG Strix <G16> & co");
            };
        }
        if (type == GpuFree.class) {
            return List.of(new GpuFree(
                    ID,
                    ID,
                    "NVIDIA GeForce RTX 4060 Laptop GPU",
                    8_188,
                    new HourlyPrice(Money.of(720, reader.currency())),
                    Instant.EPOCH));
        }
        if (type == UUID.class) {
            return List.of(ID);
        }
        if (type == Instant.class) {
            return List.of(Instant.parse("2026-10-24T22:30:00Z"));
        }
        if (type == LocalDate.class) {
            return List.of(LocalDate.parse("2026-10-19"));
        }
        if (type == boolean.class) {
            return List.of(true, false);
        }
        if (type == int.class) {
            return List.of(1, 3);
        }
        if (type == long.class) {
            return List.of(30L);
        }
        throw new IllegalArgumentException("say here what a " + type.getSimpleName() + " might be");
    }

    @ParameterizedTest
    @MethodSource("everyMessage")
    void saysItWholeWithAPageToOpen(Method message) throws Exception {
        for (var reader : READERS) {
            var choices = Arrays.stream(message.getParameters())
                    .map(parameter -> given(parameter, reader))
                    .toList();
            for (int varied = 0; varied < Math.max(1, choices.size()); varied++) {
                for (var choice : choices.isEmpty() ? List.of(ID) : choices.get(varied)) {
                    var arguments = choices.stream().map(List::getFirst).toArray();
                    if (arguments.length > 0) {
                        arguments[varied] = choice;
                    }
                    if (message.getName().equals("clawedBack")) {
                        // What's owed is never more than what was taken back.
                        arguments[1] = Money.of(0, reader.currency());
                    }
                    var written = ((Message) message.invoke(messages, arguments)).to(reader, new Words());
                    check(written, content.of("a@example.com", NotificationKind.PAYOUT, written, ID, reader));
                    check(written, content.direct("a@example.com", written, ID, reader));
                }
            }
        }
    }

    private static void check(Message message, EmailSender.Email email) throws IOException {
        for (var text : List.of(email.subject(), email.text(), email.html())) {
            assertThat(text)
                    .doesNotContain("null", "{{", "}}", "{0}", "%s", "TODO", "lorem", "Optional[", "", "")
                    .doesNotContainPattern("\\p{Co}");
        }
        assertThat(message.title()).matches("(?s)\\S.*\\S").hasSizeLessThan(120);
        assertThat(message.body()).endsWith(".").doesNotContain("  ", "..", " .");
        assertThat(message.title() + message.body())
                .as("a code where there should be words")
                .doesNotContainPattern("\\b[a-z]+_[a-z_]+\\b|\\b[A-Z]+_[A-Z_]+\\b");
        assertThat(pages(message.site()))
                .as("the page \"" + message.title() + "\" opens")
                .contains(message.link().replaceAll("[?#].*", ""));
    }

    /** A host outside India is paid to a bank, and has never heard of UPI, a PAN or tax at source. */
    @Test
    void aPayoutOutsideIndiaNamesNothingOfIndias() {
        var message = messages.payoutProcessed(Money.of(18_700, "EUR"), Money.of(0, "EUR"), false);
        assertThat(message.title()).isEqualTo("€187.00 is on its way to your bank");
        assertThat(message.title() + message.body()).doesNotContain("UPI", "PAN", "₹");
    }

    /** Someone told their country has opened has no account to change anything in. */
    @Test
    void anEmailToSomeoneWithNoAccountHasNoWayIntoOne() {
        var email = content.direct("a@example.com", new Message("Open", "It's open.", "/"), ID, AccountProfile.INDIA);
        assertThat(email.text()).doesNotContain("/account/");
        assertThat(email.html()).doesNotContain("/account/").doesNotContain("Change what we email you");
    }

    /** Light as written, and dark for a reader whose device is: each text colour there is has both. */
    @Test
    void everyColourOfTextHasItsDarkTwin() {
        var html = content.of(
                        "a@example.com", NotificationKind.PAYOUT, new Message("A", "B.", "/"), ID, AccountProfile.INDIA)
                .html();
        var dark = html.substring(html.indexOf("prefers-color-scheme: dark"), html.indexOf("</style>"));
        var written = Pattern.compile("<(?:h1|p|a|td|table|body)[^>]*class=\"([^\"]+)\"")
                .matcher(html)
                .results()
                .flatMap(found -> Arrays.stream(found.group(1).split(" ")))
                .filter(name -> !Set.of("pad", "gap").contains(name))
                .collect(Collectors.toSet());
        assertThat(written).isNotEmpty().allSatisfy(name -> assertThat(dark).contains("." + name + " {"));
        assertThat(html).contains("content=\"light dark\"");
    }

    /** Every path the code sends people to, wherever it's written, is a page of the site it's on. */
    @Test
    void everyLinkWrittenInTheCodeIsAPage() throws IOException {
        var everywhere = Stream.of("app", "host", "admin")
                .flatMap(site -> pages(site).stream())
                .collect(Collectors.toSet());
        everywhere.add("/contact/");
        var link =
                Pattern.compile("\"(/(?:account|session|sessions|credit|laptop|laptops|earnings|payouts|payout-details|"
                        + "files|book|notifications|invite|agree|admin)/(?:[a-z-]+/)*)[?#\"]");
        try (var sources = Files.walk(Path.of("src/main/java"))) {
            for (var source :
                    sources.filter(path -> path.toString().endsWith(".java")).toList()) {
                var found = link.matcher(Files.readString(source));
                while (found.find()) {
                    var path = found.group(1);
                    if (!path.startsWith("/admin/v1")) {
                        assertThat(everywhere)
                                .as(source.getFileName() + " links to " + path)
                                .contains(path);
                    }
                }
            }
        }
    }

    private static Set<String> pages(Message.Site site) {
        return pages(site == Message.Site.HOST ? "host" : "app");
    }

    /** The paths a site has a page for: its own list, with the shared one's and the host site's names for its own. */
    private static Set<String> pages(String site) {
        try {
            var named = Files.readString(WEB.resolve("host/paths.ts"));
            var written = Files.readString(WEB.resolve(site + "/screens.ts"))
                    + Files.readString(WEB.resolve("screen-modules.ts"))
                    + (site.equals("host") ? named.substring(0, named.indexOf("} as const")) : "");
            return Pattern.compile("\"(/(?:[a-z-]+/)*)\"")
                    .matcher(written)
                    .results()
                    .map(found -> found.group(1))
                    .collect(Collectors.toSet());
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
