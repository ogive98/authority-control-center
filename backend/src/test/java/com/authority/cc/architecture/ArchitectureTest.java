package com.authority.cc.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

class ArchitectureTest {

    private static final JavaClasses MAIN_CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.authority.cc");

    @Test
    void domainAndCryptoPureOfSpring() {
        noClasses()
                .that()
                .resideInAnyPackage(
                        "com.authority.cc.identity.domain..",
                        "com.authority.cc.customers.domain..",
                        "com.authority.cc.instances.domain..",
                        "com.authority.cc.editions.domain..",
                        "com.authority.cc.licensing.domain..",
                        "com.authority.cc.entitlements.domain..",
                        "com.authority.cc.operations.domain..",
                        "com.authority.cc.agent.domain..",
                        "com.authority.cc.commands.domain..",
                        "com.authority.cc.registry.domain..",
                        "com.authority.cc.releases.domain..",
                        "com.authority.cc.supervision.domain..",
                        "com.authority.cc.billing.domain..",
                        "com.authority.cc.marketplace.domain..",
                        "com.authority.cc.support.domain..",
                        "com.authority.cc.slo.domain..",
                        "com.authority.cc.portal.domain..",
                        "com.authority.cc.oidc.domain..",
                        "com.authority.cc.authenticity.domain..",
                        "com.authority.cc.alerts.domain..",
                        "com.authority.cc.metrics.domain..",
                        "com.authority.cc.retention.domain..",
                        "com.authority.cc.audit.domain..",
                        "com.authority.cc.shared.crypto..",
                        "com.authority.cc.shared.csv..",
                        "com.authority.cc.shared.audit.AuditHasher",
                        "com.authority.cc.shared.audit.AuditChainVerifier")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("org.springframework..")
                .check(MAIN_CLASSES);
    }

    @Test
    void httpLayerDoesNotAccessPersistenceDirectly() {
        noClasses()
                .that()
                .resideInAPackage("..infrastructure.http..")
                .should()
                .dependOnClassesThat()
                .resideInAPackage("..persistence..")
                .check(MAIN_CLASSES);
    }
}
