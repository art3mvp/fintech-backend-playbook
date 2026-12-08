package com.acme.invest;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;
import org.springframework.modulith.docs.Documenter;

/**
 * Spring Modulith's equivalent of the ArchUnit rules, at MODULE level:
 *  - no cycles between application modules
 *  - other modules access only a module's API package, never its internal sub-packages
 *  - only the dependencies declared in @ApplicationModule(allowedDependencies) (if declared)
 * Complementary to the hexagonal ArchUnit test, which checks layers INSIDE one module.
 */
class ModularityTests {

    // AcmeInvestApplication is the @SpringBootApplication class in com.acme.invest (not shown).
    static final ApplicationModules modules = ApplicationModules.of(AcmeInvestApplication.class);

    @Test
    void verifiesModularStructure() {
        modules.verify();
    }

    @Test
    void writesDocumentation() {
        // Generates PlantUML component diagrams + module canvases under target/spring-modulith-docs.
        new Documenter(modules).writeDocumentation();
    }
}
