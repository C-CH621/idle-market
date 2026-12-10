package cn.edu.idle.identity;

import java.sql.*;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DatabaseIT {
    private Connection connect() throws SQLException {
        String password = System.getenv("IDENTITY_DB_PASSWORD");
        assertNotNull(password, "Load the ignored .env via scripts/test-db.ps1");
        return DriverManager.getConnection(System.getenv().getOrDefault("DB_JDBC_BASE", "jdbc:opengauss://127.0.0.1:15432/postgres")
            + "?currentSchema=identity&sslmode=disable&connectTimeout=5&socketTimeout=10", "identity_app", password);
    }
    @Test void ownSchemaReadWriteAndPersistence() throws Exception {
        try (var c = connect(); var s = c.createStatement()) {
            try (var r = s.executeQuery("SELECT current_user, current_schema()")) { assertTrue(r.next()); assertEquals("identity_app",r.getString(1)); assertEquals("identity",r.getString(2)); }
            if (!"1".equals(System.getenv("DB_VERIFY_ONLY"))) {
                var salt = "stage2-probe-salt".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                var key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec("disposable-probe-only".toCharArray(), salt, 210000, 256)).getEncoded();
                var hash = "$pbkdf2-sha256$210000$" + Base64.getEncoder().encodeToString(salt) + "$" + Base64.getEncoder().encodeToString(key);
                try (var p=c.prepareStatement("INSERT INTO identity.users(id,username,password_hash) SELECT ?,?,? WHERE NOT EXISTS (SELECT 1 FROM identity.users WHERE id=?)")) {
                    p.setString(1,"stage2-jdbc-user"); p.setString(2,"stage2_jdbc_probe"); p.setString(3,hash); p.setString(4,"stage2-jdbc-user"); p.executeUpdate();
                }
                assertEquals(1,s.executeUpdate("UPDATE identity.users SET username='stage2_jdbc_probe' WHERE id='stage2-jdbc-user'"));
            }
            try (var r=s.executeQuery("SELECT username,password_hash FROM identity.users WHERE id='stage2-jdbc-user'")) {
                assertTrue(r.next(), "Previously committed identity row must survive restart");
                assertEquals("stage2_jdbc_probe",r.getString(1)); assertTrue(r.getString(2).startsWith("$pbkdf2-sha256$210000$")); assertFalse(r.next());
            }
        }
    }
    @Test void cannotReadWriteOrCreateInOtherSchemas() throws Exception {
        try (var c=connect(); var s=c.createStatement()) {
            for (var sql : new String[]{"SELECT * FROM trade.skus", "INSERT INTO trade.categories VALUES ('forbidden','blocked','2026.12.07-v1')",
                "CREATE TABLE trade.forbidden_probe(id INTEGER)","SELECT * FROM project_meta.schema_migrations"}) {
                var failure=assertThrows(SQLException.class, () -> s.execute(sql));
                assertEquals("42501",failure.getSQLState(), "Expected insufficient privilege: "+sql);
            }
        }
    }
}
