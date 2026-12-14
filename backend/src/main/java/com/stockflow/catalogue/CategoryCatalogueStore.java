package com.stockflow.catalogue;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Repository
class CategoryCatalogueStore {
    private final JdbcClient jdbc;

    CategoryCatalogueStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    CategoryCatalogueService.CategoryPage list(CategoryCatalogueService.CategoryFilter filter) {
        StringBuilder where = new StringBuilder(" FROM categories WHERE 1=1");
        Map<String, Object> parameters = new LinkedHashMap<>();
        if (filter.status() != null) {
            where.append(" AND lifecycle_status = :status");
            parameters.put("status", filter.status().name());
        }
        if (filter.parentId() != null) {
            where.append(" AND parent_id = :parentId");
            parameters.put("parentId", bytes(filter.parentId()));
        }
        if (filter.search() != null && !filter.search().isBlank()) {
            where.append(" AND (LOWER(category_code) LIKE :search ESCAPE '!' OR LOWER(name) LIKE :search ESCAPE '!')");
            parameters.put("search", "%" + filter.search().strip().toLowerCase(java.util.Locale.ROOT)
                    .replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
        long total = jdbc.sql("SELECT COUNT(*)" + where).params(parameters).query(Long.class).single();
        parameters.put("limit", filter.size());
        parameters.put("offset", (long) filter.page() * filter.size());
        List<CategoryCatalogueService.CategoryResponse> items = jdbc.sql("""
                        SELECT id, category_code, name, description, parent_id, lifecycle_status,
                               created_at, updated_at, version
                        """ + where + " ORDER BY normalized_name, id LIMIT :limit OFFSET :offset")
                .params(parameters).query(CategoryCatalogueStore::response).list();
        return new CategoryCatalogueService.CategoryPage(items, filter.page(), filter.size(), total);
    }

    private static CategoryCatalogueService.CategoryResponse response(ResultSet rs, int row) throws SQLException {
        var description = rs.getString("description");
        return new CategoryCatalogueService.CategoryResponse(uuid(rs.getBytes("id")), rs.getString("category_code"),
                rs.getString("name"), Category.normalizedName(rs.getString("name")), description,
                uuid(rs.getBytes("parent_id")), CategoryStatus.valueOf(rs.getString("lifecycle_status")),
                rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant(), rs.getLong("version"));
    }

    static byte[] bytes(UUID id) {
        return id == null ? null : java.nio.ByteBuffer.allocate(16).putLong(id.getMostSignificantBits())
                .putLong(id.getLeastSignificantBits()).array();
    }

    static UUID uuid(byte[] bytes) {
        if (bytes == null) return null;
        var buffer = java.nio.ByteBuffer.wrap(bytes);
        return new UUID(buffer.getLong(), buffer.getLong());
    }
}
