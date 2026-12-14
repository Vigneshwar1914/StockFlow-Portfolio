package db.migration;

import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.sql.ResultSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class V16MigrationPreflightTest {
    @Test
    void acceptsValidGtinsAndValidTaxConfigurations() throws Exception {
        ResultSet rows = rows(new String[][] {
                { "4006381333931", "GTIN", "TAXABLE", "18.0000", "0123" },
                { "00001-A", "INTERNAL", "UNCONFIGURED", null, null }
        });
        assertThatCode(() -> V16__canonical_gtin_and_gst_rate_bounds.preflight(rows)).doesNotThrowAnyException();
    }

    @Test
    void reportsEquivalentGtinOwnershipAndInvalidGstBeforeSchemaChanges() throws Exception {
        ResultSet rows = rows(new String[][] {
                { "4006381333931", "GTIN", "TAXABLE", "18.0000", null },
                { "04006381333931", "GTIN", "TAXABLE", "100.0001", null }
        });
        assertThatThrownBy(() -> V16__canonical_gtin_and_gst_rate_bounds.preflight(rows))
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("equivalent GTIN 04006381333931")
                .hasMessageContaining("invalid GST treatment/rate configuration");
    }

    @Test
    void reportsInvalidGtinBeforeCanonicalization() throws Exception {
        ResultSet rows = rows(new String[][] {
                { "4006381333932", "GTIN", "UNCONFIGURED", null, null }
        });
        assertThatThrownBy(() -> V16__canonical_gtin_and_gst_rate_bounds.preflight(rows))
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("invalid GTIN format/check digit");
    }

    private static ResultSet rows(String[][] values) throws Exception {
        ResultSet result = mock(ResultSet.class);
        int[] index = { -1 };
        when(result.next()).thenAnswer(call -> ++index[0] < values.length);
        when(result.getBytes("id")).thenAnswer(call -> bytes(UUID.nameUUIDFromBytes(new byte[] { (byte) (index[0] + 1) })));
        when(result.getString("primary_barcode")).thenAnswer(call -> values[index[0]][0]);
        when(result.getString("primary_barcode_type")).thenAnswer(call -> values[index[0]][1]);
        when(result.getString("tax_treatment")).thenAnswer(call -> values[index[0]][2]);
        when(result.getBigDecimal("gst_rate")).thenAnswer(call -> values[index[0]][3] == null ? null : new java.math.BigDecimal(values[index[0]][3]));
        when(result.getString("hsn_code")).thenAnswer(call -> values[index[0]][4]);
        return result;
    }

    private static byte[] bytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }
}
