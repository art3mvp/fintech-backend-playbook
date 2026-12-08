package com.acme.invest.order.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import jakarta.persistence.Entity;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.base.DescribedPredicate.alwaysTrue;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.onionArchitecture;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

/**
 * Architecture rules as unit tests: the build fails when someone imports a JPA entity into the
 * domain or calls an adapter from a use case. Without this, package conventions erode within
 * months, especially with AI-generated code that "just makes it compile".
 */
@AnalyzeClasses(packages = "com.acme.invest.order", importOptions = ImportOption.DoNotIncludeTests.class)
class HexagonalArchitectureTest {

    /** Dependencies point inwards: adapters -> application -> domain, never the reverse. */
    @ArchTest
    static final ArchRule ports_and_adapters = onionArchitecture()
            .domainModels("..order.domain.model..", "..order.domain.event..", "..order.domain.exception..")
            .domainServices("..order.domain.service..")   // empty today, hence withOptionalLayers(true)
            .applicationServices("..order.application..")
            .adapter("web", "..order.adapter.in.web..")
            .adapter("persistence", "..order.adapter.out.persistence..")
            .adapter("messaging", "..order.adapter.out.messaging..")
            .adapter("portfolio", "..order.adapter.out.portfolio..")
            .adapter("pricing", "..order.adapter.out.pricing..")
            .withOptionalLayers(true)
            // The composition root (config package) legitimately wires adapters to ports.
            .ignoreDependency(resideInAPackage("..order.config.."), alwaysTrue());

    /** The domain is plain Java: no Spring, JPA, Jackson or Kafka types. */
    @ArchTest
    static final ArchRule domain_is_framework_free = noClasses()
            .that().resideInAPackage("..order.domain..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "org.springframework..", "jakarta.persistence..", "com.fasterxml.jackson..",
                    "org.apache.kafka..", "org.hibernate..");

    /** The application layer may use Java only (plus its own domain), not Spring. */
    @ArchTest
    static final ArchRule application_is_framework_free = noClasses()
            .that().resideInAPackage("..order.application..")
            .should().dependOnClassesThat().resideInAnyPackage("org.springframework..", "jakarta.persistence..");

    /** JPA entities never leave the persistence adapter. */
    @ArchTest
    static final ArchRule jpa_entities_stay_in_adapter = classes()
            .that().areAnnotatedWith(Entity.class)
            .should().resideInAPackage("..adapter.out.persistence..")
            .andShould().notBePublic();

    /** Controllers talk to use-case interfaces, never to the implementation class. */
    @ArchTest
    static final ArchRule controllers_use_ports = noClasses()
            .that().resideInAPackage("..adapter.in..")
            .should().dependOnClassesThat().resideInAPackage("..application.service..");

    @ArchTest
    static final ArchRule no_cycles_between_adapters = slices()
            .matching("..order.adapter.(*).(*)..")
            .should().beFreeOfCycles();
}
