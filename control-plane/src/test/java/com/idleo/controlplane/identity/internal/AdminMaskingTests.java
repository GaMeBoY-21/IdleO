package com.idleo.controlplane.identity.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.uuid.Generators;
import com.idleo.controlplane.ControlPlaneTest;
import com.idleo.controlplane.MutableClock;
import com.idleo.controlplane.People;
import com.idleo.controlplane.RequiresPermission;
import com.idleo.controlplane.TestAdmins;
import com.idleo.controlplane.TestTime;
import com.idleo.controlplane.TestUsers;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.env.Environment;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.json.JsonMapper;

/**
 * Masked by default (ADR 0051): a person with known personal data in every table, every admin list and detail endpoint
 * read as an Owner, and none of it may appear whole. New GET endpoints join by themselves; one this test can't reach
 * fails until it's given a record to read.
 */
@ControlPlaneTest
class AdminMaskingTests {

    /** What this test can't mask, by the access log's field each read must write instead. */
    private static final Map<String, String> LOGGED_INSTEAD = Map.of("/admin/v1/invoices/{id}/pdf", "invoice_pdf");

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    MutableClock clock;

    @Autowired
    Environment environment;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    private final JsonMapper json = JsonMapper.builder().build();

    @AfterEach
    void resetClock() {
        clock.reset();
    }

    /** The first row a query finds, as text, to read one endpoint's detail with. */
    private String any(String sql, Object... args) {
        var found = jdbc.queryForList(sql, String.class, args);
        return found.isEmpty() ? UUID.randomUUID().toString() : found.getFirst();
    }

