package com.stockflow.catalogue;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/** Locks dependent products by binary ID after the hierarchy mutex and all category rows are locked. */
@Repository
class ProductCategoryDependencyStore {
    private final JdbcClient jdbc;

    ProductCategoryDependencyStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    List<byte[]> lockActiveProductsReferencing(List<UUID> categoryIds) {
        return lockProducts(categoryIds, "lifecycle_status = 'ACTIVE'");
    }

    List<byte[]> lockNonArchivedProductsReferencing(UUID categoryId) {
        return lockProducts(List.of(categoryId), "lifecycle_status <> 'ARCHIVED'");
    }

    private List<byte[]> lockProducts(List<UUID> categoryIds, String statusPredicate) {
        if (categoryIds.isEmpty()) return List.of();
        String placeholders = String.join(",", java.util.Collections.nCopies(categoryIds.size(), "?"));
        var query = jdbc.sql("SELECT id FROM products WHERE category_id IN (" + placeholders + ") AND "
                + statusPredicate + " ORDER BY id FOR UPDATE");
        return query.params(categoryIds.stream().map(CategoryCatalogueStore::bytes).toList()).query(byte[].class).list();
    }
}
