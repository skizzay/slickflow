package ai.slickflow.agent.artifact;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class ArtifactArchitectureTest {
    @Test
    void coreUsesOnlyJavaAndItsOwnDomainAndPorts() {
        // Arrange
        var importer = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS);

        // Act
        var feature = importer.importPackages("ai.slickflow.agent.artifact");

        // Assert
        classes().that().resideInAnyPackage("..artifact.domain..", "..artifact.application..")
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage("java..", "..artifact.domain..", "..artifact.application..").check(feature);
        classes().that().resideInAPackage("..artifact.domain..").should().onlyDependOnClassesThat()
                .resideInAnyPackage("java..", "..artifact.domain..").check(feature);
        classes().that().resideInAPackage("..artifact.application.port..").should().onlyDependOnClassesThat()
                .resideInAnyPackage("java..", "..artifact.domain..", "..artifact.application.port..").check(feature);
        noClasses().that().resideInAPackage("..artifact.adapter..").should().dependOnClassesThat()
                .resideInAnyPackage("..agent.config..", "..artifact.application", "..agent.session..").check(feature);
    }
}