    @Test
    void noPersonalDataAppearsWholeInAnyAdminResponse() throws Exception {
        var marker = "maskme" + UUID.randomUUID().toString().substring(0, 8);
        var person = People.make(mvc, jdbc, environment, clock, marker);
        var user = person.ids().user();
        var admin = TestAdmins.signIn(mvc, jdbc, clock);
        var ip = "203.0.113.77";
        var phone = "9876543210";
        var pan = "ABCPE9999F";
        var upi = "known.person@okhdfc";
        var replyTo = "known.person@example.com";

        // The values this test looks for, in the places an admin reads them.
        jdbc.update("update identity.security_events set address = cast(? as inet) where user_id = ?", ip, user);
        jdbc.update(
                "insert into identity.security_events (id, user_id, kind, address, at) values (?, ?, 'sign_in', cast(? as inet), ?)",
                Generators.timeBasedEpochGenerator().generate(),
                user,
                ip,
                TestTime.sqlNow());
        jdbc.update("update payouts.methods set vpa = ? where user_id = ?", upi, user);
        var ticket = Generators.timeBasedEpochGenerator().generate();
        jdbc.update(
                "insert into support.tickets (id, user_id, topic, status, reply_to, created_at, updated_at, due_at)"
                        + " values (?, ?, 'privacy', 'open', ?, ?, ?, cast(? as timestamptz) + interval '30 days')",
                ticket,
                user,
                replyTo,
                TestTime.sqlNow(),
                TestTime.sqlNow(),
                TestTime.sqlNow());
        jdbc.update(
                "insert into support.messages (id, ticket_id, author, body, created_at) values (?, ?, 'person', ?, ?)",
                Generators.timeBasedEpochGenerator().generate(),
                ticket,
                "Call me on " + phone + ", my PAN is " + pan + ", write to " + person.email() + " or from " + ip,
                TestTime.sqlNow());
        jdbc.update("update trust.ratings set comment = ? where renter_id = ?", "reach me at " + person.email(), user);
        // A bug report on that ticket, and a file, with the same values where an admin reads them.
        var attachment = Generators.timeBasedEpochGenerator().generate();
        jdbc.update(
                "insert into support.attachments (id, ticket_id, message_id, kind, name, content_type, size_bytes,"
                        + " object_key, created_at) select ?, m.ticket_id, m.id, 'log', 'log.txt', 'text/plain', 10, ?, ?"
                        + " from support.messages m where m.ticket_id = ?",
                attachment,
                "support/" + ticket + "/" + attachment,
                TestTime.sqlNow(),
                ticket);
        jdbc.update(
                "insert into support.bugs (ticket_id, title, expected, steps, severity, state, created_at, updated_at)"
                        + " values (?, ?, ?, ?, 'minor', 'new', ?, ?)",
                ticket,
                "Call " + phone,
                "Mail " + person.email(),
                "PAN " + pan,
                TestTime.sqlNow(),
                TestTime.sqlNow());
        mvc.perform(admin.as(post("/admin/v1/invites"))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .with(request -> {
                    request.setRemoteAddr(ip);
                    return request;
                })
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"count\":1,\"note\":\"for the masking test\"}"));
        // Above what an admin gives alone, so it's a request for another's approval.
        mvc.perform(admin.as(post("/admin/v1/credit-grants"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"" + user + "\",\"paise\":150000,\"reason\":\"for the masking test\"}"))
                .andExpect(status().isAccepted());

        var session = person.ids().sessions().getFirst();
        var host = person.ids().hosts().getFirst();

        // Where each detail endpoint finds its record: the person's where they have one.
        var ids = new LinkedHashMap<String, String>();
        ids.put("/admin/v1/users/{id}", user.toString());
        ids.put("/admin/v1/hosts/{id}", host.toString());
        ids.put("/admin/v1/sessions/{id}", session.toString());
        ids.put("/admin/v1/tickets/{id}", ticket.toString());
        ids.put("/admin/v1/tickets/{id}/attachments/{attachment}", ticket.toString());
        ids.put("/admin/v1/bugs/{id}", ticket.toString());
        ids.put("/admin/v1/bugs/{id}/attachments/{attachment}", ticket.toString());
        ids.put("/admin/v1/disputes/{id}", any("select id::text from trust.disputes where renter_id = ?", user));
        ids.put("/admin/v1/abuse/{id}", any("select id::text from trust.abuse_items where renter_id = ?", user));
        ids.put("/admin/v1/images/{id}", any("select id::text from images.images where user_id = ?", user));
        ids.put(
                "/admin/v1/message-reports/{id}",
                any("select id::text from messaging.reports where reporter_id = ?", user));
        ids.put("/admin/v1/refunds/{id}", any("select id::text from billing.credit_refunds where user_id = ?", user));
        ids.put("/admin/v1/invoices/{id}", any("select id::text from billing.invoices where user_id = ?", user));
        ids.put("/admin/v1/chargebacks/{id}", any("select id::text from billing.chargebacks where user_id = ?", user));

        ids.put(
                "/admin/v1/approvals/{id}",
                any("select id::text from identity.approval_requests where params::text like ?", "%" + user + "%"));

        ids.put("/admin/v1/payouts/{id}", any("select id::text from payouts.payouts where user_id = ?", user));
        ids.put("/admin/v1/payments/{id}", any("select id::text from billing.topups where user_id = ?", user));
        ids.put(
                "/admin/v1/ledger/transactions/{id}",
                any("select txn_id::text from billing.ledger_entries where owner_id = ?", user));
        // An adjustment by hand, as the billing module's own tests post them through an approval.
        var adjustment = UUID.randomUUID();
        jdbc.update("""
                insert into billing.adjustments
                    (id, template, reason, reference, approval_id, txn_id, requested_by, created_at)
                values (?, 'journal', 'a fee Razorpay kept', 'ticket 1', ?, ?, 'admin test', ?)
                """, adjustment, UUID.randomUUID(), UUID.randomUUID(), TestTime.sqlNow());
        ids.put("/admin/v1/adjustments/{id}", adjustment.toString());
        // A settlement and its item, and a payout batch, by hand: no person in either.
        var settlement = "setl_masking" + UUID.randomUUID().toString().substring(0, 8);
        jdbc.update("""
                insert into billing.settlements
                    (id, amount_paise, fees_paise, tax_paise, status, settled_at, fetched_at, state, version)
                values (?, 0, 0, 0, 'processed', ?, ?, 'matched', 1)
                """, settlement, TestTime.sqlNow(), TestTime.sqlNow());
        var settlementItem = UUID.randomUUID();
        jdbc.update("""
                insert into billing.settlement_items
                    (id, settlement_id, entity_id, type, credit_paise, debit_paise, fee_paise, tax_paise, match, state,
                     found_at, version)
                values (?, ?, 'pay_masking', 'payment', 0, 0, 0, 0, 'missing_ours', 'open', ?, 1)
                """, settlementItem, settlement, TestTime.sqlNow());
        ids.put("/admin/v1/settlements/{id}", settlement);
        ids.put("/admin/v1/settlement-items/{id}", settlementItem.toString());
        var payoutBatch = UUID.randomUUID();
        jdbc.update("""
                insert into payouts.runs (id, kind, payday, trigger, started_at, state)
                values (?, 'manual', current_date, 'test', ?, 'preview')
                """, payoutBatch, TestTime.sqlNow());
        ids.put("/admin/v1/payouts/batches/{id}", payoutBatch.toString());

        // The inbox's records, by hand: the passes that bring it up to date are the queues module's.
        var queueItem = UUID.randomUUID();
        jdbc.update("""
                insert into queues.items (id, type, source_id, person_id, title, link, sla, opened_at, state, created_at)
                values (?, 'ticket', ?, ?, 'A ticket', '/admin/tickets/', 'ticket', ?, 'open', ?)
                """, queueItem, ticket.toString(), user, TestTime.sqlNow(), TestTime.sqlNow());
        var macro = UUID.randomUUID();
        jdbc.update("""
                insert into queues.macros (id, type, name, current, created_at)
                values (?, 'ticket', ?, 1, ?)
                """, macro, "Masking " + macro, TestTime.sqlNow());
        jdbc.update("""
                insert into queues.macro_versions (macro_id, number, body, written_by, written_at)
                values (?, 1, 'Hello {{firstName}}', ?, ?)
                """, macro, admin.id(), TestTime.sqlNow());
        var batch = UUID.randomUUID();
        jdbc.update("""
                insert into queues.bulk_batches (id, requested_by, action, reason, state, total, undoable, created_at)
                values (?, ?, '{"kind":"close"}', 'checking the masking', 'done', 0, true, ?)
                """, batch, admin.id(), TestTime.sqlNow());
        // A step on the ladder and its appeal, in the person's words.
        var step = UUID.randomUUID();
        jdbc.update("""
                insert into trust.enforcements (id, user_id, role, step, template_id, strike_expires_at, state, reason,
                    enforced_by, created_at)
                values (?, ?, 'renter', 'warn', 'renter-warn', cast(? as timestamptz) + interval '1 day', 'active', ?, ?, ?)
                """, step, user, TestTime.sqlNow(), "the masking test", admin.id(), TestTime.sqlNow());
        var appealed = UUID.randomUUID();
        jdbc.update(
                """
                insert into trust.appeals (id, enforcement_id, user_id, body, state, created_at)
                values (?, ?, ?, ?, 'open', ?)
                """,
                appealed,
                step,
                user,
                "Call me on " + phone + ", my PAN is " + pan + ", write to " + person.email(),
                TestTime.sqlNow());
        ids.put("/admin/v1/appeals/{id}", appealed.toString());
        ids.put("/admin/v1/queue/{id}", queueItem.toString());
        ids.put("/admin/v1/queue/{id}/macros/{macro}", queueItem.toString());
        ids.put("/admin/v1/queue/bulk/{id}", batch.toString());

        var parameters = Map.ofEntries(
                Map.entry("/admin/v1/search", "q=" + person.email()),
                Map.entry("/admin/v1/timeline", "subject=user&id=" + user),
                Map.entry("/admin/v1/notes", "subject=user&id=" + user),
                Map.entry("/admin/v1/views", "list=users"),
                Map.entry("/admin/v1/enforcements", "user=" + user),
                Map.entry("/admin/v1/users", "query=" + marker),
                Map.entry("/admin/v1/payments", "query=" + user),
                Map.entry("/admin/v1/credit-grants", "user=" + user),
                Map.entry("/admin/v1/ledger", "account=renter_wallet&owner=" + user),
                Map.entry("/admin/v1/payouts/batch-items", "batch=" + payoutBatch),
                Map.entry("/admin/v1/sessions/{id}/log", "reason=checking the masking"),
                Map.entry("/admin/v1/hosts", "query=" + host),
                Map.entry("/admin/v1/disputes/host-flags", "host=" + host),
                Map.entry("/admin/v1/ratings", "session=" + session),
                Map.entry("/admin/v1/personal-data/access-log", "subject=" + user));

        var whole = Set.of(person.email(), upi, replyTo, phone, pan, ip);
        var read = new ArrayList<String>();
        var skipped = new ArrayList<String>();
        var problems = new ArrayList<String>();
        for (var entry : mappings.getHandlerMethods().entrySet()) {
            var declared = entry.getValue().getMethodAnnotation(RequiresPermission.class);
            if (declared == null) {
                continue;
            }
            if (entry.getKey().getMethodsCondition().getMethods().stream()
                    .noneMatch(method -> method.name().equals("GET"))) {
                continue;
            }
            if (declared.unmasked()) {
                problems.add(entry.getKey() + " is a GET that goes out unmasked: it must log access instead");
                continue;
            }
            for (var path : entry.getKey().getPatternValues()) {
                if (LOGGED_INSTEAD.containsKey(path)) {
                    skipped.add(path);
                    continue;
                }
                var address = ids.getOrDefault(path, null) != null
                        ? path.replace("{id}", ids.get(path))
                        : path.replace(
                                "{id}",
                                path.contains("/users/")
                                        ? user.toString()
                                        : path.contains("/hosts/") ? host.toString() : session.toString());
                address = address.replace("{subject}", "user")
                        .replace("{macro}", macro.toString())
                        .replace("{month}", "2019-03")
                        .replace("{country}", "US")
                        .replace("{attachment}", attachment.toString());
                var query = parameters.get(path);
                var response = mvc.perform(admin.as(get(query == null ? address : address + "?" + query)))
                        .andReturn()
                        .getResponse();
                var body = response.getContentAsString();
                // A session that never metered has no usage to read: its 404 is the answer, and masks nothing away.
                if (response.getStatus() >= 300 && !path.endsWith("/usage")) {
                    problems.add(path + " answered " + response.getStatus() + ": " + body);
                }
                for (var value : whole) {
                    if (body.contains(value)) {
                        problems.add(path + " shows " + value + " whole: " + body);
                    }
                }
                read.add(path);
            }
        }
        assertThat(problems).isEmpty();
        // Every list and detail endpoint there is: this is the coverage the report gives.
        assertThat(read).hasSizeGreaterThanOrEqualTo(40);
        System.out.println("masking test read " + read.size() + " admin endpoints");

        // What it skipped each write the access log, about the person, instead.
        assertThat(skipped).containsExactlyInAnyOrderElementsOf(LOGGED_INSTEAD.keySet());
        var invoice = ids.get("/admin/v1/invoices/{id}");
        for (var path : skipped) {
            var response = mvc.perform(admin.as(get(path.replace("{id}", invoice))))
                    .andReturn()
                    .getResponse();
            assertThat(response.getStatus()).as(path).isEqualTo(200);
            assertThat(jdbc.queryForObject(
                            "select count(*) from identity.personal_data_access"
                                    + " where admin_id = ? and subject_user_id = ? and field = ? and record_id = ?",
                            Integer.class,
                            admin.id(),
                            user,
                            LOGGED_INSTEAD.get(path),
                            invoice))
                    .as(path + " logs access")
                    .isEqualTo(1);
        }

        // And the values really were there to find, masked.
        var thread = mvc.perform(admin.as(get("/admin/v1/tickets/" + ticket)))
                .andReturn()
                .getResponse()
                .getContentAsString();
        assertThat(thread).contains("kn•••@example.com", "•••10", "•••999F", "203.0.113.0/24");
        var verifications =
                jdbc.queryForObject("select count(*) from payouts.methods where vpa = ?", Integer.class, upi);
        assertThat(verifications).isPositive();
    }

