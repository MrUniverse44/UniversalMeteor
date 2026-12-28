package me.blueslime.meteor.storage.migration.jdbc;

import me.blueslime.meteor.storage.migration.*;
import java.io.*;
import java.sql.*;
import java.util.Objects;

/**
 * SELECT-only extraction from the v3 SQL tables: (_id, json_data) and (_id, referenced) in
 * <class>_StringNaming. No JDBC driver is included. Supply a read-only, quiesced backup connection
 * in a consistent snapshot/transaction. The caller owns the connection.
 */
public final class JdbcLegacySource {
    private JdbcLegacySource() {}

    public static LegacySnapshot read(
        Connection connection,
        String actualTable,
        boolean namingTableExists,
        MigrationLimits limits
    )
        throws SQLException, IOException {
        Objects.requireNonNull(connection);
        checkTable(actualTable);
        String quote = connection.getMetaData().getIdentifierQuoteString().trim();
        if (!quote.equals("\"") && !quote.equals("`") && !quote.equals("[")) {
            throw new SQLException("Unknown SQL identifier quote convention");
        }
        String table = q(actualTable, quote);
        var b = LegacySnapshot.builder(limits);
        String select = "SELECT " + q("_id", quote) + ", " + q("json_data", quote) + " FROM " + table;
        try (var stmt = connection.prepareStatement(select)) {
            stmt.setMaxRows(limits.records() + 1);
            try (var rs = stmt.executeQuery()) {
                while (rs.next()) {
                    String id = read(rs.getCharacterStream(1), limits);
                    String json = read(rs.getCharacterStream(2), limits);
                    byte[] bytes = LegacyValues.utf8(json);
                    if (bytes.length > limits.recordBytes()) {
                        throw new IOException("Legacy SQL record byte limit");
                    }
                    b.addJson(id, actualTable + ":" + id, bytes, true);
                }
            }
        }
        if (namingTableExists) {
            String names = q(actualTable + "_StringNaming", quote);
            try (var stmt = connection.prepareStatement(
                "SELECT "
                    + q("_id", quote)
                    + ", "
                    + q("referenced", quote)
                    + " FROM "
                    + names
            )) {
                stmt.setMaxRows(limits.aliases() + 1);
                try (var rs = stmt.executeQuery()) {
                    while (rs.next()) {
                        b.addAlias(
                            read(rs.getCharacterStream(1), limits),
                            read(rs.getCharacterStream(2), limits)
                        );
                    }
                }
            }
        }
        return b.build();
    }

    private static String read(Reader reader, MigrationLimits limits) throws IOException {
        if (reader == null) {
            throw new IOException("Null legacy JSON payload");
        }
        try (reader) {
            var out = new StringBuilder();
            char[] buffer = new char[8192];
            for (int n; (n = reader.read(buffer)) != -1;) {
                if (n > limits.recordBytes() - out.length()) {
                    throw new IOException("Legacy SQL record char limit");
                }
                out.append(buffer, 0, n);
            }
            return out.toString();
        }
    }

    private static void checkTable(String name) {
        // v3 SQLDatabase.sanitizeIdentifier: [^A-Za-z0-9_] -> "_".
        if (name == null || !name.matches("[A-Za-z0-9_]{1,128}")) {
            throw new IllegalArgumentException("Specify a literal v3 table name");
        }
    }

    private static String q(String value, String quote) {
        return quote + value + (quote.equals("[") ? "]" : quote);
    }
}
