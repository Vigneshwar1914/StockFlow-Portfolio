package com.stockflow.catalogue;

import org.springframework.stereotype.Repository;
import org.springframework.jdbc.core.simple.JdbcClient;

import java.util.UUID;

/** Current physical-stock archive blocker; future operational dependencies must be added here before their modules ship. */
@Repository
class ProductOperationalDependencyStore {
    private final JdbcClient jdbc;

    ProductOperationalDependencyStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    boolean hasOperationalReferences(UUID productId) {
        return jdbc.sql("SELECT EXISTS(SELECT 1 FROM product_warehouse_mappings m JOIN inventory_balances b ON b.mapping_id=m.id WHERE m.product_id=? AND b.physical_quantity<>0)")
                .param(CategoryCatalogueStore.bytes(productId)).query(Boolean.class).single();
    }
}