    private String revealBody(String field, Object id, String reason) {
        return json.writeValueAsString(Map.of("field", field, "id", id.toString(), "reason", reason));
    }

    @Test
    void aRevealGivesTheWholeValueAndIsLoggedWithWhoWhoseWhichWhyAndFromWhere() throws Exception {
        var person = TestUsers.signUp(mvc);
        var email = jdbc.queryForObject("select email from identity.users where id = ?", String.class, person.id());
        var admin = TestAdmins.signIn(mvc, jdbc, clock);
        var answer = mvc.perform(admin.as(post("/admin/v1/personal-data/reveal"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(revealBody("email", person.id(), "answering ticket about refunds")))
                .andReturn()
                .getResponse();
        assertThat(answer.getStatus()).isEqualTo(200);
        assertThat(json.readTree(answer.getContentAsString()).get("value").asString())
                .isEqualTo(email);
        var row = jdbc.queryForMap(
                "select admin_id, field, reason, admin_session_id from identity.personal_data_access"
                        + " where subject_user_id = ? and field = 'email'",
                person.id());
        assertThat(row).containsEntry("admin_id", admin.id()).containsEntry("reason", "answering ticket about refunds");
        assertThat(row.get("admin_session_id")).isNotNull();
        assertThat(jdbc.queryForObject(
                        "select count(*) from identity.audit_log where action = 'personal_data.reveal' and target_id = ?",
                        Integer.class,
                        person.id().toString()))
                .isEqualTo(1);
    }

    @Test
    void aRevealNeedsAReasonOfTenCharactersOrATicketNumber() throws Exception {
        var person = TestUsers.signUp(mvc);
        var admin = TestAdmins.signIn(mvc, jdbc, clock);
        for (var refused : new String[] {"too short", "#12a", " "}) {
            assertThat(mvc.perform(admin.as(post("/admin/v1/personal-data/reveal"))
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(revealBody("email", person.id(), refused)))
                            .andReturn()
                            .getResponse()
                            .getStatus())
                    .as(refused)
                    .isEqualTo(400);
        }
        assertThat(mvc.perform(admin.as(post("/admin/v1/personal-data/reveal"))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(revealBody("email", person.id(), "#142")))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
        assertThat(mvc.perform(admin.as(post("/admin/v1/personal-data/reveal"))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(revealBody("no-such-field", person.id(), "a good long reason")))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isEqualTo(400);
    }

    @Test
    void openingAPersonsPageIsLoggedAndOnlyAuditReadersSeeTheLog() throws Exception {
        var person = TestUsers.signUp(mvc);
        var admin = TestAdmins.signIn(mvc, jdbc, clock);
        mvc.perform(admin.as(get("/admin/v1/users/" + person.id())));
        assertThat(jdbc.queryForObject(
                        "select count(*) from identity.personal_data_access where subject_user_id = ? and field = 'view'",
                        Integer.class,
                        person.id()))
                .isEqualTo(1);
        var log = json.readTree(mvc.perform(admin.as(get("/admin/v1/personal-data/access-log")
                                .param("subject", person.id().toString())))
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("entries");
        assertThat(log).hasSize(1);
        assertThat(log.get(0).get("field").asString()).isEqualTo("view");

        var auditor = TestAdmins.signInAs(mvc, jdbc, clock, "auditor");
        var support = TestAdmins.signInAs(mvc, jdbc, clock, "support");
        assertThat(mvc.perform(auditor.as(get("/admin/v1/personal-data/access-log")))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isEqualTo(200);
        assertThat(mvc.perform(support.as(get("/admin/v1/personal-data/access-log")))
                        .andReturn()
                        .getResponse()
                        .getStatus())
                .isEqualTo(403);
    }
}
