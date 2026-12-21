package com.merchantcommerce.platform.identity;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.merchantcommerce.platform.TestcontainersConfiguration;
import com.merchantcommerce.platform.support.DemoAccountsFixture;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

/** One-click demo sign-in: only the configured customer and merchant, never an administrator. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class DemoAccountsIntegrationTest {

    @Autowired
    MockMvc mvc;

    DemoAccountsFixture demo;

    @BeforeEach
    void setUp() throws Exception {
        demo = new DemoAccountsFixture(mvc);
        demo.ensureExist();
    }

    @Test
    void theLoginPageIsOfferedTheConfiguredCustomerAndMerchant() throws Exception {
        mvc.perform(get("/api/auth/demo-accounts"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.roles.length()").value(2))
                .andExpect(jsonPath("$.roles[0]").value("CUSTOMER"))
                .andExpect(jsonPath("$.roles[1]").value("MERCHANT"));
    }

    @Test
    void demoLoginStartsARealSessionForThatAccount() throws Exception {
        Cookie customer = demo.session("CUSTOMER");
        mvc.perform(get("/api/auth/me").cookie(customer))
                .andExpect(jsonPath("$.email").value(DemoAccountsFixture.CUSTOMER_EMAIL))
                .andExpect(jsonPath("$.role").value("CUSTOMER"))
                .andExpect(jsonPath("$.demo").value(true));
        mvc.perform(get("/api/cart").cookie(customer)).andExpect(status().isOk());

        Cookie merchant = demo.session("MERCHANT");
        mvc.perform(get("/api/auth/me").cookie(merchant))
                .andExpect(jsonPath("$.email").value(DemoAccountsFixture.MERCHANT_EMAIL))
                .andExpect(jsonPath("$.role").value("MERCHANT"));
        mvc.perform(get("/api/merchant/orders").cookie(merchant)).andExpect(status().isOk());

        mvc.perform(get("/api/auth/me").cookie(new com.merchantcommerce.platform.support.TestApi(mvc).customer()))
                .andExpect(jsonPath("$.demo").value(false));
    }

    @Test
    void thereIsNeverADemoAdministrator() throws Exception {
        demo.demoLogin("ADMIN").andExpect(status().isNotFound());
        demo.demoLogin("ROOT").andExpect(status().isBadRequest());
        mvc.perform(post("/api/auth/demo-login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void demoLoginNeedsTheCsrfTokenLikeAnyOtherPost() throws Exception {
        mvc.perform(post("/api/auth/demo-login").contentType(MediaType.APPLICATION_JSON).content("{\"role\": \"CUSTOMER\"}"))
                .andExpect(status().isForbidden());
    }
}
