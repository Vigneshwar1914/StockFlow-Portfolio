package com.stockflow.catalogue;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class CategoryHierarchyStore {
    private final JdbcClient jdbc;

    CategoryHierarchyStore(JdbcClient jdbc) { this.jdbc = jdbc; }

    /** Serializes hierarchy writes, then locks existing category rows in deterministic binary UUID order. */
    void lockForMutation() {
        jdbc.sql("SELECT guard_id FROM category_hierarchy_guard WHERE guard_id = 1 FOR UPDATE")
                .query(Integer.class).single();
        jdbc.sql("SELECT id FROM categories ORDER BY id FOR UPDATE").query(byte[].class).list();
    }
}
