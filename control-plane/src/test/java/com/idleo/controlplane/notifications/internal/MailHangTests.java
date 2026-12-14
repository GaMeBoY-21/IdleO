package com.idleo.controlplane.notifications.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.idleo.controlplane.HangingServer;
import java.net.URI;
import java.time.Duration;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.javamail.JavaMailSenderImpl;

/**
 * The mail relay takes the connection and never answers, or greets and then stops (ADR 0072): the email fails at the
 * timeout, and the notice it was for stays in the app, its email tried again later
 * ({@code NotificationDeliveryTests.aMailServerThatRefusesLosesNothingAndTheRetrySendsItOnce}).
 */
class MailHangTests {

    private static final String[] TIMEOUTS = {
        "mail.smtp.connectiontimeout", "mail.smtp.timeout", "mail.smtp.writetimeout"
    };

    private static SmtpEmailSender sender(HangingServer server) {
        var mail = new JavaMailSenderImpl();
        mail.setHost("127.0.0.1");
        mail.setPort(server.port());
        var properties = new Properties();
        for (var timeout : TIMEOUTS) {
            properties.setProperty(timeout, "400");
        }
        mail.setJavaMailProperties(properties);
        return new SmtpEmailSender(
                mail,
                new NotificationProperties(
                        URI.create("https://app.example.invalid"),
                        URI.create("https://host.example.invalid"),
                        URI.create("https://admin.example.invalid"),
                        new NotificationProperties.Email("IdleO <notifications@mail.example.invalid>", null)),
                HangingServer.outsideServices(Duration.ofMinutes(1)));
    }

    private static void emailFailsAtTheTimeout(HangingServer server) {
        var email = new EmailSender.Email(
                "renter@example.invalid", "Your session finished", "Text", "<p>Text</p>", "<hang@idleo>", null);
        long start = System.nanoTime();
        assertThatThrownBy(() -> sender(server).send(email)).isInstanceOf(EmailSender.EmailFailedException.class);
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
    }

    @Test
    void aRelayThatNeverGreetsFailsTheEmailAtTheTimeout() throws Exception {
        try (var server = HangingServer.silent()) {
            emailFailsAtTheTimeout(server);
        }
    }

    @Test
    void aRelayThatGreetsThenStopsFailsTheEmailAtTheTimeout() throws Exception {
        try (var server = HangingServer.greetsThenStops()) {
            emailFailsAtTheTimeout(server);
            assertThat(server.received()).startsWith("EHLO ");
        }
    }

    @Test
    void theApplicationBoundsEveryWaitOnTheRelay() {
        // The mail library waits for ever by default.
        var yaml = new YamlPropertiesFactoryBean();
        yaml.setResources(new ClassPathResource("application.yaml"));
        var settings = yaml.getObject();
        for (var timeout : TIMEOUTS) {
            assertThat(settings.getProperty("spring.mail.properties." + timeout))
                    .as(timeout)
                    .isNotNull()
                    .satisfies(millis -> assertThat(Integer.parseInt(millis)).isBetween(1, 10_000));
        }
    }
}
