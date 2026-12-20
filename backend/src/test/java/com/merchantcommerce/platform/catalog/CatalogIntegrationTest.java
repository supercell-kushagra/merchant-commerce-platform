package com.merchantcommerce.platform.catalog;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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
import org.springframework.test.web.servlet.MockMvc;

/** Merchant product management and what customers can see, through the real HTTP layer and database. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CatalogIntegrationTest {

    @Autowired
    MockMvc mvc;

    TestApi api;

    @BeforeEach
    void setUp() {
        api = new TestApi(mvc);
    }

    @Test
    void productsOfAPendingMerchantStayHiddenUntilTheAdminActivatesIt() throws Exception {
        MerchantAccount merchant = api.pendingMerchant();
        String name = TestApi.unique("Running Shoes");
        String productId = api.product(merchant.session(), name, 499_900);

        api.browse(name).andExpect(jsonPath("$.totalItems").value(0));
        mvc.perform(get("/api/catalog/products/{id}", productId)).andExpect(status().isNotFound());

        api.adminAction(merchant.merchantId(), "activate").andExpect(status().isOk());

        api.browse(name)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].id").value(productId))
                .andExpect(jsonPath("$.items[0].pricePaise").value(499_900))
                .andExpect(jsonPath("$.items[0].available").value(0))
                .andExpect(jsonPath("$.items[0].merchantName").isNotEmpty());
        mvc.perform(get("/api/catalog/products/{id}", productId)).andExpect(status().isOk());
    }

    @Test
    void stockAdjustmentsChangeAvailabilityButNeverGoNegative() throws Exception {
        MerchantAccount merchant = api.activeMerchant();
        String name = TestApi.unique("Dumbbell");
        String productId = api.product(merchant.session(), name, 150_000);

        api.adjustStock(merchant.session(), productId, 10)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.onHand").value(10))
                .andExpect(jsonPath("$.available").value(10));
        api.adjustStock(merchant.session(), productId, -11).andExpect(status().isConflict());
        api.adjustStock(merchant.session(), productId, -4).andExpect(jsonPath("$.available").value(6));

        api.browse(name).andExpect(jsonPath("$.items[0].available").value(6));
        mvc.perform(get("/api/merchant/products").cookie(merchant.session()))
                .andExpect(jsonPath("$[0].onHand").value(6))
                .andExpect(jsonPath("$[0].reserved").value(0));
    }

    @Test
    void aMerchantCannotSeeOrChangeAnotherMerchantsProducts() throws Exception {
        MerchantAccount owner = api.activeMerchant();
        MerchantAccount other = api.activeMerchant();
        String productId = api.product(owner.session(), TestApi.unique("Football"), 89_900);

        api.updateProduct(other.session(), productId, "Hijacked", 1, true).andExpect(status().isNotFound());
        api.adjustStock(other.session(), productId, 100).andExpect(status().isNotFound());
        mvc.perform(get("/api/merchant/products").cookie(other.session()))
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void unlistedProductsAndSuspendedMerchantsAreHiddenFromCustomers() throws Exception {
        MerchantAccount merchant = api.activeMerchant();
        String name = TestApi.unique("Cycling Jersey");
        String productId = api.product(merchant.session(), name, 249_900);
        api.browse(name).andExpect(jsonPath("$.totalItems").value(1));

        api.updateProduct(merchant.session(), productId, name, 249_900, false).andExpect(status().isOk());
        api.browse(name).andExpect(jsonPath("$.totalItems").value(0));

        api.updateProduct(merchant.session(), productId, name, 229_900, true)
                .andExpect(jsonPath("$.pricePaise").value(229_900));
        api.browse(name).andExpect(jsonPath("$.items[0].pricePaise").value(229_900));

        api.adminAction(merchant.merchantId(), "suspend").andExpect(status().isOk());
        api.browse(name).andExpect(jsonPath("$.totalItems").value(0));
        mvc.perform(get("/api/catalog/products/{id}", productId)).andExpect(status().isNotFound());
    }

    @Test
    void searchTreatsPercentAndUnderscoreLiterally() throws Exception {
        MerchantAccount merchant = api.activeMerchant();
        String tag = TestApi.unique("tag");
        api.product(merchant.session(), tag + " 100% cotton", 59_900);
        api.product(merchant.session(), tag + " 1000 cotton", 59_900);

        api.browse(tag + " 100%")
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].name").value(tag + " 100% cotton"));
        api.browse(tag).andExpect(jsonPath("$.totalItems").value(2));
    }

    @Test
    void invalidInputIsRejected() throws Exception {
        MerchantAccount merchant = api.activeMerchant();
        api.createProduct(merchant.session(), "Free item", 0, true).andExpect(status().isBadRequest());
        api.createProduct(merchant.session(), "", 100, true).andExpect(status().isBadRequest());
        api.createProduct(merchant.session(), "Too expensive", MerchantProductController.MAX_PRICE_PAISE + 1, true)
                .andExpect(status().isBadRequest());

        String productId = api.product(merchant.session(), TestApi.unique("Protein"), 199_900);
        api.adjustStock(merchant.session(), productId, 0).andExpect(status().isBadRequest());

        mvc.perform(get("/api/catalog/products").param("size", "51")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/catalog/products").param("page", "-1")).andExpect(status().isBadRequest());
    }

    @Test
    void onlyMerchantsCanCreateProducts() throws Exception {
        api.createProduct(api.customer(), "Not allowed", 100, true).andExpect(status().isForbidden());
        mvc.perform(post("/api/merchant/products").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
    }
}
