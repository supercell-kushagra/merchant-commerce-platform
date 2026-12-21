package com.merchantcommerce.platform.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;
import com.merchantcommerce.platform.TestcontainersConfiguration;
import com.merchantcommerce.platform.payment.api.WebhookSecret;
import com.merchantcommerce.platform.support.Payments;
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
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

/** The admin home page's figures move with real orders; only administrators can see them. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AdminDashboardIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    WebhookSecret secret;

    TestApi api;
    Payments payments;

    @BeforeEach
    void setUp() {
        api = new TestApi(mvc);
        payments = new Payments(mvc, jdbc, secret);
    }

    private DocumentContext dashboard() throws Exception {
        return JsonPath.parse(mvc.perform(get("/api/admin/dashboard").cookie(api.admin()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }


    private static long statusCount(DocumentContext dashboard, String group, String status) {
        Map<String, Number> counts = dashboard.read("$." + group);
        return counts.getOrDefault(status, 0).longValue();
    }

    private static long today(DocumentContext dashboard, String field) {
        return dashboard.read("$.daily[13]." + field, Long.class);
    }

    @Test
    void aPaidOrderCountsOnTodaysBarInIndianTime() throws Exception {
        DocumentContext before = dashboard();
        List<Object> days = before.read("$.daily");
        assertThat(days).hasSize(14);
        assertThat(before.read("$.timeZone", String.class)).isEqualTo("Asia/Kolkata");
        assertThat(before.read("$.daily[13].date", String.class)).isEqualTo(LocalDate.now(ZoneId.of("Asia/Kolkata")).toString());
        assertThat(before.read("$.daily[0].date", String.class))
                .isEqualTo(LocalDate.now(ZoneId.of("Asia/Kolkata")).minusDays(13).toString());

        MerchantAccount merchant = api.activeMerchant();
        String product = api.stockedProduct(merchant, 25_000, 5);
        Cookie customer = api.customer();
        String orderId = JsonPath.read(api.checkout(customer, TestApi.newKey(), new Line(product, 2, 25_000))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.orderId");

        // Placed but not paid: not revenue yet.
        DocumentContext unpaid = dashboard();
        assertThat(today(unpaid, "paidOrders")).isEqualTo(today(before, "paidOrders"));
        assertThat(statusCount(unpaid, "customerOrders", "PENDING_PAYMENT"))
                .isEqualTo(statusCount(before, "customerOrders", "PENDING_PAYMENT") + 1);

        String attempt = JsonPath.read(payments.pay(customer, orderId, TestApi.newKey(), Payments.SUCCESS)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.attemptId");
        payments.deliverWebhooks(attempt);

        DocumentContext after = dashboard();
        assertThat(today(after, "paidOrders")).isEqualTo(today(before, "paidOrders") + 1);
        assertThat(today(after, "paidValuePaise")).isEqualTo(today(before, "paidValuePaise") + 50_000);
        assertThat(statusCount(after, "customerOrders", "PROCESSING"))
                .isEqualTo(statusCount(before, "customerOrders", "PROCESSING") + 1);
        assertThat(statusCount(after, "merchantOrders", "PENDING_DECISION"))
                .isEqualTo(statusCount(before, "merchantOrders", "PENDING_DECISION") + 1);
    }

    @Test
    void storesAwaitingApprovalAreCounted() throws Exception {
        long pending = statusCount(dashboard(), "stores", "PENDING");
        api.pendingMerchant();
        assertThat(statusCount(dashboard(), "stores", "PENDING")).isEqualTo(pending + 1);
        assertThat(dashboard().read("$.refunds.outstanding", Long.class)).isNotNull();
        assertThat(dashboard().read("$.events.backlog", Long.class)).isNotNull();
        assertThat(dashboard().read("$.payments.unknown", Long.class)).isNotNull();
    }

    @Test
    void onlyAdministratorsCanSeeTheDashboard() throws Exception {
        mvc.perform(get("/api/admin/dashboard")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/admin/dashboard").cookie(api.customer())).andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/dashboard").cookie(api.activeMerchant().session())).andExpect(status().isForbidden());
    }
}
