package db.migration;

import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class V21InventoryBalanceMigrationPreflightTest {
    @Test
    void acceptsOnlyZeroLegacyBalancesBeforeAnySchemaChange() throws Exception {
        assertThatCode(() -> V21__inventory_buckets_and_immutable_posting_ledger.preflight(rows("0.000000", "0")))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsNonzeroLegacyBalancesWithoutClassifyingThem() throws Exception {
        assertThatThrownBy(() -> V21__inventory_buckets_and_immutable_posting_ledger.preflight(rows("3.250000", "0")))
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("V21 preflight stopped before schema changes")
                .hasMessageContaining("nonzero legacy on-hand balance")
                .hasMessageContaining("balance ID")
                .hasMessageContaining("mapping ID");
    }

    private static ResultSet rows(String... quantities) throws Exception {
        ResultSet result = mock(ResultSet.class);
        int[] index = {-1};
        when(result.next()).thenAnswer(call -> ++index[0] < quantities.length);
        when(result.getBytes("id")).thenAnswer(call -> bytes(UUID.nameUUIDFromBytes(new byte[]{(byte) (index[0] + 1)})));
        when(result.getBytes("mapping_id")).thenAnswer(call -> bytes(UUID.nameUUIDFromBytes(new byte[]{(byte) (index[0] + 2)})));
        when(result.getBigDecimal("on_hand_quantity")).thenAnswer(call -> new BigDecimal(quantities[index[0]]));
        return result;
    }

    private static byte[] bytes(UUID id) {
        return java.nio.ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }
}
