package io.votee.campaign;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.equivalentTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import io.votee.platform.Uuid7;

/** Dependency rules of the layered structure (docs/adr/0013-layered-code-structure.md). */
@AnalyzeClasses(packages = "io.votee.campaign", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule domainIsPlainJava = classes().that().resideInAPackage("io.votee.campaign.domain..")
            .should().onlyDependOnClassesThat(resideInAnyPackage("java..", "io.votee.campaign.domain..")
                    .or(equivalentTo(Uuid7.class)));

    @ArchTest
    static final ArchRule applicationDependsOnlyOnDomainAndTransactions = classes()
            .that().resideInAPackage("io.votee.campaign.application..")
            .should().onlyDependOnClassesThat(resideInAnyPackage("java..", "io.votee.campaign.domain..",
                    "io.votee.campaign.application..", "org.springframework.transaction.annotation..", "org.slf4j..")
                    .or(equivalentTo(Uuid7.class)));

    @ArchTest
    static final ArchRule webDoesNotReachIntoPersistence = noClasses()
            .that().resideInAPackage("io.votee.campaign.infrastructure.web..")
            .should().dependOnClassesThat().resideInAPackage("io.votee.campaign.infrastructure.persistence..");

    @ArchTest
    static final ArchRule messagingDoesNotReachIntoPersistence = noClasses()
            .that().resideInAPackage("io.votee.campaign.infrastructure.messaging..")
            .should().dependOnClassesThat().resideInAPackage("io.votee.campaign.infrastructure.persistence..");
}
