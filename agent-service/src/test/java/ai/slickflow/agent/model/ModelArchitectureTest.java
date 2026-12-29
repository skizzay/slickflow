package ai.slickflow.agent.model;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class ModelArchitectureTest {
    @Test
    void modelPoliciesAndPortsRemainFrameworkFreeAndAdaptersUseCoreContracts() {
        // Arrange
        var importer = new ClassFileImporter().withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS);

        // Act
        var feature = importer.importPackages("ai.slickflow.agent.model");

        // Assert
        classes().that().resideInAnyPackage("..model.domain..", "..model.application..")
                .should().onlyDependOnClassesThat().resideInAnyPackage("java..", "..model.domain..", "..model.application..")
                .check(feature);
        classes().that().resideInAPackage("..model.domain..")
                .should().onlyDependOnClassesThat().resideInAnyPackage("java..", "..model.domain..")
                .check(feature);
        classes().that().resideInAPackage("..model.application.port..")
                .should().onlyDependOnClassesThat().resideInAnyPackage("java..", "..model.domain..", "..model.application.port..")
                .check(feature);
        noClasses().that().resideInAPackage("..model.adapter..")
                .should().dependOnClassesThat().resideInAnyPackage("ai.slickflow.agent.config..", "..model.application")
                .check(feature);
        noClasses().that().resideInAPackage("..model.adapter.out.registry..")
                .should().dependOnClassesThat().resideInAnyPackage("..model.adapter.out.persistence..", "..model.adapter.out.inference..")
                .check(feature);
        noClasses().that().resideInAPackage("..model.adapter.out.persistence..")
                .should().dependOnClassesThat().resideInAnyPackage("..model.adapter.out.registry..", "..model.adapter.out.inference..")
                .check(feature);
        noClasses().that().resideInAPackage("..model.adapter.out.inference..")
                .should().dependOnClassesThat().resideInAnyPackage("..model.adapter.out.registry..", "..model.adapter.out.persistence..", "..model.adapter.out.security..")
                .check(feature);
    }
}
