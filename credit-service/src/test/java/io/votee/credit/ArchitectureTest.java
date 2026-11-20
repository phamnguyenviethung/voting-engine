package io.votee.credit;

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
@AnalyzeClasses(packages = "io.votee.credit", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule domainIsPlainJava = classes().that().resideInAPackage("io.votee.credit.domain..")
            .should().onlyDependOnClassesThat(resideInAnyPackage("java..", "io.votee.credit.domain..")
                    .or(equivalentTo(Uuid7.class)));

    @ArchTest
    static final ArchRule applicationDependsOnlyOnDomainAndTransactions = classes()
            .that().resideInAPackage("io.votee.credit.application..")
            .should().onlyDependOnClassesThat(resideInAnyPackage("java..", "io.votee.credit.domain..",
                    "io.votee.credit.application..", "org.springframework.transaction.annotation..", "org.slf4j..")
                    .or(equivalentTo(Uuid7.class)));

    @ArchTest
    static final ArchRule webDoesNotReachIntoPersistence = noClasses()
            .that().resideInAPackage("io.votee.credit.infrastructure.web..")
            .should().dependOnClassesThat().resideInAPackage("io.votee.credit.infrastructure.persistence..");

    @ArchTest
    static final ArchRule messagingDoesNotReachIntoPersistence = noClasses()
            .that().resideInAPackage("io.votee.credit.infrastructure.messaging..")
            .should().dependOnClassesThat().resideInAPackage("io.votee.credit.infrastructure.persistence..");
}
