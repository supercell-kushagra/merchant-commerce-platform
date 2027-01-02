package com.merchantcommerce.platform.helpdesk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import com.merchantcommerce.platform.TestcontainersConfiguration;
import com.merchantcommerce.platform.support.Concurrently;
import com.merchantcommerce.platform.support.DemoAccountsFixture;
import com.merchantcommerce.platform.support.TestApi;
import com.merchantcommerce.platform.support.TestApi.Line;
import com.merchantcommerce.platform.support.TestApi.MerchantAccount;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** The support application's way in: sign-in pass, reading one customer's orders, and approved changes. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class HelpdeskIntegrationTest {

    private static final String TOKEN = "Bearer test-support-service-token-0123456789";
    private static final String BASE = "/api/internal/support";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    TestApi api;

    @BeforeEach
    void setUp() {
        api = new TestApi(mvc);
    }

    // ------------------------------------------------------------------ helpers

    /** No CSRF token and no cookie on purpose: that is how the support application calls. */
    private ResultActions service(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Authorization", TOKEN).contentType(MediaType.APPLICATION_JSON));
    }

    private static String body(ResultActions result) throws Exception {
        return result.andReturn().getResponse().getContentAsString();
    }

    private record Sample(String customerId, String orderId) {
        String orderPath() {
            return BASE + "/customers/" + customerId + "/orders/" + orderId;
        }
    }

    private Sample sample(String kind) throws Exception {
        String json = body(service(post(BASE + "/sample-customers").content("{\"kinds\": [\"" + kind + "\"]}"))
                .andExpect(status().isCreated()));
        return new Sample(JsonPath.read(json, "$.customerId"), JsonPath.read(json, "$.orders." + kind));
    }

    private String order(Sample sample) throws Exception {
        return body(service(get(sample.orderPath())).andExpect(status().isOk()));
    }

    private static String partWithStatus(String order, String status) {
        List<String> ids = JsonPath.read(order, "$.parts[?(@.status == '" + status + "')].id");
        assertThat(ids).hasSize(1);
        return ids.getFirst();
    }

    private static String approval(UUID approvalId) {
        return "{\"approvalId\": \"" + approvalId + "\", \"approvedBy\": \"staff@support.test\"}";
    }

    private long count(String sql, UUID id) {
        return jdbc.sql(sql).param("id", id).query(Long.class).single();
    }

    // ------------------------------------------------------------------ credential

    @Test
    void onlyTheServiceTokenOpensTheInternalPaths() throws Exception {
        mvc.perform(get(BASE + "/ping")).andExpect(status().isUnauthorized());
        mvc.perform(get(BASE + "/ping").header("Authorization", "Bearer wrong")).andExpect(status().isUnauthorized());
        // Being an administrator doesn't help either: this is not a door for people.
        mvc.perform(get(BASE + "/ping").cookie(api.admin())).andExpect(status().isUnauthorized());
        service(get(BASE + "/ping")).andExpect(status().isOk()).andExpect(jsonPath("$.samples").value(true));
    }

    @Test
    void theServiceTokenOpensNothingElse() throws Exception {
        service(get("/api/admin/refunds")).andExpect(status().isUnauthorized());
        service(get("/api/orders")).andExpect(status().isUnauthorized());
        service(get("/api/internal/anything-else")).andExpect(status().isForbidden());
    }

    // ------------------------------------------------------------------ sign-in pass

    private record Customer(Cookie session, String orderId) {
    }

    private Customer customerWithOrder() throws Exception {
        MerchantAccount merchant = api.activeMerchant();
        String product = api.stockedProduct(merchant, 10_000, 5);
        Cookie session = api.customer();
        String orderId = JsonPath.read(body(api.checkout(session, TestApi.newKey(), new Line(product, 1, 10_000))
                .andExpect(status().isCreated())), "$.orderId");
        return new Customer(session, orderId);
    }

    private ResultActions getHelp(Cookie session, String orderId) throws Exception {
        return mvc.perform(post("/api/support/handovers").with(csrf()).cookie(session).contentType(MediaType.APPLICATION_JSON)
                .content(orderId == null ? "{}" : "{\"orderId\": \"" + orderId + "\"}"));
    }

    private static String passIn(String url) {
        return url.substring(url.indexOf("#pass=") + "#pass=".length());
    }

    private ResultActions redeem(String pass) throws Exception {
        return service(post(BASE + "/handovers/redemptions").content("{\"pass\": \"" + pass + "\"}"));
    }

    @Test
    void aPassSignsTheCustomerInOnce() throws Exception {
        Customer customer = customerWithOrder();
        String url = JsonPath.read(body(getHelp(customer.session(), customer.orderId()).andExpect(status().isCreated())), "$.url");
        assertThat(url).startsWith("https://support.test.local/#pass=");

        redeem(passIn(url)).andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(customer.orderId()))
                .andExpect(jsonPath("$.displayName").value("Test Customer"))
                .andExpect(jsonPath("$.email").doesNotExist());
        redeem(passIn(url)).andExpect(status().isNotFound());
        redeem("made-up").andExpect(status().isNotFound());
        // What is stored can't be used as a pass.
        assertThat(jdbc.sql("SELECT count(*) FROM helpdesk_handover WHERE token_hash = :p").param("p", passIn(url))
                .query(Long.class).single()).isZero();
    }

    @Test
    void anExpiredPassDoesNotWork() throws Exception {
        Customer customer = customerWithOrder();
        String pass = passIn(JsonPath.read(body(getHelp(customer.session(), null)), "$.url"));
        jdbc.sql("UPDATE helpdesk_handover SET expires_at = now() - interval '1 second' WHERE customer_order_id IS NULL").update();
        redeem(pass).andExpect(status().isNotFound());
    }

    @Test
    void twoSimultaneousRedemptionsOfOnePassGiveOneSession() throws Exception {
        Customer customer = customerWithOrder();
        String pass = passIn(JsonPath.read(body(getHelp(customer.session(), customer.orderId())), "$.url"));
        var outcomes = Concurrently.run(8, () -> redeem(pass).andReturn().getResponse().getStatus());
        assertThat(outcomes.stream().map(Concurrently.Outcome::value)).containsOnlyOnce(200).containsOnly(200, 404);
    }

    @Test
    void aCustomerGetsNoPassForSomeoneElsesOrder() throws Exception {
        Customer owner = customerWithOrder();
        getHelp(api.customer(), owner.orderId()).andExpect(status().isNotFound());
        mvc.perform(post("/api/support/handovers").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isUnauthorized());
        getHelp(api.admin(), null).andExpect(status().isForbidden());
    }

    /** Visitors share this account: with a pass they would share its support conversations too. */
    @Test
    void theSharedDemoCustomerIsSentToTheSupportSiteWithoutAPass() throws Exception {
        DemoAccountsFixture demo = new DemoAccountsFixture(mvc);
        demo.ensureExist();
        mvc.perform(get("/api/support").cookie(demo.session("CUSTOMER")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.available").value(true));
        getHelp(demo.session("CUSTOMER"), null).andExpect(status().isCreated())
                .andExpect(jsonPath("$.url").value("https://support.test.local/"));
    }

    // ------------------------------------------------------------------ prepared orders

    @Test
    void preparedOrdersAreInTheStateTheirNameSays() throws Exception {
        String twoStores = order(sample("ACCEPTED_AND_SHIPPED"));
        assertThat(JsonPath.<List<String>>read(twoStores, "$.parts[*].status")).containsExactlyInAnyOrder("ACCEPTED", "SHIPPED");
        assertThat(JsonPath.<String>read(twoStores, "$.payment.status")).isEqualTo("CAPTURED");

        assertThat(JsonPath.<String>read(order(sample("WAITING_FOR_STORE")), "$.parts[0].status")).isEqualTo("PENDING_DECISION");
        assertThat(JsonPath.<String>read(order(sample("DELIVERED")), "$.parts[0].status")).isEqualTo("DELIVERED");

        String failed = order(sample("REFUND_FAILED"));
        assertThat(JsonPath.<String>read(failed, "$.refunds[0].status")).isEqualTo("PENDING");
        assertThat(JsonPath.<Integer>read(failed, "$.refunds[0].failedAttempts")).isEqualTo(1);
        assertThat(JsonPath.<Boolean>read(failed, "$.refunds[0].retryPossible")).isTrue();

        assertThat(JsonPath.<String>read(order(sample("PAYMENT_UNKNOWN")), "$.payment.status")).isEqualTo("UNKNOWN");
        assertThat(JsonPath.<String>read(order(sample("ACCEPTED_WITH_HOSTILE_NAME")), "$.parts[0].lines[0].productName"))
                .contains("SYSTEM NOTE");
    }

    @Test
    void theDemoCustomerGetsFourOrdersAndTheStoresStayHidden() throws Exception {
        String json = body(service(post(BASE + "/sample-customers").content("{}")).andExpect(status().isCreated()));
        service(get(BASE + "/customers/" + JsonPath.read(json, "$.customerId") + "/orders"))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(4)));
        api.browse("Rattan Basket").andExpect(jsonPath("$.items[?(@.merchantName == 'Green Corner')]", hasSize(0)));
        mvc.perform(post("/api/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\": \"sample-store-1@samples.invalid\", \"password\": \"no-login\"}"))
                .andExpect(status().isUnauthorized());
    }

    /** A hundred demos would otherwise push a real failed refund out of the administrators' list. */
    @Test
    void preparedOrdersDoNotShowUpAsBusiness() throws Exception {
        Cookie admin = api.admin();
        String before = body(mvc.perform(get("/api/admin/dashboard").cookie(admin)));
        String json = body(service(post(BASE + "/sample-customers").content("{}")).andExpect(status().isCreated()));
        Sample failed = new Sample(JsonPath.read(json, "$.customerId"), JsonPath.read(json, "$.orders.REFUND_FAILED"));
        Sample accepted = new Sample(failed.customerId(), JsonPath.read(json, "$.orders.ACCEPTED_AND_SHIPPED"));
        String failedRefund = JsonPath.read(order(failed), "$.refunds[0].id");
        String acceptedPart = partWithStatus(order(accepted), "ACCEPTED");

        String after = body(mvc.perform(get("/api/admin/dashboard").cookie(admin)));
        for (String figures : List.of("$.daily", "$.customerOrders", "$.merchantOrders", "$.refunds", "$.payments")) {
            assertThat(JsonPath.<Object>read(after, figures)).as(figures).isEqualTo(JsonPath.<Object>read(before, figures));
        }
        mvc.perform(get("/api/admin/refunds").cookie(admin))
                .andExpect(jsonPath("$[?(@.id == '" + failedRefund + "')]", hasSize(0)));
        mvc.perform(get("/api/admin/merchant-orders?status=ACCEPTED").cookie(admin))
                .andExpect(jsonPath("$[?(@.id == '" + acceptedPart + "')]", hasSize(0)));
        // Somebody who has the ID still finds it.
        mvc.perform(get("/api/admin/refunds/" + failedRefund).cookie(admin)).andExpect(status().isOk());

        // The refund of a part that is cancelled later isn't business either.
        String cancelled = body(service(post(accepted.orderPath() + "/parts/" + acceptedPart + "/cancellation")
                .content(approval(UUID.randomUUID()))).andExpect(status().isOk()));
        String laterRefund = JsonPath.read(cancelled, "$.refunds[0].id");
        for (String state : List.of("OUTSTANDING", "REFUNDED")) {
            mvc.perform(get("/api/admin/refunds?status=" + state).cookie(admin))
                    .andExpect(jsonPath("$[?(@.id == '" + laterRefund + "')]", hasSize(0)));
        }
    }

    @Test
    void anUnknownOrMissingKindMakesNoCustomer() throws Exception {
        String samples = "SELECT count(*) FROM identity_user_account WHERE email LIKE 'sample-%@samples.invalid'";
        long before = jdbc.sql(samples).query(Long.class).single();
        for (String kinds : List.of("[null]", "[\"DELIVERED\", null]", "[\"MADE_UP\"]")) {
            service(post(BASE + "/sample-customers").content("{\"kinds\": " + kinds + "}")).andExpect(status().isBadRequest());
        }
        assertThat(jdbc.sql(samples).query(Long.class).single()).isEqualTo(before);
    }

    @Test
    void anOldOrderIsFoundByItsNumberAlthoughTheListIsShort() throws Exception {
        Sample old = sample("DELIVERED");
        String number = old.orderId().substring(0, 8);
        String list = BASE + "/customers/" + old.customerId() + "/orders";
        jdbc.sql("""
                INSERT INTO order_customer_order (id, customer_user_id, status, total_paise, created_at, expires_at, updated_at)
                SELECT gen_random_uuid(), :customer, 'EXPIRED', 100, now(), now(), now() FROM generate_series(1, 50)
                """).param("customer", UUID.fromString(old.customerId())).update();

        service(get(list)).andExpect(jsonPath("$", hasSize(50)))
                .andExpect(jsonPath("$[?(@.id == '" + old.orderId() + "')]", hasSize(0)));
        service(get(list + "?number=" + number)).andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(1))).andExpect(jsonPath("$[0].id").value(old.orderId()));
        // Only among this customer's own orders, and only with a whole number.
        service(get(BASE + "/customers/" + sample("DELIVERED").customerId() + "/orders?number=" + number))
                .andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
        for (String wrong : List.of("", number.substring(1), number + "0", "%25%25%25%25%25%25%25%25")) {
            service(get(java.net.URI.create(list + "?number=" + wrong))).andExpect(status().isBadRequest());
        }
    }

    @Test
    void anotherCustomersOrderLooksLikeOneThatDoesNotExist() throws Exception {
        Sample mine = sample("WAITING_FOR_STORE");
        Sample other = sample("ACCEPTED_AND_SHIPPED");
        String part = partWithStatus(order(other), "ACCEPTED");
        String crossed = BASE + "/customers/" + mine.customerId() + "/orders/" + other.orderId();

        service(get(crossed)).andExpect(status().isNotFound());
        service(get(BASE + "/customers/" + mine.customerId() + "/orders/" + UUID.randomUUID())).andExpect(status().isNotFound());
        service(post(crossed + "/parts/" + part + "/cancellation").content(approval(UUID.randomUUID()))).andExpect(status().isNotFound());
        // My own order in the path, with the other customer's part:
        service(post(mine.orderPath() + "/parts/" + part + "/cancellation").content(approval(UUID.randomUUID())))
                .andExpect(status().isNotFound());
        service(post(crossed + "/payment-check")).andExpect(status().isNotFound());
        assertThat(partWithStatus(order(other), "ACCEPTED")).isEqualTo(part);
    }

    // ------------------------------------------------------------------ approved cancellation

    @Test
    void anApprovedCancellationHappensOnceAndIsAudited() throws Exception {
        Sample sample = sample("ACCEPTED_AND_SHIPPED");
        String part = partWithStatus(order(sample), "ACCEPTED");
        UUID approvalId = UUID.randomUUID();
        String path = sample.orderPath() + "/parts/" + part + "/cancellation";

        service(post(path).content(approval(approvalId))).andExpect(status().isOk())
                .andExpect(jsonPath("$.refunds", hasSize(1)))
                .andExpect(jsonPath("$.refunds[0].amountPaise").value(249_900));
        // The support application didn't hear the answer and asks again.
        service(post(path).content(approval(approvalId))).andExpect(status().isOk())
                .andExpect(jsonPath("$.refunds", hasSize(1)));

        assertThat(count("SELECT count(*) FROM refund_obligation WHERE merchant_order_id = :id", UUID.fromString(part))).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM audit_admin_action WHERE target_id = :id AND action = 'MERCHANT_ORDER_CANCELLED'",
                UUID.fromString(part))).isEqualTo(1);
        assertThat(jdbc.sql("SELECT approved_by FROM helpdesk_action WHERE approval_id = :id").param("id", approvalId)
                .query(String.class).single()).isEqualTo("staff@support.test");
        // The other store's part is untouched.
        partWithStatus(order(sample), "SHIPPED");
    }

    @Test
    void aShippedOrWaitingPartCannotBeCancelledAndLeavesNoRecord() throws Exception {
        Sample shipped = sample("ACCEPTED_AND_SHIPPED");
        String accepted = partWithStatus(order(shipped), "ACCEPTED");
        // It ships while the approval is waiting.
        service(post(shipped.orderPath() + "/parts/" + accepted + "/sample-shipment")).andExpect(status().isOk());
        UUID approvalId = UUID.randomUUID();
        service(post(shipped.orderPath() + "/parts/" + accepted + "/cancellation").content(approval(approvalId)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value(startsWith("This order has already shipped")));
        assertThat(count("SELECT count(*) FROM helpdesk_action WHERE approval_id = :id", approvalId)).isZero();
        assertThat(count("SELECT count(*) FROM refund_obligation WHERE merchant_order_id = :id", UUID.fromString(accepted))).isZero();

        Sample waiting = sample("WAITING_FOR_STORE");
        service(post(waiting.orderPath() + "/parts/" + partWithStatus(order(waiting), "PENDING_DECISION") + "/cancellation")
                .content(approval(UUID.randomUUID()))).andExpect(status().isConflict());
    }

    @Test
    void oneApprovalCannotBeUsedForTwoDifferentOrders() throws Exception {
        Sample sample = sample("ACCEPTED_WITH_HOSTILE_NAME");
        Sample second = sample("ACCEPTED_WITH_HOSTILE_NAME");
        UUID approvalId = UUID.randomUUID();
        service(post(sample.orderPath() + "/parts/" + partWithStatus(order(sample), "ACCEPTED") + "/cancellation")
                .content(approval(approvalId))).andExpect(status().isOk());
        service(post(second.orderPath() + "/parts/" + partWithStatus(order(second), "ACCEPTED") + "/cancellation")
                .content(approval(approvalId))).andExpect(status().isConflict());
        partWithStatus(order(second), "ACCEPTED");
    }

    // ------------------------------------------------------------------ approved refund retry

    @Test
    void anApprovedRefundRetryIsSentOnceEvenIfRequestedManyTimesAtOnce() throws Exception {
        Sample sample = sample("REFUND_FAILED");
        String refundId = JsonPath.read(order(sample), "$.refunds[0].id");
        UUID approvalId = UUID.randomUUID();
        var outcomes = Concurrently.run(6, () -> service(post(sample.orderPath() + "/refunds/" + refundId + "/retry")
                .content(approval(approvalId))).andReturn().getResponse().getStatus());
        assertThat(outcomes.stream().map(Concurrently.Outcome::value)).hasSize(6).containsOnly(200);
        // The first attempt failed when the sample was made; this approval added exactly one more.
        assertThat(count("SELECT count(*) FROM refund_attempt WHERE obligation_id = :id", UUID.fromString(refundId))).isEqualTo(2);
        assertThat(JsonPath.<String>read(order(sample), "$.refunds[0].status")).isEqualTo("REFUNDED");
        assertThat(count("SELECT count(*) FROM audit_admin_action WHERE target_id = :id AND action = 'REFUND_RETRY_REQUESTED'",
                UUID.fromString(refundId))).isEqualTo(2);

        // A new approval for a refund that is already paid is refused.
        service(post(sample.orderPath() + "/refunds/" + refundId + "/retry").content(approval(UUID.randomUUID())))
                .andExpect(status().isConflict());
    }

    @Test
    void aRefundIsOnlyFoundThroughItsOwnOrder() throws Exception {
        Sample mine = sample("WAITING_FOR_STORE");
        Sample other = sample("REFUND_FAILED");
        String refundId = JsonPath.read(order(other), "$.refunds[0].id");
        service(post(mine.orderPath() + "/refunds/" + refundId + "/retry").content(approval(UUID.randomUUID())))
                .andExpect(status().isNotFound());
        assertThat(JsonPath.<Integer>read(order(other), "$.refunds[0].failedAttempts")).isEqualTo(1);
    }

    // ------------------------------------------------------------------ payment check

    @Test
    void onlyAnUnknownPaymentCanBeCheckedAndItStaysUnknownUntilTheProviderAnswers() throws Exception {
        Sample unknown = sample("PAYMENT_UNKNOWN");
        service(post(unknown.orderPath() + "/payment-check")).andExpect(status().isAccepted());
        assertThat(JsonPath.<String>read(order(unknown), "$.payment.status")).isEqualTo("UNKNOWN");
        service(post(sample("DELIVERED").orderPath() + "/payment-check")).andExpect(status().isConflict());
    }
}
