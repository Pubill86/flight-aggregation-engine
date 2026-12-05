package com.ota.flights.application.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

/** ADR-0001/0007: application depends on the domain and the JDK only; ports do not depend on services. */
@AnalyzeClasses(packages = "com.ota.flights.application", importOptions = ImportOption.DoNotIncludeTests.class)
class ApplicationArchitectureTest {

    @ArchTest
    static final ArchRule only_domain_and_jdk = classes()
            .that().resideInAPackage("com.ota.flights.application..")
            .should().onlyDependOnClassesThat()
            .resideInAnyPackage("com.ota.flights.application..", "com.ota.flights.domain..", "java..",
                    "javax.crypto..") // JDK crypto (HMAC for cursors), not a framework
            .because("the application layer must stay framework-free (ADR-0007)");

    @ArchTest
    static final ArchRule no_io = noClasses()
            .that().resideInAPackage("com.ota.flights.application..")
            .should().dependOnClassesThat().resideInAnyPackage("java.sql..", "java.net..", "java.nio.file..")
            .because("I/O belongs to adapters behind output ports");

    @ArchTest
    static final ArchRule ports_do_not_know_services = noClasses()
            .that().resideInAPackage("com.ota.flights.application.port..")
            .should().dependOnClassesThat()
            .resideInAnyPackage("com.ota.flights.application.search..", "com.ota.flights.application.aggregation..",
                    "com.ota.flights.application.ingestion..", "com.ota.flights.application.airport..",
                    "com.ota.flights.application.carrier..")
            .because("adapters depend on ports, never on use-case implementations");

    @ArchTest
    static final ArchRule services_are_independent = slices()
            .matching("com.ota.flights.application.(search|aggregation|ingestion)..")
            .should().notDependOnEachOther();
}
