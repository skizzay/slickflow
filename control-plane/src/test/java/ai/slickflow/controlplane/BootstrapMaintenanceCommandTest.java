package ai.slickflow.controlplane;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BootstrapMaintenanceCommandTest {
    private static final String PLAN = """
            {
              "schemaVersion": 1,
              "database": "fixture",
              "domainSchema": "slickflow",
              "engineSchema": "flowable",
              "postgresqlVersion": 180006,
              "flywayV1Checksum": 123,
              "flowableSchemaVersion": "8.0.0.0",
              "definitionId": "bootstrap:1:definition-fixture",
              "deploymentId": "deployment-fixture",
              "resourceId": "resource-fixture",
              "contentSha256": "a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8a8"
            }
            """;

    @TempDir Path directory;

    @Test
    void acceptsOnlyExplicitModesWithPinnedPlanAndRemovalFingerprint() throws Exception {
        var plan = Files.writeString(directory.resolve("plan.json"), PLAN);
        var pin = pin(plan);
        var fingerprint = "sha256:" + "b".repeat(64);
        var inspect = BootstrapMaintenanceCommand.readRequest(new String[]{"--inspect-bootstrap", plan.toString(), pin});
        assertThat(inspect.preservationSha256()).isNull();
        assertThat(inspect.plan().definitionId()).isEqualTo("bootstrap:1:definition-fixture");
        var remove = BootstrapMaintenanceCommand.readRequest(
                new String[]{"--remove-bootstrap", plan.toString(), pin, fingerprint});
        assertThat(remove.plan()).isEqualTo(inspect.plan());
        assertThat(remove.preservationSha256()).isEqualTo(fingerprint);
        for (var args : List.of(
                new String[]{"--remove-bootstrap", plan.toString(), pin},
                new String[]{"--inspect-bootstrap", plan.toString(), pin, fingerprint},
                new String[]{"--migrate-and-remove", plan.toString(), pin, fingerprint},
                new String[]{"--remove-bootstrap", plan.toString(), fingerprint, pin},
                new String[]{"--remove-bootstrap", plan.toString(), pin, "*"})) {
            assertThatThrownBy(() -> BootstrapMaintenanceCommand.readRequest(args))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void refusesMissingDuplicateAndUnapprovedPlanFieldsEvenWithMatchingPin() throws Exception {
        for (var text : List.of(
                PLAN.replace("\"schemaVersion\": 1,", ""),
                PLAN.replace("\"schemaVersion\": 1,", "\"schemaVersion\": 1, \"schemaVersion\": 1,"),
                PLAN.replace("\"schemaVersion\": 1,", "\"schemaVersion\": 1, \"cascade\": true,"),
                PLAN.replace("\"schemaVersion\": 1,", "\"schemaVersion\": \"1\","),
                PLAN + "{}")) {
            var plan = Files.writeString(directory.resolve("plan.json"), text);
            var args = new String[]{"--inspect-bootstrap", plan.toString(), pin(plan)};
            assertThatThrownBy(() -> BootstrapMaintenanceCommand.readRequest(args)).isInstanceOf(RuntimeException.class);
        }
    }

    @Test
    void removalCoreDependsOnlyOnJavaAndItsOwnContracts() {
        var feature = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("ai.slickflow.controlplane.maintenance");
        classes().that().resideInAPackage("..maintenance")
                .should().onlyDependOnClassesThat().resideInAnyPackage("java..", "..maintenance")
                .check(feature);
    }

    private static String pin(Path plan) throws Exception {
        return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(plan)));
    }
}
