package com.merchantcommerce.platform.merchant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import com.merchantcommerce.platform.TestcontainersConfiguration;
import com.merchantcommerce.platform.support.TestApi;
import com.merchantcommerce.platform.support.TestApi.MerchantAccount;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class MerchantOnboardingIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcClient jdbc;

    TestApi api;

    @BeforeEach
    void setUp() {
        api = new TestApi(mvc);
    }

    private List<String> auditActionsFor(String merchantId) {
        return jdbc.sql("SELECT action FROM audit_admin_action WHERE target_id = :id ORDER BY created_at, action")
                .param("id", UUID.fromString(merchantId))
                .query(String.class).list();
    }

    @Test
    void applicationCreatesMerchantLoginAndPendingStore() throws Exception {
        MerchantAccount merchant = api.pendingMerchant();

        mvc.perform(get("/api/auth/me").cookie(merchant.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("MERCHANT"));
        mvc.perform(get("/api/merchant/store").cookie(merchant.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(merchant.merchantId()))
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void duplicateEmailIsRejectedWithoutCreatingASecondStore() throws Exception {
        String email = TestApi.uniqueEmail("merchant");
        String storeName = TestApi.unique("Duplicate Store");
        api.applyAsMerchant(email, storeName).andExpect(status().isCreated());

        api.applyAsMerchant(email.toUpperCase(), storeName).andExpect(status().isConflict());

        long stores = jdbc.sql("SELECT count(*) FROM merchant_merchant WHERE name = :name")
                .param("name", storeName).query(Long.class).single();
        assertThat(stores).isEqualTo(1);
    }

    @Test
    void adminActivatesAndSuspendsAndEveryRealChangeIsAudited() throws Exception {
        MerchantAccount merchant = api.pendingMerchant();

        api.adminAction(merchant.merchantId(), "activate").andExpect(jsonPath("$.status").value("ACTIVE"));
        // Repeating is harmless: same result, nothing changes, no second audit record.
        api.adminAction(merchant.merchantId(), "activate").andExpect(jsonPath("$.status").value("ACTIVE"));
        api.adminAction(merchant.merchantId(), "suspend").andExpect(jsonPath("$.status").value("SUSPENDED"));

        mvc.perform(get("/api/merchant/store").cookie(merchant.session()))
                .andExpect(jsonPath("$.status").value("SUSPENDED"));
        assertThat(auditActionsFor(merchant.merchantId()))
                .containsExactly("MERCHANT_ACTIVATED", "MERCHANT_SUSPENDED");

        // Reactivation is allowed.
        api.adminAction(merchant.merchantId(), "activate").andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    void pendingMerchantCannotBeSuspendedAndUnknownMerchantIsNotFound() throws Exception {
        MerchantAccount merchant = api.pendingMerchant();

        api.adminAction(merchant.merchantId(), "suspend").andExpect(status().isConflict());
        api.adminAction(UUID.randomUUID().toString(), "activate").andExpect(status().isNotFound());
        assertThat(auditActionsFor(merchant.merchantId())).isEmpty();
    }

    @Test
    void onlyAdministratorsCanManageMerchants() throws Exception {
        MerchantAccount merchant = api.pendingMerchant();

        mvc.perform(get("/api/admin/merchants").cookie(api.customer())).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/merchants/{id}/activate", merchant.merchantId()).with(csrf()).cookie(merchant.session()))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/admin/merchants").cookie(api.admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '%s')].status".formatted(merchant.merchantId())).value("PENDING"));
    }

    @Test
    void customersHaveNoStore() throws Exception {
        mvc.perform(get("/api/merchant/store").cookie(api.customer())).andExpect(status().isForbidden());
    }

    @Test
    void invalidApplicationIsRejected() throws Exception {
        mvc.perform(post("/api/merchant-applications").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "not-an-email", "password": "short", "displayName": "", "storeName": ""}
                                """))
                .andExpect(status().isBadRequest());
    }
}
