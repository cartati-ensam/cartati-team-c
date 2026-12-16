package com.cartati.issuer;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import org.junit.jupiter.api.Test;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;

/**
 * issuer-service holds two modules (ADR-0004): authorization (P5 Btissam) and reconciliation (P7 Mouad).
 * These rules keep them apart, so each owner can change their own module safely and so the module
 * could become a separate service again by moving one folder.
 */
class ModuleBoundariesTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.cartati.issuer");

    @Test
    void authorizationNeverDependsOnReconciliation() {
        noClasses().that().resideInAPackage("..issuer.authorization..")
                .should().dependOnClassesThat().resideInAPackage("..issuer.reconciliation..")
                .allowEmptyShould(true)
                .check(CLASSES);
    }

    @Test
    void reconciliationUsesAuthorizationOnlyThroughItsServices() {
        noClasses().that().resideInAPackage("..issuer.reconciliation..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "..issuer.authorization.repository..",
                        "..issuer.authorization.domain..",
                        "..issuer.authorization.web..",
                        "..issuer.authorization.client..",
                        "..issuer.authorization.messaging..")
                .because("a module reads another one through its service package only")
                .allowEmptyShould(true)   // the reconciliation module has no code yet
                .check(CLASSES);
    }

    @Test
    void sharedCodeDependsOnNoModule() {
        noClasses().that().resideInAPackage("..issuer.shared..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "..issuer.authorization..", "..issuer.reconciliation..")
                .allowEmptyShould(true)
                .check(CLASSES);
    }
}
