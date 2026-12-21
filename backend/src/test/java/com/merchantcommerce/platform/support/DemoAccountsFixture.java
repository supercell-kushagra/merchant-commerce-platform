package com.merchantcommerce.platform.support;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;

import jakarta.servlet.http.Cookie;

import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The demo accounts named in the test application.properties. Several test classes share one
 * database, so each call creates them only if they do not exist yet.
 */
public final class DemoAccountsFixture {

    public static final String CUSTOMER_EMAIL = "demo-customer@test.local";
    public static final String MERCHANT_EMAIL = "demo-merchant@test.local";

    private final MockMvc mvc;
    private final TestApi api;

    public DemoAccountsFixture(MockMvc mvc) {
        this.mvc = mvc;
        this.api = new TestApi(mvc);
    }

    public void ensureExist() throws Exception {
        int customer = mvc.perform(post("/api/auth/register").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "%s", "displayName": "Demo Customer"}
                                """.formatted(CUSTOMER_EMAIL, TestApi.PASSWORD)))
                .andReturn().getResponse().getStatus();
        if (customer != 201 && customer != 409) {
            throw new IllegalStateException("Could not create the demo customer: " + customer);
        }
        int merchant = api.applyAsMerchant(MERCHANT_EMAIL, "Demo Store").andReturn().getResponse().getStatus();
        if (merchant == 201) {
            String store = mvc.perform(get("/api/merchant/store").cookie(demoLogin("MERCHANT").andReturn()
                            .getResponse().getCookie("SESSION")))
                    .andReturn().getResponse().getContentAsString();
            api.adminAction(JsonPath.read(store, "$.id"), "activate").andExpect(status().isOk());
        } else if (merchant != 409) {
            throw new IllegalStateException("Could not create the demo merchant: " + merchant);
        }
    }

    public ResultActions demoLogin(String role) throws Exception {
        return mvc.perform(post("/api/auth/demo-login").with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\": \"" + role + "\"}"));
    }

    public Cookie session(String role) throws Exception {
        return demoLogin(role).andExpect(status().isOk()).andReturn().getResponse().getCookie("SESSION");
    }
}
