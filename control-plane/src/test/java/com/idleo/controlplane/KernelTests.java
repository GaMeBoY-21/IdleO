package com.idleo.controlplane;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * The shared kernel stays small and depends on no module (ADR 0073). Every class in it is on the list below, under why it is
 * shared: a class that belongs to one module goes there, and one that must stay says why here.
 */
class KernelTests {

    private static final String KERNEL = "com.idleo.controlplane";

    /** Money in whole minor units, and how it's shown. */
    private static final Set<String> MONEY =
            Set.of("Money", "Paise", "HourlyPrice", "MoneyText", "Rupees", "RoundAmounts", "ExchangeRates");
    /** Ids, clocks and versions. */
    private static final Set<String> IDS_AND_TIME =
            Set.of("IdGenerator", "IdTokenClock", "OffsetFileClock", "When", "SemanticVersion");
    /** API errors, and the words requests and logs are written in. */
    private static final Set<String> ERRORS = Set.of(
            "ApiProblem",
            "Problem",
            "ProblemWords",
            "ProblemDetailsAdvice",
            "ProblemDetailsSecurityHandler",
            "ClientAccessDeniedException",
            "ApiContract",
            "FilterFailures",
            "ServerErrorFaults",
            "RequestText",
            "LogText",
            "Words");
    /** Idempotency, the event registry and the jobs that run once at a time. */
    private static final Set<String> IDEMPOTENCY_AND_EVENTS = Set.of(
            "IdempotentRequests",
            "AfterCommit",
            // Whether a row is in the database's backups: payouts and billing both hold money back until it is.
            "BackedUp",
            "EventPublicationMetrics",
            "EventPublicationRetry",
            "EventPublicationsPersonalData",
            "OneAtATime",
            "JobAges");
    /** The server this instance is on, which no module owns. */
    private static final Set<String> THE_SERVER = Set.of("ServerMeters");
    /** Kill switches and maintenance mode (ADR 0056). */
    private static final Set<String> FLAGS = Set.of("Flag", "Flags", "OpenDuringMaintenance", "ResumeRequirement");
    /** Security plumbing. */
    private static final Set<String> SECURITY = Set.of(
            "SecurityConfiguration",
            "SignedOutCalls",
            "WebOrigins",
            "ConfiguredKeys",
            "Sealer",
            "RequiresPermission",
            "ProductionSettingsGuard",
            // What an audit row says the act came from: read by the logs, said only by identity's admin side (ADR
            // 0073).
            "AdminRequestContext",
            "ApprovalContext");
    /** Personal data: the mask, exports and retention (ADR 0037, 0051). */
    private static final Set<String> PERSONAL_DATA = Set.of(
            "PersonalData",
            "PersonalDataMask",
            "RecordFields",
            "ContactDetails",
            "NoContactDetails",
            "RetentionJobs",
            "RetentionPeriods",
            "RetentionRule",
            "SharedRetention",
            "ExportRows",
            "Csv");
    /** What every module gives the console: its lists, work queues and health (ADR 0051, 0053, 0056). */
    private static final Set<String> CONSOLE_INTERFACES = Set.of(
            "AdminList",
            "AdminListScope",
            "AdminListing",
            "AdminPages",
            "AdminPermission",
            "AdminReason",
            "AdminSearch",
            "AdminSubject",
            "AdminTagged",
            "AdminTimeline",
            "WorkQueue",
            "ControlRoom",
            "KernelControlRoom",
            "ConsoleSeed");
    /** Outside services' one policy (ADR 0072). */
    private static final Set<String> OUTSIDE = Set.of("OutsideService", "OutsideServices");
    /**
     * Interfaces one module implements for others that it depends on itself: moved into the implementing module, each would
     * make a cycle (identity uses Markets, which markets implements and which depends on identity; hosts uses
     * SanctionsScreening, which markets implements and which reaches hosts through notifications).
     */
    private static final Set<String> IMPLEMENTED_FOR_OTHERS = Set.of(
            "AccountProfiles",
            "AccountProfile",
            "AccountCurrencyUse",
            "AccountLimits",
            "AccountLinks",
            "AccountWarnings",
            "Markets",
            "Countries",
            "MarketRequirement",
            "Matches",
            "SanctionsScreening",
            "PayeeNames",
            "LegalSettings",
            "LegalTexts",
            "CudaDrivers");
    /** The application itself, and what serves every module: connections, telemetry, operator commands, backups. */
    private static final Set<String> APPLICATION = Set.of(
            "ControlPlaneApplication",
            "SharedKernelConfiguration",
            "AsyncConfiguration",
            "SchedulingConfiguration",
            "DatabaseConnections",
            "ReadinessMetrics",
            "MetricsPort",
            "OpenTelemetryLogs",
            "OperatorCommand",
            "OperatorCommandRunner",
            "BackupProperties",
            "BackupWatch",
            "Standby",
            "ValkeyHints",
            "BrowserVitals",
            "SourceMaps");

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(KERNEL);

    @Test
    void theKernelDependsOnNoModule() {
        noClasses()
                .that()
                .resideInAPackage(KERNEL)
                .should()
                .dependOnClassesThat()
                .resideInAPackage(KERNEL + ".*..")
                .because("the kernel is what modules share; a module's type in it would tie every module to that one")
                .check(CLASSES);
    }

    @Test
    void onlyIdentitySaysWhichAdminSessionOrApprovalAnActIsUnder() {
        noClasses()
                .that()
                .resideOutsideOfPackage(KERNEL + ".identity..")
                .should()
                .callMethod(AdminRequestContext.class, "adminSession", UUID.class)
                .orShould()
                .callMethod(ApprovalContext.class, "running", UUID.class, Supplier.class)
                .because("an audit row's admin session and approval are the admin side's word, never another module's")
                .check(CLASSES);
    }

    @Test
    void everyKernelClassIsOnItsList() {
        var listed = Stream.of(
                        MONEY,
                        IDS_AND_TIME,
                        ERRORS,
                        IDEMPOTENCY_AND_EVENTS,
                        THE_SERVER,
                        FLAGS,
                        SECURITY,
                        PERSONAL_DATA,
                        CONSOLE_INTERFACES,
                        OUTSIDE,
                        IMPLEMENTED_FOR_OTHERS,
                        APPLICATION)
                .flatMap(Set::stream)
                .collect(Collectors.toCollection(TreeSet::new));
        var kernel = CLASSES.stream()
                .filter(type -> type.getPackageName().equals(KERNEL) && type.isTopLevelClass())
                .map(type -> type.getSimpleName())
                .filter(name -> !name.equals("package-info"))
                .collect(Collectors.toCollection(TreeSet::new));

        assertThat(kernel)
                .as(
                        "a kernel class not on a list: move it to the module it belongs to, or list it with why it's shared")
                .isSubsetOf(listed);
        assertThat(listed)
                .as("a listed class that is no longer in the kernel: take it off")
                .isSubsetOf(kernel);
    }
}
