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

    @ArchTest
    static final ArchRule otherModulesOnlyUseTheOutboxApiPackage = onlyApiOf("outbox");

    /** The helpdesk only brings the other modules together for the support application. */
    @ArchTest
    static final ArchRule nothingDependsOnTheHelpdesk = noClasses()
            .that().resideOutsideOfPackage("com.merchantcommerce.platform.helpdesk..")
            .should().dependOnClassesThat().resideInAPackage("com.merchantcommerce.platform.helpdesk..");

    /** ops is a read model built from events: nothing may depend on it. */
    @ArchTest
    static final ArchRule nothingDependsOnOps = noClasses()
            .that().resideOutsideOfPackage("com.merchantcommerce.platform.ops..")
            .should().dependOnClassesThat().resideInAPackage("com.merchantcommerce.platform.ops..");

    /** The outbox is infrastructure every module writes to: it must not know any of them. */
    @ArchTest
    static final ArchRule outboxDependsOnNoBusinessModule = noClasses()
            .that().resideInAPackage("com.merchantcommerce.platform.outbox..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "com.merchantcommerce.platform.identity..", "com.merchantcommerce.platform.merchant..",
                    "com.merchantcommerce.platform.catalog..", "com.merchantcommerce.platform.inventory..",
                    "com.merchantcommerce.platform.cart..", "com.merchantcommerce.platform.order..",
                    "com.merchantcommerce.platform.checkout..", "com.merchantcommerce.platform.payment..",
                    "com.merchantcommerce.platform.paymentsim..", "com.merchantcommerce.platform.refund..",
                    "com.merchantcommerce.platform.ops..");

    /** The simulator plays an external provider: nothing may call it except through the gateway ports. */
    @ArchTest
    static final ArchRule nothingDependsOnThePaymentSimulator = noClasses()
            .that().resideOutsideOfPackage("com.merchantcommerce.platform.paymentsim..")
            .should().dependOnClassesThat().resideInAPackage("com.merchantcommerce.platform.paymentsim..")
            .as("Only the PaymentGateway and RefundGateway ports reach the simulator");

    /**
     * ARCHITECTURE §4: refund stores what it needs when an obligation is opened, and reaches the
     * provider only through its own RefundGateway port, so it never calls payment or order.
     */
    @ArchTest
    static final ArchRule refundDoesNotDependOnPaymentOrOrder = noClasses()
            .that().resideInAPackage("com.merchantcommerce.platform.refund..")
            .should().dependOnClassesThat().resideInAnyPackage(
                    "com.merchantcommerce.platform.payment..", "com.merchantcommerce.platform.order..");

    /** ARCHITECTURE §4: order never calls payment; payment tells order about attempts. */
    @ArchTest
    static final ArchRule orderDoesNotDependOnPayment = noClasses()
            .that().resideInAPackage("com.merchantcommerce.platform.order..")
            .should().dependOnClassesThat().resideInAPackage("com.merchantcommerce.platform.payment..");

    /**
     * The production image runs on a JRE without the jdk.random module, so these calls fail at
     * start-up there while working in tests (which run on the full JDK). Use ThreadLocalRandom.
     */
    @ArchTest
    static final ArchRule noRandomGeneratorFactoriesMissingFromTheProductionJre = noClasses()
            .should().callMethod(java.util.random.RandomGenerator.class, "getDefault")
            .orShould().callMethod(java.util.random.RandomGenerator.class, "of", String.class)
            .orShould().callMethod(java.util.random.RandomGeneratorFactory.class, "of", String.class)
            .as("No RandomGenerator.getDefault()/of(): jdk.random is not in the production JRE");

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
