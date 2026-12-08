package com.acme.invest.order.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;

/**
 * Even a layered app benefits from enforced layers: controllers must not reach repositories.
 *
 * NOTE: run against the layered snippet as written, the "layers" rule FAILS, on purpose:
 * OrderService imports controller.dto.PlaceOrderRequest/OrderResponse, i.e. the Service layer
 * depends on the Controller layer. That upward dependency is the most common erosion in
 * layered Spring apps, and this is how you would catch it. Fix: give the service its own
 * input/output types (which is the first step towards ports, see migration in README).
 */
@AnalyzeClasses(packages = "com.acme.invest.order", importOptions = ImportOption.DoNotIncludeTests.class)
class LayeredArchitectureTest {

    @ArchTest
    static final ArchRule layers = layeredArchitecture()
            .consideringOnlyDependenciesInLayers()
            .layer("Controller").definedBy("..order.controller..")
            .layer("Service").definedBy("..order.service..")
            .layer("Repository").definedBy("..order.repository..")
            .whereLayer("Controller").mayNotBeAccessedByAnyLayer()
            .whereLayer("Service").mayOnlyBeAccessedByLayers("Controller")
            .whereLayer("Repository").mayOnlyBeAccessedByLayers("Service");

    /** Entities must not be returned by controllers (they would become the public API). */
    @ArchTest
    static final ArchRule controllers_do_not_return_entities = noClasses()
            .that().resideInAPackage("..order.controller")   // the controller package itself, not dto
            .should().dependOnClassesThat().areAnnotatedWith(jakarta.persistence.Entity.class);
}
