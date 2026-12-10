package cn.edu.idle.trade;

import java.sql.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DatabaseIT {
    private Connection connect() throws SQLException {
        String password=System.getenv("TRADE_DB_PASSWORD");
        assertNotNull(password,"Load the ignored .env via scripts/test-db.ps1");
        return DriverManager.getConnection(System.getenv().getOrDefault("DB_JDBC_BASE","jdbc:opengauss://127.0.0.1:15432/postgres")
            + "?currentSchema=trade&sslmode=disable&connectTimeout=5&socketTimeout=10","trade_app",password);
    }
    @Test void ownSchemaReadWriteAndPersistence() throws Exception {
        try (var c=connect(); var s=c.createStatement()) {
            try (var r=s.executeQuery("SELECT current_user,current_schema()")) { assertTrue(r.next()); assertEquals("trade_app",r.getString(1)); assertEquals("trade",r.getString(2)); }
            try (var r=s.executeQuery("SELECT label FROM trade.options WHERE id='phone.repair.unknown'")) { assertTrue(r.next()); assertEquals("未知",r.getString(1)); }
            try (var r=s.executeQuery("SELECT label FROM trade.categories WHERE id='pad'")) { assertTrue(r.next()); assertEquals("平板",r.getString(1)); }
            if (!"1".equals(System.getenv("DB_VERIFY_ONLY"))) {
                s.executeUpdate("INSERT INTO trade.listings(id,seller_id,sku_id,catalog_version,option_ids_json,option_labels_json,title,description,price_fen) "
                    +"SELECT 'stage2-jdbc-listing','stage2-jdbc-user','phone.iphone13.128','2026.12.07-v1','{}','{}','stage2 JDBC persistence probe','Acceptance fixture only',12345 "
                    +"WHERE NOT EXISTS (SELECT 1 FROM trade.listings WHERE id='stage2-jdbc-listing')");
                assertEquals(1,s.executeUpdate("UPDATE trade.listings SET price_fen=12345 WHERE id='stage2-jdbc-listing'"));
            }
            try (var r=s.executeQuery("SELECT price_fen,title FROM trade.listings WHERE id='stage2-jdbc-listing'")) {
                assertTrue(r.next(),"Previously committed trade row must survive restart"); assertEquals(12345L,r.getLong(1));
                assertEquals("stage2 JDBC persistence probe",r.getString(2)); assertFalse(r.next());
            }
        }
    }
    @Test void cannotReadWriteOrCreateInOtherSchemas() throws Exception {
        try (var c=connect(); var s=c.createStatement()) {
            for (var sql : new String[]{"SELECT * FROM identity.users", "INSERT INTO identity.users VALUES ('forbidden','blocked','hash',CURRENT_TIMESTAMP)",
                "CREATE TABLE identity.forbidden_probe(id INTEGER)","SELECT * FROM project_meta.schema_migrations"}) {
                var failure=assertThrows(SQLException.class,() -> s.execute(sql)); assertEquals("42501",failure.getSQLState(),"Expected insufficient privilege: "+sql);
            }
        }
    }
    @Test void moneyRequiresPositiveIntegerFen() throws Exception {
        try (var c=connect(); var s=c.createStatement()) {
            c.setAutoCommit(false);
            s.executeUpdate("INSERT INTO trade.listings(id,seller_id,sku_id,catalog_version,option_ids_json,option_labels_json,title,description,price_fen) "
                +"VALUES ('stage2-money-check','stage2-jdbc-user','phone.iphone13.128','2026.12.07-v1','{}','{}','Temporary money check','Rolled back',1)");
            var failure=assertThrows(SQLException.class,() -> s.executeUpdate("UPDATE trade.listings SET price_fen=-1 WHERE id='stage2-money-check'"));
            assertEquals("23514",failure.getSQLState());
            c.rollback();
        }
    }
}
