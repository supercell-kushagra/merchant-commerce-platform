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
    static final ArchRule otherModulesOnlyUseTheIdentityApiPackage = onlyApiOf("identity");

    @ArchTest
    static final ArchRule otherModulesOnlyUseTheMerchantApiPackage = onlyApiOf("merchant");

    @ArchTest
    static final ArchRule otherModulesOnlyUseTheCatalogApiPackage = onlyApiOf("catalog");

    @ArchTest
    static final ArchRule otherModulesOnlyUseTheInventoryApiPackage = onlyApiOf("inventory");

    @ArchTest
    static final ArchRule otherModulesOnlyUseTheAuditApiPackage = onlyApiOf("audit");

    @ArchTest
    static final ArchRule otherModulesOnlyUseTheCartApiPackage = onlyApiOf("cart");

    @ArchTest
    static final ArchRule otherModulesOnlyUseTheOrderApiPackage = onlyApiOf("order");

    @ArchTest
    static final ArchRule otherModulesOnlyUseTheCheckoutApiPackage = onlyApiOf("checkout");

    @ArchTest
    static final ArchRule otherModulesOnlyUseThePaymentApiPackage = onlyApiOf("payment");

    @ArchTest
    static final ArchRule otherModulesOnlyUseTheRefundApiPackage = onlyApiOf("refund");

    /** The simulator plays an external provider: nothing may call it except through the PaymentGateway port. */
    @ArchTest
    static final ArchRule nothingDependsOnThePaymentSimulator = noClasses()
            .that().resideOutsideOfPackage("com.merchantcommerce.platform.paymentsim..")
            .should().dependOnClassesThat().resideInAPackage("com.merchantcommerce.platform.paymentsim..")
            .as("Only the PaymentGateway port reaches the simulator");

    /** ARCHITECTURE §4: order never calls payment; payment tells order about attempts. */
    @ArchTest
    static final ArchRule orderDoesNotDependOnPayment = noClasses()
            .that().resideInAPackage("com.merchantcommerce.platform.order..")
            .should().dependOnClassesThat().resideInAPackage("com.merchantcommerce.platform.payment..");

    /** Code outside a module may use its {@code api} package, never its internals. */
    private static ArchRule onlyApiOf(String module) {
        String root = "com.merchantcommerce.platform." + module;
        return noClasses()
                .that().resideOutsideOfPackage(root + "..")
                .should().dependOnClassesThat().resideInAPackage(root)
                .as("Other modules only use " + module + ".api")
                .allowEmptyShould(true);
    }
}
