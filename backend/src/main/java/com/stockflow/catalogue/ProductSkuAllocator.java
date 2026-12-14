package com.stockflow.catalogue;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.math.BigInteger;

/** Allocates monotonically from a single transactional database row. Values are never derived from product rows. */
@Repository
class ProductSkuAllocator {
    private final JdbcClient jdbc;

    ProductSkuAllocator(JdbcClient jdbc) { this.jdbc = jdbc; }

    String nextCandidate() {
        int updated = jdbc.sql("UPDATE product_sku_allocation SET next_value = next_value + 1 "
                        + "WHERE allocation_id = 1 AND next_value < 999999999999999999999999999999")
                .update();
        if (updated != 1) throw new IllegalStateException("Automatic SKU sequence is unavailable or exhausted.");
        String raw = jdbc.sql("SELECT CAST(next_value AS CHAR) FROM product_sku_allocation WHERE allocation_id = 1")
                .query(String.class).single();
        String number = new BigInteger(raw).toString();
        return "SF-" + "0".repeat(Math.max(0, 6 - number.length())) + number;
    }
}
