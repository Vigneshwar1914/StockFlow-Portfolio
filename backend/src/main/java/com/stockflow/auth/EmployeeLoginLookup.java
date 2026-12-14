package com.stockflow.auth;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
class EmployeeLoginLookup {
    private final JdbcTemplate jdbc;

    EmployeeLoginLookup(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    LoginCandidate findByNormalizedEmail(String email) {
        return jdbc.query("SELECT e.id, e.authorization_version, e.lifecycle_status, e.account_locked, c.password_hash "
                        + "FROM employees e LEFT JOIN employee_credentials c ON c.employee_id = e.id WHERE e.email = ?",
                rs -> rs.next() ? new LoginCandidate(AuthenticationSessionStoreUuid.fromBytes(rs.getBytes(1)),
                        rs.getLong(2), "ACTIVE".equals(rs.getString(3)), !rs.getBoolean(4), rs.getString(5)) : null,
                email);
    }

    static final class LoginCandidate {
        private final UUID employeeId;
        private final long authorizationVersion;
        private final boolean active;
        private final boolean unlocked;
        private final String passwordHash;

        LoginCandidate(UUID employeeId, long authorizationVersion, boolean active, boolean unlocked, String passwordHash) {
            this.employeeId = employeeId;
            this.authorizationVersion = authorizationVersion;
            this.active = active;
            this.unlocked = unlocked;
            this.passwordHash = passwordHash;
        }
        UUID employeeId() { return employeeId; }
        long authorizationVersion() { return authorizationVersion; }
        boolean eligible() { return active && unlocked && passwordHash != null; }
        String passwordHash() { return passwordHash; }
        @Override public String toString() { return "LoginCandidate[redacted]"; }
    }

    private static final class AuthenticationSessionStoreUuid {
        static UUID fromBytes(byte[] bytes) {
            var buffer = java.nio.ByteBuffer.wrap(bytes);
            return new UUID(buffer.getLong(), buffer.getLong());
        }
    }
}
