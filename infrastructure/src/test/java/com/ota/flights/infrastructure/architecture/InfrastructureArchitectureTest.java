package com.ota.flights.infrastructure.architecture;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

/** Hexagonal boundaries inside the infrastructure module (CLAUDE.md, ADR-0007). */
@DisplayName("Infrastructure architecture")
class InfrastructureArchitectureTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.ota.flights.infrastructure");

    @Test
    @DisplayName("adapters reach the application only through its ports; only config wires the use-case implementations")
    void adaptersUsePorts() {
        noClasses().that().resideOutsideOfPackage("..infrastructure.config..")
                .should().dependOnClassesThat().resideInAnyPackage(
                        "com.ota.flights.application.aggregation..", "com.ota.flights.application.ingestion..",
                        "com.ota.flights.application.airport..", "com.ota.flights.application.carrier..")
                .check(CLASSES);
        // InvalidCursorException is part of SearchFlightsUseCase's contract; the codec itself is not
        noClasses().that().resideOutsideOfPackage("..infrastructure.config..")
                .should().dependOnClassesThat(JavaClass.Predicates.resideInAPackage("com.ota.flights.application.cursor..")
                        .and(DescribedPredicate.not(JavaClass.Predicates.simpleName("InvalidCursorException"))))
                .check(CLASSES);
        noClasses().that().resideOutsideOfPackage("..infrastructure.config..")
                .should().dependOnClassesThat(JavaClass.Predicates.resideInAPackage("com.ota.flights.application.search..")
                        .and(DescribedPredicate.not(JavaClass.Predicates.simpleName("SearchCacheKeys"))))
                .check(CLASSES);
    }

    @Test
    @DisplayName("business controllers call input ports only; operational endpoints are the documented exception (ADR-0008)")
    void controllersUseInputPorts() {
        noClasses().that().resideInAPackage("..infrastructure.web..")
                .and().haveSimpleNameEndingWith("Controller").and().doNotHaveSimpleName("OperationsController")
                .should().dependOnClassesThat().resideInAnyPackage("com.ota.flights.application.port.out..",
                        "..infrastructure.persistence..", "..infrastructure.cache..", "..infrastructure.provider..",
                        "..infrastructure.messaging..")
                .check(CLASSES);
        noClasses().that().resideInAPackage("..infrastructure.web..")
                .should().dependOnClassesThat().resideInAnyPackage("..infrastructure.persistence..", "..infrastructure.cache..")
                .check(CLASSES);
    }

    @Test
    @DisplayName("persistence, cache and provider adapters do not depend on the messaging pipeline or on each other")
    void adaptersIndependent() {
        noClasses().that().resideInAnyPackage("..infrastructure.persistence..", "..infrastructure.cache..",
                        "..infrastructure.provider..")
                .should().dependOnClassesThat().resideInAnyPackage("..infrastructure.messaging..",
                        "..infrastructure.scheduling..", "..infrastructure.config..")
                .check(CLASSES);
        noClasses().that().resideInAPackage("..infrastructure.persistence..")
                .should().dependOnClassesThat().resideInAnyPackage("..infrastructure.cache..", "..infrastructure.provider..")
                .check(CLASSES);
        noClasses().that().resideInAPackage("..infrastructure.provider..")
                .should().dependOnClassesThat().resideInAnyPackage("..infrastructure.cache..", "..infrastructure.persistence..")
                .check(CLASSES);
    }
}
