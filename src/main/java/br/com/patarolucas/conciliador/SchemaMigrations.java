package br.com.patarolucas.conciliador;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/** Applies the small, ordered SQL migration set before the HTTP server is ready. */
@Component
@Order(10)
public final class SchemaMigrations implements ApplicationRunner {
    private static final String[] MIGRATIONS = {"db/migration/V1__legacy_schema.sql", "db/migration/V2__ownership.sql", "db/migration/V3__requests.sql", "db/migration/V4__currency.sql", "db/migration/V5__demo_deposit_currency.sql"};
    private final DataSource dataSource;

    public SchemaMigrations(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        migrate();
    }

    void migrate() throws SQLException, IOException {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("CREATE TABLE IF NOT EXISTS schema_migrations (version INTEGER PRIMARY KEY, installed_at TIMESTAMPTZ NOT NULL DEFAULT now())");
                }
                if (!installed(connection, 1)) {
                    if (!legacyTablesExist(connection)) runSql(connection, readMigration(MIGRATIONS[0]));
                    else {
                        validateLegacySchema(connection);
                        runSql(connection, readMigration(MIGRATIONS[0]));
                    }
                    try (var statement = connection.prepareStatement("INSERT INTO schema_migrations(version) VALUES (?)")) {
                        statement.setInt(1, 1);
                        statement.executeUpdate();
                    }
                }
                for (int version = 2; version <= MIGRATIONS.length; version++) {
                    if (!installed(connection, version)) {
                        runSql(connection, readMigration(MIGRATIONS[version - 1]));
                        try (var statement = connection.prepareStatement("INSERT INTO schema_migrations(version) VALUES (?)")) {
                            statement.setInt(1, version);
                            statement.executeUpdate();
                        }
                    }
                }
                connection.commit();
            } catch (SQLException | IOException | RuntimeException exception) {
                connection.rollback();
                throw exception;
            }
        }
    }

    private static boolean installed(Connection connection, int version) throws SQLException {
        try (var statement = connection.prepareStatement("SELECT 1 FROM schema_migrations WHERE version=?")) {
            statement.setInt(1, version);
            try (ResultSet result = statement.executeQuery()) { return result.next(); }
        }
    }

    private static boolean legacyTablesExist(Connection connection) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        return hasTable(metadata, "accounts") || hasTable(metadata, "transfers");
    }

    private static boolean hasTable(DatabaseMetaData metadata, String table) throws SQLException {
        try (ResultSet rows = metadata.getTables(null, "public", table, new String[]{"TABLE"})) { return rows.next(); }
    }

    private static void validateLegacySchema(Connection connection) throws SQLException {
        DatabaseMetaData metadata = connection.getMetaData();
        if (!hasTable(metadata, "accounts") || !hasTable(metadata, "transfers")) {
            throw new SQLException("Existing database is not a compatible SaldoNexo legacy schema; no automatic baseline was recorded");
        }
        for (String column : new String[]{"id", "name", "type", "balance"}) {
            if (!hasColumn(metadata, "accounts", column)) throw new SQLException("Legacy accounts table is missing " + column);
        }
        for (String column : new String[]{"id", "source", "destination", "amount", "created_at"}) {
            if (!hasColumn(metadata, "transfers", column)) throw new SQLException("Legacy transfers table is missing " + column);
        }
    }

    private static boolean hasColumn(DatabaseMetaData metadata, String table, String column) throws SQLException {
        try (ResultSet rows = metadata.getColumns(null, "public", table, column)) { return rows.next(); }
    }

    private static String readMigration(String path) throws IOException {
        ClassPathResource resource = new ClassPathResource(path);
        try (InputStream input = resource.getInputStream()) { return new String(input.readAllBytes(), StandardCharsets.UTF_8); }
    }

    private static void runSql(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            for (String command : sql.split(";")) {
                if (!command.isBlank()) statement.execute(command);
            }
        }
    }
}
