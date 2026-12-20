package com.merchantcommerce.platform;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * Module boundary rules from docs/architecture/ARCHITECTURE.md §4. They fail the build when code
 * introduces a dependency cycle between modules or makes shared infrastructure depend on a module.
 */
@AnalyzeClasses(packages = "com.merchantcommerce.platform", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule modulesHaveNoDependencyCycles = slices()
            .matching("com.merchantcommerce.platform.(*)..")
            .should().beFreeOfCycles();

    @ArchTest
    static final ArchRule commonDoesNotDependOnBusinessModules = noClasses()
            .that().resideInAPackage("com.merchantcommerce.platform.common..")
            .should().dependOnClassesThat().resideOutsideOfPackages(
                    "com.merchantcommerce.platform.common..", "java..", "javax..", "jakarta..",
                    "org.springframework..", "org.slf4j..", "tools.jackson..", "com.fasterxml.jackson..");

    @ArchTest
    static final ArchRule otherModulesOnlyUseTheIdentityApiPackage = noClasses()
            .that().resideOutsideOfPackage("com.merchantcommerce.platform.identity..")
            .should().dependOnClassesThat().resideInAPackage("com.merchantcommerce.platform.identity")
            .allowEmptyShould(true);
}
