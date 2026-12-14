package com.stockflow.demo;

import com.stockflow.employee.PasswordCredentialService;
import com.stockflow.employee.PasswordHashingService;
import com.stockflow.auth.AuthenticationSessionService;
import com.stockflow.auth.SessionRevocationReason;
import com.stockflow.platform.database.TestDatabaseGuard;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Runs the actual PowerShell provisioner against the explicitly guarded verify database and an HTTP server. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"server.ssl.enabled=false", "server.address=127.0.0.1"})
@ActiveProfiles("test")
@ContextConfiguration(initializers = TestDatabaseGuard.class)
class ConsolidatedProvisionerE2EIT {
    private static final KeyFiles KEYS = KeyFiles.create();
    private static final String ISSUER = "https://stockflow.test";
    private static final String AUDIENCE = "stockflow-provisioner-e2e";
    private static final Map<String, String> EMPLOYEES = Map.of(
            "DEMO-EMP-ADMIN", "operations.admin@demo.example.invalid",
            "DEMO-EMP-INV", "inventory.manager@demo.example.invalid",
            "DEMO-EMP-PROC", "procurement.manager@demo.example.invalid",
            "DEMO-EMP-WH-HYD", "warehouse.hyderabad@demo.example.invalid",
            "DEMO-EMP-SALES", "sales.manager@demo.example.invalid",
            "DEMO-EMP-AUDIT", "auditor@demo.example.invalid");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry properties) {
        properties.add("stockflow.auth.jwt.enabled", () -> "true");
        properties.add("stockflow.auth.jwt.private-key-location", () -> KEYS.privateKey().toUri().toString());
        properties.add("stockflow.auth.jwt.public-key-location", () -> KEYS.publicKey().toUri().toString());
        properties.add("stockflow.auth.jwt.key-id", () -> "stockflow-provisioner-e2e-key");
        properties.add("stockflow.auth.jwt.issuer", () -> ISSUER);
        properties.add("stockflow.auth.jwt.audience", () -> AUDIENCE);
        properties.add("stockflow.auth.allowed-origins", () -> "http://127.0.0.1");
    }

    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordCredentialService credentials;
    @Autowired PasswordHashingService passwordHashing;
    @Autowired AuthenticationSessionService authenticationSessions;

    @AfterAll
    static void removeTemporaryJwtKeys() throws Exception {
        KEYS.delete();
    }

    @Test
    @EnabledIfSystemProperty(named = "stockflow.demo.provisioner.e2e", matches = "true")
    void consolidatedScriptCompletesAndSafelyRerunsAgainstGuardedVerificationRuntime() throws Exception {
        assertConnectedVerifyIdentity();
        Map<String, String> passwords = createSyntheticVerificationEmployees();
        UUID adminId = employeeId("DEMO-EMP-ADMIN");
        Path proof = Files.createTempFile("stockflow-verify-identity-", ".json");
        try {
            Files.writeString(proof, tools.jackson.databind.json.JsonMapper.builder().build().createObjectNode()
                    .put("host", "127.0.0.1").put("port", 3306).put("database", "stockflow_verify")
                    .put("username", "stockflow_verify_runtime").put("schemaVersion", 26)
                    .put("superAdminId", adminId.toString()).toString(), StandardCharsets.UTF_8);

            String api = "http://127.0.0.1:" + port;
            String firstOutput = runProvisioner(api, proof, passwords);
            assertThat(firstOutput).contains("Provisioned and verified catalogue, warehouses, synthetic roles",
                    "all eight reports", "Report row counts:");
            assertDemoRecordCounts();
            assertWorkflowLifecycle();

            String secondOutput = runProvisioner(api, proof, passwords);
            assertThat(secondOutput).contains("Provisioned and verified catalogue, warehouses, synthetic roles",
                    "all eight reports", "Report row counts:");
            assertDemoRecordCounts();
            assertWorkflowLifecycle();
        } finally {
            Files.deleteIfExists(proof);
        }
    }

    private void assertConnectedVerifyIdentity() {
        Map<String, Object> identity = jdbc.queryForMap("SELECT DATABASE() AS db_name, @@port AS port_num, "
                + "SUBSTRING_INDEX(CURRENT_USER(), '@', 1) AS db_user");
        assertThat(identity.get("db_name")).isEqualTo("stockflow_verify");
        assertThat(((Number) identity.get("port_num")).intValue()).isEqualTo(3306);
        assertThat(identity.get("db_user")).isEqualTo("stockflow_verify_runtime");
        assertThat(jdbc.queryForObject("SELECT version FROM flyway_schema_history "
                + "WHERE success=1 ORDER BY installed_rank DESC LIMIT 1", String.class)).isEqualTo("26");
    }

    private Map<String, String> createSyntheticVerificationEmployees() {
        Map<String, String> passwords = new LinkedHashMap<>();
        for (var entry : EMPLOYEES.entrySet()) {
            String password = "Sf-Verify-" + randomHex(20) + "!";
            String firstName = switch (entry.getKey()) {
                case "DEMO-EMP-ADMIN" -> "Leela";
                case "DEMO-EMP-INV" -> "Aarav";
                case "DEMO-EMP-PROC" -> "Mira";
                case "DEMO-EMP-WH-HYD" -> "Dev";
                case "DEMO-EMP-SALES" -> "Isha";
                default -> "Neel";
            };
            String lastName = switch (entry.getKey()) {
                case "DEMO-EMP-ADMIN" -> "Operations";
                case "DEMO-EMP-INV" -> "Inventory";
                case "DEMO-EMP-PROC" -> "Procurement";
                case "DEMO-EMP-WH-HYD" -> "Warehouse";
                case "DEMO-EMP-SALES" -> "Sales";
                default -> "Audit";
            };
            var existing = jdbc.query("SELECT id,email,first_name,last_name,designation,lifecycle_status "
                            + "FROM employees WHERE employee_code=?", (rs, row) -> new ExistingEmployee(
                                    uuid(rs.getBytes("id")), rs.getString("email"), rs.getString("first_name"),
                                    rs.getString("last_name"), rs.getString("designation"), rs.getString("lifecycle_status")),
                    entry.getKey());
            UUID id;
            if (existing.isEmpty()) {
                id = UUID.randomUUID();
                jdbc.update("INSERT INTO employees(id,employee_code,email,first_name,last_name,designation,lifecycle_status) "
                                + "VALUES(?,?,?,?,?,'Demonstration account','ACTIVE')",
                        bytes(id), entry.getKey(), entry.getValue(), firstName, lastName);
                credentials.initializeActiveEmployee(id, password);
            } else {
                ExistingEmployee row = existing.getFirst();
                if (!row.email.equals(entry.getValue()) || !row.firstName.equals(firstName)
                        || !row.lastName.equals(lastName) || !"Demonstration account".equals(row.designation)
                        || !"ACTIVE".equals(row.lifecycleStatus)) {
                    throw new IllegalStateException("Existing verification employee identity conflicts with the reviewed manifest.");
                }
                id = row.id;
                String passwordHash = passwordHashing.encode(password);
                if (jdbc.update("UPDATE employee_credentials SET password_hash=? WHERE employee_id=?",
                        passwordHash, bytes(id)) != 1) {
                    throw new IllegalStateException("An existing synthetic verification employee has no credential row.");
                }
            }
            passwords.put(entry.getKey(), password);
        }
        if (count("SELECT COUNT(*) FROM employee_role_assignments WHERE employee_id="
                + "(SELECT id FROM employees WHERE employee_code='DEMO-EMP-ADMIN') AND role_code='SUPER_ADMIN' "
                + "AND warehouse_assignment_id IS NULL AND revoked_at IS NULL") == 0) {
            jdbc.update("INSERT INTO employee_role_assignments(id,employee_id,role_code) VALUES(?,?,'SUPER_ADMIN')",
                    bytes(UUID.randomUUID()), bytes(employeeId("DEMO-EMP-ADMIN")));
        }
        for (String code : EMPLOYEES.keySet()) {
            authenticationSessions.revokeAllForEmployee(employeeId(code), SessionRevocationReason.ADMIN);
        }
        return passwords;
    }

    private String runProvisioner(String api, Path proof, Map<String, String> passwords) throws Exception {
        String script = Path.of("..", "scripts", "demo-data", "Provision-StockFlowDemo.ps1")
                .toAbsolutePath().normalize().toString();
        String ps = powershellDriver(api, script, proof, passwords);
        ProcessBuilder builder = new ProcessBuilder("powershell.exe", "-NoLogo", "-NoProfile", "-NonInteractive",
                "-ExecutionPolicy", "Bypass", "-Command",
                "$payload=[Console]::In.ReadToEnd(); & ([ScriptBlock]::Create($payload))").redirectErrorStream(true);
        builder.directory(Path.of("..").toAbsolutePath().normalize().toFile());
        builder.environment().put("DB_URL", "jdbc:mysql://127.0.0.1:3306/stockflow_verify");
        builder.environment().put("DB_USERNAME", "stockflow_verify_runtime");
        builder.environment().remove("DB_PASSWORD");
        Process process = builder.start();
        try (var stdin = process.getOutputStream()) {
            stdin.write(ps.getBytes(StandardCharsets.UTF_8));
        }
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        process.getInputStream().transferTo(output);
        assertThat(process.waitFor(180, TimeUnit.SECONDS)).as("PowerShell provisioner process timeout").isTrue();
        String transcript = output.toString(StandardCharsets.UTF_8);
        for (String secret : passwords.values()) assertThat(transcript).doesNotContain(secret);
        if (process.exitValue() != 0) {
            throw new AssertionError("Consolidated provisioner failed (exit " + process.exitValue() + "):\n" + transcript);
        }
        return transcript;
    }

    private String powershellDriver(String api, String script, Path proof, Map<String, String> passwords) {
        StringBuilder ps = new StringBuilder();
        ps.append("$ErrorActionPreference='Stop'\n")
                .append("$global:api='").append(api).append("'\n")
                .append("$global:provisioner='").append(script.replace("'", "''")).append("'\n")
                .append("$global:proof='").append(proof.toString().replace("'", "''")).append("'\n")
                .append("$global:passwords=@{\n");
        passwords.forEach((code, password) -> ps.append("'").append(code).append("'='").append(password).append("'\n"));
        ps.append("}\n$global:emails=@{\n");
        EMPLOYEES.forEach((code, email) -> ps.append("'").append(code).append("'='").append(email).append("'\n"));
        ps.append("}\n")
                .append("function global:Read-Host([string]$Prompt,[switch]$AsSecureString){\n")
                .append(" if($Prompt -like '*RUN STOCKFLOW VERIFY POPULATION*'){return 'RUN STOCKFLOW VERIFY POPULATION'}\n")
                .append(" elseif($Prompt -like '*email for the current Super Admin account*'){ return [string]$global:emails['DEMO-EMP-ADMIN'] }\n")
                .append(" elseif($Prompt -like '*Super Admin*password*'){ $value=[string]$global:passwords['DEMO-EMP-ADMIN'] }\n")
                .append(" elseif($Prompt -like '*Procurement Manager*password*'){ $value=[string]$global:passwords['DEMO-EMP-PROC'] }\n")
                .append(" elseif($Prompt -like '*Sales Manager*password*'){ $value=[string]$global:passwords['DEMO-EMP-SALES'] }\n")
                .append(" elseif($Prompt -like '*Inventory Manager*password*'){ $value=[string]$global:passwords['DEMO-EMP-INV'] }\n")
                .append(" else {throw ('Unexpected provisioner prompt: '+$Prompt)}\n")
                .append(" if($AsSecureString){return ConvertTo-SecureString -String $value -AsPlainText -Force}; return $value\n}\n")
                .append("try { & $global:provisioner -ApiBaseUri $global:api -Apply -VerificationOnly -VerificationIdentityPath $global:proof; [Console]::Out.Flush(); exit 0 } catch { Write-Output $_; [Console]::Out.Flush(); exit 1 }\n");
        return ps.toString();
    }

    private void assertDemoRecordCounts() {
        assertThat(count("SELECT COUNT(*) FROM employees WHERE employee_code LIKE 'DEMO-EMP-%'")).isEqualTo(6);
        assertThat(count("SELECT COUNT(*) FROM employees WHERE employee_code LIKE 'DEMO-EMP-%' AND lifecycle_status='ACTIVE' AND account_locked=FALSE")).isEqualTo(6);
        assertThat(count("SELECT COUNT(*) FROM employee_role_assignments r JOIN employees e ON e.id=r.employee_id WHERE e.employee_code LIKE 'DEMO-EMP-%' AND r.active_marker=1")).isEqualTo(5);
        assertThat(count("SELECT COUNT(*) FROM employee_warehouse_assignments a JOIN employees e ON e.id=a.employee_id WHERE e.employee_code LIKE 'DEMO-EMP-%' AND a.active_marker=1")).isEqualTo(4);
        assertThat(count("SELECT COUNT(*) FROM employee_global_grants g JOIN employees e ON e.id=g.employee_id WHERE e.employee_code LIKE 'DEMO-EMP-%' AND g.active_marker=1")).isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM categories WHERE category_code LIKE 'DEMO_%'")).isEqualTo(8);
        assertThat(count("SELECT COUNT(*) FROM products WHERE sku LIKE 'DEMO-%'")).isEqualTo(40);
        assertThat(count("SELECT COUNT(*) FROM warehouses WHERE description='Synthetic StockFlow demonstration distribution site.'")).isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM suppliers WHERE legal_name IN "
                + "('Aster Computing Works','Meridian Technology Supply','Northstar Components House')")).isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM customers WHERE legal_name IN "
                + "('Blue Banyan Systems','Cedarline Business Services','Riverstone Learning Network','Cloudfield Office Solutions')")).isEqualTo(4);
        assertThat(count("SELECT COUNT(*) FROM supplier_offers WHERE supplier_id IN "
                + "(SELECT id FROM suppliers WHERE legal_name IN "
                + "('Aster Computing Works','Meridian Technology Supply','Northstar Components House')) "
                + "AND product_id IN (SELECT id FROM products WHERE sku LIKE 'DEMO-%')")).isEqualTo(4);
        assertThat(count("SELECT COUNT(*) FROM product_warehouse_mappings WHERE warehouse_id IN "
                + "(SELECT id FROM warehouses WHERE description='Synthetic StockFlow demonstration distribution site.') AND product_id IN "
                + "(SELECT id FROM products WHERE sku LIKE 'DEMO-%')")).isEqualTo(120);
        assertThat(count("SELECT COUNT(*) FROM product_warehouse_mappings WHERE lifecycle_status='ENABLED' AND warehouse_id IN "
                + "(SELECT id FROM warehouses WHERE description='Synthetic StockFlow demonstration distribution site.') AND product_id IN "
                + "(SELECT id FROM products WHERE sku LIKE 'DEMO-%')")).isEqualTo(120);
        assertThat(count("SELECT COUNT(*) FROM supplier_offers WHERE lifecycle_status='ACTIVE' AND supplier_id IN "
                + "(SELECT id FROM suppliers WHERE legal_name IN ('Aster Computing Works','Meridian Technology Supply','Northstar Components House')) "
                + "AND product_id IN (SELECT id FROM products WHERE sku LIKE 'DEMO-%')")).isEqualTo(4);
    }

    private void assertWorkflowLifecycle() {
        String demoWarehouses="(SELECT id FROM warehouses WHERE description='Synthetic StockFlow demonstration distribution site.')";
        String demoProducts="(SELECT id FROM products WHERE sku LIKE 'DEMO-%')";
        assertThat(count("SELECT COUNT(*) FROM opening_stock_entries WHERE warehouse_id IN " + demoWarehouses
                + " AND mapping_id IN (SELECT id FROM product_warehouse_mappings WHERE product_id IN " + demoProducts + ")")).isEqualTo(6);
        assertThat(count("SELECT COUNT(*) FROM opening_stock_entries WHERE status='APPROVED' AND stock_movement_id IS NOT NULL "
                + "AND maker_employee_id<>reviewer_employee_id AND warehouse_id IN " + demoWarehouses
                + " AND mapping_id IN (SELECT id FROM product_warehouse_mappings WHERE product_id IN " + demoProducts + ")")).isEqualTo(6);
        assertThat(count("SELECT COUNT(*) FROM purchase_orders WHERE supplier_id IN "
                + "(SELECT id FROM suppliers WHERE legal_name='Aster Computing Works') "
                + "AND reason='DEMO M8.1.01: Hyderabad laptop procurement with partial receipt.' AND status='RECEIVED' AND reviewer_employee_id<>created_by")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM goods_receipts WHERE purchase_order_id IN "
                + "(SELECT id FROM purchase_orders WHERE reason='DEMO M8.1.01: Hyderabad laptop procurement with partial receipt.') AND status='POSTED'")).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM sales_orders WHERE customer_id IN "
                + "(SELECT id FROM customers WHERE legal_name IN "
                + "('Blue Banyan Systems','Cedarline Business Services','Riverstone Learning Network','Cloudfield Office Solutions')) "
                + "AND reason='DEMO M8.1.01: Hyderabad laptop order with partial dispatch and active reservation.' "
                + "AND status='PARTIALLY_DISPATCHED' AND EXISTS (SELECT 1 FROM sales_order_lines l WHERE l.sales_order_id=sales_orders.id AND l.ordered_quantity=4 AND l.dispatched_quantity=2)"
                + " AND EXISTS (SELECT 1 FROM inventory_reservations r JOIN sales_order_lines l ON l.id=r.sales_order_line_id "
                + "WHERE l.sales_order_id=sales_orders.id AND r.status='ACTIVE' AND r.reserved_quantity-r.dispatched_quantity-r.released_quantity=2)")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM warehouse_transfers WHERE reason='DEMO M8.1.01: Hyderabad to Bengaluru laptop replenishment in transit.' "
                + "AND status='PARTIALLY_RECEIVED' AND reviewer_employee_id<>created_by AND EXISTS "
                + "(SELECT 1 FROM warehouse_transfer_lines l WHERE l.transfer_id=warehouse_transfers.id AND l.dispatched_quantity=2 AND l.received_quantity=1)"
                + " AND EXISTS (SELECT 1 FROM warehouse_transfer_lines l WHERE l.transfer_id=warehouse_transfers.id AND l.in_transit_value>0)")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM stock_adjustments a JOIN product_warehouse_mappings m ON m.id=a.mapping_id "
                + "JOIN products p ON p.id=m.product_id WHERE p.sku LIKE 'DEMO-%' AND a.reason LIKE 'DEMO M8.1.01:%'")).isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM stock_adjustments a JOIN product_warehouse_mappings m ON m.id=a.mapping_id "
                + "JOIN products p ON p.id=m.product_id WHERE p.sku LIKE 'DEMO-%' AND a.status='APPROVED' "
                + "AND a.reviewer_employee_id<>a.maker_employee_id AND a.reason LIKE 'DEMO M8.1.01:%'")).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM stock_adjustments a JOIN product_warehouse_mappings m ON m.id=a.mapping_id "
                + "JOIN products p ON p.id=m.product_id WHERE p.sku LIKE 'DEMO-%' AND a.status='PENDING' "
                + "AND a.reason='DEMO M8.1.01: pending quality review for damaged accessory.'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM business_audit_events WHERE resource_type IN ('OPENING_STOCK','PURCHASE_ORDER','GOODS_RECEIPT','SALES_ORDER','WAREHOUSE_TRANSFER','STOCK_ADJUSTMENT') "
                + "AND reason LIKE 'DEMO M8.1.01:%'")).isGreaterThanOrEqualTo(6);
    }

    private int count(String sql) { return jdbc.queryForObject(sql, Integer.class); }

    private UUID employeeId(String code) {
        return jdbc.queryForObject("SELECT id FROM employees WHERE employee_code=?", (rs, row) -> {
            ByteBuffer value = ByteBuffer.wrap(rs.getBytes(1));
            return new UUID(value.getLong(), value.getLong());
        }, code);
    }

    private static byte[] bytes(UUID id) {
        return ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
    }

    private static UUID uuid(byte[] bytes) {
        ByteBuffer value = ByteBuffer.wrap(bytes);
        return new UUID(value.getLong(), value.getLong());
    }

    private static String randomHex(int count) {
        byte[] value = new byte[count];
        new SecureRandom().nextBytes(value);
        return HexFormat.of().formatHex(value);
    }

    private record KeyFiles(Path directory, Path privateKey, Path publicKey) {
        static KeyFiles create() {
            try {
                Path directory = Files.createTempDirectory("stockflow-provisioner-e2e-keys-");
                var generator = KeyPairGenerator.getInstance("RSA");
                generator.initialize(2048);
                var pair = generator.generateKeyPair();
                Path privateKey = directory.resolve("jwt-private.pem");
                Path publicKey = directory.resolve("jwt-public.pem");
                Files.writeString(privateKey, pem("PRIVATE KEY", pair.getPrivate().getEncoded()), StandardCharsets.US_ASCII);
                Files.writeString(publicKey, pem("PUBLIC KEY", pair.getPublic().getEncoded()), StandardCharsets.US_ASCII);
                return new KeyFiles(directory, privateKey, publicKey);
            } catch (Exception failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
        private static String pem(String label, byte[] bytes) {
            return "-----BEGIN " + label + "-----\n" + Base64.getEncoder().encodeToString(bytes)
                    + "\n-----END " + label + "-----\n";
        }
        void delete() throws Exception {
            Files.deleteIfExists(privateKey);
            Files.deleteIfExists(publicKey);
            Files.deleteIfExists(directory);
        }
    }

    private record ExistingEmployee(UUID id, String email, String firstName, String lastName,
            String designation, String lifecycleStatus) { }
}
