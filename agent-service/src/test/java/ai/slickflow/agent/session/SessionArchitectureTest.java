package ai.slickflow.agent.session;

import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

class SessionArchitectureTest {
    @Test
    void agentServiceCannotDependOnWorkflowEngineOrControlPlaneInternals() {
        var service = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("ai.slickflow.agent");
        noClasses().should().dependOnClassesThat()
                .resideInAnyPackage("org.flowable..", "ai.slickflow.controlplane..")
                .check(service);
    }

    @Test
    void sessionCoreIsFrameworkFreeAndAdaptersUsePorts() {
        var feature = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("ai.slickflow.agent.session");

        classes().that().resideInAnyPackage("..session.domain..", "..session.application..")
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage("java..", "..session.domain..", "..session.application..")
                .check(feature);
        classes().that().resideInAPackage("..session.domain..")
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage("java..", "..session.domain..")
                .check(feature);
        classes().that().resideInAPackage("..session.application.port..")
                .should().onlyDependOnClassesThat()
                .resideInAnyPackage("java..", "..session.domain..", "..session.application.port..")
                .check(feature);
        noClasses().that().resideInAPackage("..session.adapter..")
                .should().dependOnClassesThat()
                .resideInAnyPackage("ai.slickflow.agent.config..", "..session.application")
                .check(feature);
        noClasses().that().resideInAPackage("..session.adapter.in..")
                .should().dependOnClassesThat().resideInAPackage("..session.adapter.out..")
                .allowEmptyShould(true)
                .check(feature);
        noClasses().that().resideInAPackage("..session.adapter.out..")
                .should().dependOnClassesThat().resideInAPackage("..session.adapter.in..")
                .check(feature);
    }
}
