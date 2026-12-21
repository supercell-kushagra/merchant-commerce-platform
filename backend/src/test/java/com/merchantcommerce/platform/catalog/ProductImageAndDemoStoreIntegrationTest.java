package com.merchantcommerce.platform.catalog;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import com.jayway.jsonpath.JsonPath;
import com.merchantcommerce.platform.TestcontainersConfiguration;
import com.merchantcommerce.platform.catalog.ProductService.ProductDraft;
import com.merchantcommerce.platform.identity.api.AuthenticatedUser;
import com.merchantcommerce.platform.identity.api.Role;
import com.merchantcommerce.platform.support.DemoAccountsFixture;
import com.merchantcommerce.platform.support.TestApi;
import com.merchantcommerce.platform.support.TestApi.MerchantAccount;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** Product photos come only from the marketplace's library; the shared demo store can't change what visitors read. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ProductImageAndDemoStoreIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    ProductService products;

    TestApi api;

    @BeforeEach
    void setUp() {
        api = new TestApi(mvc);
    }

    private static String body(String name, String description, long pricePaise, boolean listed, String imageKey) {
        return """
                {"name": "%s", "description": "%s", "pricePaise": %d, "listed": %b, "imageKey": %s}
                """.formatted(name, description, pricePaise, listed, imageKey == null ? "null" : "\"" + imageKey + "\"");
    }

    private ResultActions create(Cookie session, String json) throws Exception {
        return mvc.perform(post("/api/merchant/products").with(csrf()).cookie(session)
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions update(Cookie session, String productId, String json) throws Exception {
        return mvc.perform(put("/api/merchant/products/{id}", productId).with(csrf()).cookie(session)
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void theLibraryIsPublicAndCustomersSeeTheChosenPhoto() throws Exception {
        mvc.perform(get("/api/catalog/products/images"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(ProductImages.KEYS.size()))
                .andExpect(jsonPath("$[0]").value(ProductImages.KEYS.getFirst()));

        MerchantAccount merchant = api.activeMerchant();
        String name = TestApi.unique("Mug");
        String id = JsonPath.read(create(merchant.session(), body(name, "Stoneware", 59_900, true, "stoneware-mug"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.imageKey").value("stoneware-mug"))
                .andReturn().getResponse().getContentAsString(), "$.id");

        api.browse(name).andExpect(jsonPath("$.items[0].imageKey").value("stoneware-mug"));

        update(merchant.session(), id, body(name, "Stoneware", 59_900, true, null))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.imageKey").doesNotExist());
        api.browse(name).andExpect(jsonPath("$.items[0].imageKey").doesNotExist());
    }

    @Test
    void anythingOutsideTheLibraryIsRejected() throws Exception {
        MerchantAccount merchant = api.activeMerchant();
        create(merchant.session(), body("Mug", "x", 100, true, "https://tracker.example/pixel.gif"))
                .andExpect(status().isBadRequest());
        create(merchant.session(), body("Mug", "x", 100, true, "../index"))
                .andExpect(status().isBadRequest());
        create(merchant.session(), body("Mug", "x", 100, true, "no-such-photo"))
                .andExpect(status().isBadRequest());

        String id = api.product(merchant.session(), TestApi.unique("Mug"), 100);
        update(merchant.session(), id, body("Mug", "x", 100, true, "no-such-photo")).andExpect(status().isBadRequest());
    }

    @Test
    void theDemoStoreCanChangePriceAndListingButNotWhatVisitorsRead() throws Exception {
        DemoAccountsFixture demo = new DemoAccountsFixture(mvc);
        demo.ensureExist();
        Cookie session = demo.session("MERCHANT");
        UUID userId = UUID.fromString(JsonPath.read(mvc.perform(get("/api/auth/me").cookie(session))
                .andReturn().getResponse().getContentAsString(), "$.id"));

        // The demo store's products are set up by the operator before the account becomes the demo account
        // (DEPLOYMENT.md); here, the same store acting under a non-demo identity.
        String name = TestApi.unique("Teapot");
        AuthenticatedUser operator = new AuthenticatedUser(userId, "operator@example.com", "Operator", Role.MERCHANT);
        String id = products.create(operator, new ProductDraft(name, "Sage glaze", 149_900, true, "sage-teapot"))
                .product().getId().toString();

        create(session, body("Anything", "x", 100, true, null)).andExpect(status().isForbidden());
        update(session, id, body("Something rude", "Sage glaze", 149_900, true, "sage-teapot"))
                .andExpect(status().isForbidden());
        update(session, id, body(name, "Something rude", 149_900, true, "sage-teapot"))
                .andExpect(status().isForbidden());
        update(session, id, body(name, "Sage glaze", 149_900, true, "ring-vase"))
                .andExpect(status().isForbidden());
        api.browse(name).andExpect(jsonPath("$.items[0].name").value(name));

        update(session, id, body(name, "Sage glaze", 129_900, false, "sage-teapot"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pricePaise").value(129_900))
                .andExpect(jsonPath("$.listed").value(false));
        api.adjustStock(session, id, 5).andExpect(status().isOk());
    }
}
