package com.stockflow.catalogue;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
class ProductCatalogueStore {
    private final JdbcClient jdbc;

    ProductCatalogueStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    boolean hasConversionDefinitions(UUID productId) {
        return jdbc.sql("SELECT COUNT(*) FROM product_unit_conversions WHERE product_id=:id")
                .param("id", CategoryCatalogueStore.bytes(productId)).query(Long.class).single() > 0;
    }

    ProductCatalogueService.ProductPage list(ProductCatalogueService.ProductFilter filter) {
        StringBuilder where = new StringBuilder(" FROM products WHERE 1=1");
        Map<String, Object> parameters = new LinkedHashMap<>();
        if (filter.status() != null) {
            where.append(" AND lifecycle_status = :status");
            parameters.put("status", filter.status().name());
        }
        if (filter.categoryId() != null) {
            where.append(" AND category_id = :categoryId");
            parameters.put("categoryId", CategoryCatalogueStore.bytes(filter.categoryId()));
        }
        if (filter.baseUnitCode() != null) {
            where.append(" AND base_unit_code = :baseUnitCode");
            parameters.put("baseUnitCode", ProductCatalogueService.canonicalUnit(filter.baseUnitCode()));
        }
        if (filter.search() != null && !filter.search().isBlank()) {
            where.append(" AND (LOWER(sku) LIKE :search ESCAPE '!' OR LOWER(product_name) LIKE :search ESCAPE '!'");
            where.append(" OR LOWER(brand) LIKE :search ESCAPE '!' OR LOWER(manufacturer) LIKE :search ESCAPE '!'");
            where.append(" OR LOWER(model_number) LIKE :search ESCAPE '!')");
            parameters.put("search", "%" + filter.search().strip().toLowerCase(java.util.Locale.ROOT)
                    .replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
        long total = jdbc.sql("SELECT COUNT(*)" + where).params(parameters).query(Long.class).single();
        parameters.put("limit", filter.size());
        parameters.put("offset", (long) filter.page() * filter.size());
        List<ProductCatalogueService.ProductResponse> items = jdbc.sql("""
                        SELECT id, sku, product_name, category_id, base_unit_code, description, brand,
                               manufacturer, model_number, lifecycle_status, created_at, updated_at, version
                        """ + where + " ORDER BY product_name, sku, id LIMIT :limit OFFSET :offset")
                .params(parameters).query(ProductCatalogueStore::response).list();
        return new ProductCatalogueService.ProductPage(items, filter.page(), filter.size(), total);
    }

    private static ProductCatalogueService.ProductResponse response(ResultSet rs, int row) throws SQLException {
        return new ProductCatalogueService.ProductResponse(CategoryCatalogueStore.uuid(rs.getBytes("id")),
                rs.getString("sku"), rs.getString("product_name"), CategoryCatalogueStore.uuid(rs.getBytes("category_id")),
                rs.getString("base_unit_code"), rs.getString("description"), rs.getString("brand"),
                rs.getString("manufacturer"), rs.getString("model_number"), ProductStatus.valueOf(rs.getString("lifecycle_status")),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(), rs.getLong("version"));
    }
}
