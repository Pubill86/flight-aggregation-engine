package com.ota.flights.domain.architecture;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

/**
 * ADR-0001: the domain depends on the JDK only. This test complements the module boundary
 * (the domain POM has no compile dependencies) so a violation fails fast with a clear message.
 */
@AnalyzeClasses(packages = "com.ota.flights.domain", importOptions = ImportOption.DoNotIncludeTests.class)
class DomainIsolationTest {

    @ArchTest
    static final ArchRule domain_depends_only_on_jdk = classes()
            .that().resideInAPackage("com.ota.flights.domain..")
            .should().onlyDependOnClassesThat()
            .resideInAnyPackage("com.ota.flights.domain..", "java..")
            .because("the domain must be isolated from frameworks, network clients and databases (ADR-0001)");

    @ArchTest
    static final ArchRule no_io_or_sql_in_domain = noClasses()
            .that().resideInAPackage("com.ota.flights.domain..")
            .should().dependOnClassesThat()
            .resideInAnyPackage("java.sql..", "java.net..", "java.io..", "java.nio.file..", "java.util.concurrent..")
            .because("the domain performs no I/O and no concurrency; adapters do");

    @ArchTest
    static final ArchRule no_package_cycles = slices()
            .matching("com.ota.flights.domain.(*)..")
            .should().beFreeOfCycles();
}
