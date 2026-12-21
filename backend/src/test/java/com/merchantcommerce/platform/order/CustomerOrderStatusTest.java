package com.merchantcommerce.platform.order;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** PRD section 8 / AC20, one row per mapping case, plus open question 7 as decided on 2026-12-21. */
class CustomerOrderStatusTest {

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', textBlock = """
            PENDING_DECISION                      | PROCESSING
            ACCEPTED SHIPPED                      | PROCESSING
            REJECTED ACCEPTED                     | PROCESSING
            DELIVERED SHIPPED                     | PARTIALLY_FULFILLED
            DELIVERED REJECTED                    | PARTIALLY_COMPLETED
            DELIVERED CANCELLED REJECTED          | PARTIALLY_COMPLETED
            REJECTED CANCELLED                    | CANCELLED
            DELIVERED DELIVERED                   | COMPLETED
            DELIVERED REJECTED SHIPPED            | PARTIALLY_FULFILLED
            """)
    void mapsMerchantOrderStatusesToTheCustomerOrderStatus(String merchantOrders, String expected) {
        assertThat(CustomerOrderStatus.of(List.of(merchantOrders.split(" ")))).isEqualTo(expected);
    }
}
