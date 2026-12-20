package com.merchantcommerce.platform.support;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import com.jayway.jsonpath.JsonPath;

import jakarta.servlet.http.Cookie;

import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Small helper so integration tests read like user journeys: "a merchant applies", "the admin
 * activates it", "a customer browses". Every call goes through the real HTTP layer, security
 * filters, controllers and database.
 */
public final class TestApi {

    public static final String ADMIN_EMAIL = "admin@test.local";
    public static final String ADMIN_PASSWORD = "test-admin-password";
    public static final String PASSWORD = "correct-horse-battery";

    private final MockMvc mvc;

    public TestApi(MockMvc mvc) {
        this.mvc = mvc;
    }

    public record MerchantAccount(String email, String merchantId, Cookie session) {
    }

    public static String uniqueEmail(String prefix) {
        return prefix + "-" + UUID.randomUUID() + "@example.com";
    }

    public static String unique(String text) {
        return text + " " + UUID.randomUUID();
    }

    public Cookie login(String email, String password) throws Exception {
        return mvc.perform(post("/api/auth/login").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "%s"}
                                """.formatted(email, password)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getCookie("SESSION");
    }

    public Cookie admin() throws Exception {
        return login(ADMIN_EMAIL, ADMIN_PASSWORD);
    }

    public Cookie customer() throws Exception {
        String email = uniqueEmail("customer");
        mvc.perform(post("/api/auth/register").with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email": "%s", "password": "%s", "displayName": "Test Customer"}
                                """.formatted(email, PASSWORD)))
                .andExpect(status().isCreated());
        return login(email, PASSWORD);
    }

    public ResultActions applyAsMerchant(String email, String storeName) throws Exception {
        return mvc.perform(post("/api/merchant-applications").with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "%s", "password": "%s", "displayName": "Owner", "storeName": "%s"}
                        """.formatted(email, PASSWORD, storeName)));
    }

    /** Applies, then logs in. The store is still PENDING. */
    public MerchantAccount pendingMerchant() throws Exception {
        String email = uniqueEmail("merchant");
        String body = applyAsMerchant(email, unique("Store"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return new MerchantAccount(email, JsonPath.read(body, "$.id"), login(email, PASSWORD));
    }

    public MerchantAccount activeMerchant() throws Exception {
        MerchantAccount merchant = pendingMerchant();
        adminAction(merchant.merchantId(), "activate").andExpect(status().isOk());
        return merchant;
    }

    public ResultActions adminAction(String merchantId, String action) throws Exception {
        return mvc.perform(post("/api/admin/merchants/{id}/{action}", merchantId, action).with(csrf()).cookie(admin()));
    }

    public ResultActions createProduct(Cookie session, String name, long pricePaise, boolean listed) throws Exception {
        return mvc.perform(post("/api/merchant/products").with(csrf()).cookie(session)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name": "%s", "description": "A test product", "pricePaise": %d, "listed": %b}
                        """.formatted(name, pricePaise, listed)));
    }

    /** Creates a product and returns its ID. */
    public String product(Cookie session, String name, long pricePaise) throws Exception {
        String body = createProduct(session, name, pricePaise, true)
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    public ResultActions updateProduct(Cookie session, String productId, String name, long pricePaise, boolean listed) throws Exception {
        return mvc.perform(put("/api/merchant/products/{id}", productId).with(csrf()).cookie(session)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"name": "%s", "description": "Updated", "pricePaise": %d, "listed": %b}
                        """.formatted(name, pricePaise, listed)));
    }

    public ResultActions adjustStock(Cookie session, String productId, int delta) throws Exception {
        return mvc.perform(post("/api/merchant/products/{id}/stock-adjustments", productId).with(csrf()).cookie(session)
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"delta": %d, "reason": "test adjustment"}
                        """.formatted(delta)));
    }

    public ResultActions setCartQuantity(Cookie customer, String productId, int quantity) throws Exception {
        return mvc.perform(put("/api/cart/items/{id}", productId).with(csrf()).cookie(customer)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"quantity\": %d}".formatted(quantity)));
    }

    /** A checkout line: product, quantity and the price the customer saw. */
    public record Line(String productId, int quantity, long unitPricePaise) {
    }

    public ResultActions checkout(Cookie customer, String idempotencyKey, Line... lines) throws Exception {
        String body = java.util.Arrays.stream(lines)
                .map(l -> "{\"productId\": \"%s\", \"quantity\": %d, \"unitPricePaise\": %d}"
                        .formatted(l.productId(), l.quantity(), l.unitPricePaise()))
                .collect(java.util.stream.Collectors.joining(",", "{\"lines\": [", "]}"));
        var request = post("/api/checkouts").with(csrf()).cookie(customer)
                .contentType(MediaType.APPLICATION_JSON).content(body);
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        return mvc.perform(request);
    }

    public static String newKey() {
        return UUID.randomUUID().toString();
    }

    /** A listed product of an ACTIVE merchant with this much stock. */
    public String stockedProduct(MerchantAccount merchant, long pricePaise, int stock) throws Exception {
        String productId = product(merchant.session(), unique("Product"), pricePaise);
        if (stock > 0) {
            adjustStock(merchant.session(), productId, stock).andExpect(status().isOk());
        }
        return productId;
    }

    /** Anonymous browse, filtered by a unique name so results don't depend on other tests' data. */
    public ResultActions browse(String query) throws Exception {
        return mvc.perform(get("/api/catalog/products").param("q", query));
    }
}
