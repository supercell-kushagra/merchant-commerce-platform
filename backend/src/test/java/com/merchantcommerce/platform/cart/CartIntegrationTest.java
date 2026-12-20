package com.merchantcommerce.platform.cart;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.merchantcommerce.platform.TestcontainersConfiguration;
import com.merchantcommerce.platform.support.TestApi;
import com.merchantcommerce.platform.support.TestApi.MerchantAccount;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CartIntegrationTest {

    @Autowired
    MockMvc mvc;

    TestApi api;

    @BeforeEach
    void setUp() {
        api = new TestApi(mvc);
    }

    @Test
    void cartGroupsItemsByMerchantWithFreshPricesAndTotals() throws Exception {
        MerchantAccount a = api.activeMerchant();
        MerchantAccount b = api.activeMerchant();
        String shoes = api.stockedProduct(a, 400_000, 5);
        String socks = api.stockedProduct(a, 50_000, 5);
        String bottle = api.stockedProduct(b, 75_000, 5);
        Cookie customer = api.customer();

        api.setCartQuantity(customer, shoes, 1).andExpect(status().isOk());
        api.setCartQuantity(customer, socks, 2).andExpect(status().isOk());
        api.setCartQuantity(customer, bottle, 1)
                .andExpect(jsonPath("$.groups.length()").value(2))
                .andExpect(jsonPath("$.totalPaise").value(400_000 + 2 * 50_000 + 75_000));

        // Prices in the cart are read fresh: a price change shows up immediately.
        api.updateProduct(a.session(), shoes, "Shoes", 350_000, true).andExpect(status().isOk());
        mvc.perform(get("/api/cart").cookie(customer))
                .andExpect(jsonPath("$.totalPaise").value(350_000 + 2 * 50_000 + 75_000));

        mvc.perform(delete("/api/cart/items/{id}", socks).with(csrf()).cookie(customer))
                .andExpect(jsonPath("$.totalPaise").value(350_000 + 75_000));
    }

    @Test
    void onlyPurchasableProductsCanBeAddedAndQuantitiesAreLimited() throws Exception {
        MerchantAccount pending = api.pendingMerchant();
        String hidden = api.product(pending.session(), TestApi.unique("Hidden"), 10_000);
        MerchantAccount active = api.activeMerchant();
        String visible = api.stockedProduct(active, 10_000, 5);
        Cookie customer = api.customer();

        api.setCartQuantity(customer, hidden, 1).andExpect(status().isNotFound());
        api.setCartQuantity(customer, visible, 0).andExpect(status().isBadRequest());
        api.setCartQuantity(customer, visible, 11).andExpect(status().isBadRequest());
    }

    @Test
    void cartIsCustomerOnly() throws Exception {
        MerchantAccount merchant = api.activeMerchant();
        mvc.perform(get("/api/cart").cookie(merchant.session())).andExpect(status().isForbidden());
        mvc.perform(get("/api/cart")).andExpect(status().isUnauthorized());
    }
}
