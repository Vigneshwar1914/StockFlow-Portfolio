package db.migration;

import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;

/** Adds authoritative stock buckets and the append-only posting foundation after a zero-balance preflight. */
public class V21__inventory_buckets_and_immutable_posting_ledger extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        try (var statement = context.getConnection().createStatement();
             var rows = statement.executeQuery("""
                     SELECT id,mapping_id,on_hand_quantity FROM inventory_balances
                     ORDER BY id
                     """)) {
            preflight(rows);
        }

        try (var statement = context.getConnection().createStatement()) {
            statement.execute("""
                    ALTER TABLE inventory_balances
                        ADD COLUMN sellable_quantity DECIMAL(19,6) NOT NULL DEFAULT 0,
                        ADD COLUMN damaged_quantity DECIMAL(19,6) NOT NULL DEFAULT 0,
                        ADD COLUMN quarantined_quantity DECIMAL(19,6) NOT NULL DEFAULT 0,
                        ADD COLUMN physical_quantity DECIMAL(19,6)
                            GENERATED ALWAYS AS (sellable_quantity + damaged_quantity + quarantined_quantity) STORED,
                        ADD COLUMN next_posting_sequence BIGINT NOT NULL DEFAULT 1,
                        ADD COLUMN valuation_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'UNVALUED',
                        ADD COLUMN carrying_value DECIMAL(19,6) NULL,
                        DROP INDEX ix_inventory_balance_quantity,
                        DROP COLUMN on_hand_quantity,
                        ADD CONSTRAINT ck_inventory_balance_sellable_nonnegative CHECK (sellable_quantity >= 0),
                        ADD CONSTRAINT ck_inventory_balance_damaged_nonnegative CHECK (damaged_quantity >= 0),
                        ADD CONSTRAINT ck_inventory_balance_quarantined_nonnegative CHECK (quarantined_quantity >= 0),
                        ADD CONSTRAINT ck_inventory_balance_posting_sequence CHECK (next_posting_sequence >= 1),
                        ADD CONSTRAINT ck_inventory_balance_valuation CHECK (
                            (valuation_status='UNVALUED' AND carrying_value IS NULL) OR
                            (valuation_status='VALUED' AND carrying_value IS NOT NULL AND carrying_value >= 0)),
                        ADD INDEX ix_inventory_balance_physical_quantity (physical_quantity,mapping_id)
                    """);
            statement.execute("""
                    CREATE TABLE inventory_source_documents (
                        id BINARY(16) NOT NULL,
                        document_type VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
                        document_id BINARY(16) NOT NULL,
                        created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
                        PRIMARY KEY (id),
                        CONSTRAINT uq_inventory_source_document UNIQUE (document_type,document_id),
                        CONSTRAINT ck_inventory_source_document_type CHECK (TRIM(document_type) <> ''),
                        INDEX ix_inventory_source_document_id (document_id,document_type)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
                    """);
            statement.execute("""
                    CREATE TABLE stock_movements (
                        id BINARY(16) NOT NULL,
                        mapping_id BINARY(16) NOT NULL,
                        sequence_number BIGINT NOT NULL,
                        idempotency_key BINARY(16) NOT NULL,
                        movement_type VARCHAR(32) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
                        source_document_id BINARY(16) NOT NULL,
                        actor_employee_id BINARY(16) NOT NULL,
                        authorization_context VARCHAR(160) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
                        occurred_at TIMESTAMP(6) NOT NULL,
                        correlation_id BINARY(16) NOT NULL,
                        reversal_of_movement_id BINARY(16) NULL,
                        sellable_before DECIMAL(19,6) NOT NULL,
                        sellable_delta DECIMAL(19,6) NOT NULL,
                        sellable_after DECIMAL(19,6) NOT NULL,
                        damaged_before DECIMAL(19,6) NOT NULL,
                        damaged_delta DECIMAL(19,6) NOT NULL,
                        damaged_after DECIMAL(19,6) NOT NULL,
                        quarantined_before DECIMAL(19,6) NOT NULL,
                        quarantined_delta DECIMAL(19,6) NOT NULL,
                        quarantined_after DECIMAL(19,6) NOT NULL,
                        valuation_status VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
                        carrying_value_delta DECIMAL(19,6) NULL,
                        reason VARCHAR(1000) NOT NULL,
                        PRIMARY KEY (id),
                        CONSTRAINT uq_stock_movement_sequence UNIQUE (mapping_id,sequence_number),
                        CONSTRAINT uq_stock_movement_idempotency UNIQUE (mapping_id,idempotency_key),
                        CONSTRAINT uq_stock_movement_reversal UNIQUE (reversal_of_movement_id),
                        CONSTRAINT fk_stock_movement_mapping FOREIGN KEY (mapping_id) REFERENCES product_warehouse_mappings(id) ON DELETE RESTRICT,
                        CONSTRAINT fk_stock_movement_source FOREIGN KEY (source_document_id) REFERENCES inventory_source_documents(id) ON DELETE RESTRICT,
                        CONSTRAINT fk_stock_movement_actor FOREIGN KEY (actor_employee_id) REFERENCES employees(id) ON DELETE RESTRICT,
                        CONSTRAINT fk_stock_movement_reversal FOREIGN KEY (reversal_of_movement_id) REFERENCES stock_movements(id) ON DELETE RESTRICT,
                        CONSTRAINT ck_stock_movement_sequence CHECK (sequence_number >= 1),
                        CONSTRAINT ck_stock_movement_type CHECK (TRIM(movement_type) <> ''),
                        CONSTRAINT ck_stock_movement_context CHECK (TRIM(authorization_context) <> ''),
                        CONSTRAINT ck_stock_movement_sellable CHECK (sellable_before >= 0 AND sellable_after >= 0 AND sellable_after = sellable_before + sellable_delta),
                        CONSTRAINT ck_stock_movement_damaged CHECK (damaged_before >= 0 AND damaged_after >= 0 AND damaged_after = damaged_before + damaged_delta),
                        CONSTRAINT ck_stock_movement_quarantined CHECK (quarantined_before >= 0 AND quarantined_after >= 0 AND quarantined_after = quarantined_before + quarantined_delta),
                        CONSTRAINT ck_stock_movement_valuation CHECK (
                            (valuation_status='UNVALUED' AND carrying_value_delta IS NULL) OR
                            (valuation_status='VALUED' AND carrying_value_delta IS NOT NULL)),
                        INDEX ix_stock_movement_source (source_document_id,sequence_number),
                        INDEX ix_stock_movement_actor_time (actor_employee_id,occurred_at,id)
                    ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci
                    """);
        }
    }

    static void preflight(ResultSet rows) throws SQLException {
        StringBuilder details = new StringBuilder();
        int nonzero = 0;
        try (rows) {
            while (rows.next()) {
                BigDecimal quantity = rows.getBigDecimal("on_hand_quantity");
                if (quantity != null && quantity.signum() != 0) {
                    nonzero++;
                    if (nonzero <= 20) {
                        if (!details.isEmpty()) details.append("; ");
                        details.append("balance ID=").append(hex(rows.getBytes("id")))
                                .append(", mapping ID=").append(hex(rows.getBytes("mapping_id")))
                                .append(", on_hand_quantity=").append(quantity.toPlainString());
                    }
                }
            }
        }
        if (nonzero > 0) {
            if (nonzero > 20) details.append("; and ").append(nonzero - 20).append(" more nonzero balance(s)");
            throw new FlywayException("V21 preflight stopped before schema changes: found " + nonzero
                    + " nonzero legacy on-hand balance(s) that cannot be classified into sellable, damaged, or quarantined stock. "
                    + details + ". Reconcile and obtain an approved classification before retrying; no V21 DDL was executed.");
        }
    }

    private static String hex(byte[] value) {
        if (value == null) return "NULL";
        var result = new StringBuilder(value.length * 2);
        for (byte item : value) result.append(String.format("%02X", item));
        return result.toString();
    }
}
