package me.blueslime.meteor.storage.mariadb;

import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.StorageLimits;
import me.blueslime.meteor.storage.sql.*;
import javax.sql.DataSource;
import java.time.Duration;

/** Native mariadb JDBC binding. No SQL dialect is silently substituted. */
public final class MariaDbStorage {
    private MariaDbStorage() {}

    public static DocumentStore open(
        DataSource source,
        StorageSchema schema,
        StorageLimits limits
    ) {
        return JdbcDocumentStore.open(source, SqlDialect.MARIADB, schema, limits);
    }

    public static DocumentStore connect(
        String jdbcUrl,
        String user,
        String password,
        StorageSchema schema,
        StorageLimits limits,
        int poolSize,
        Duration timeout
    ) {
        if (!jdbcUrl.startsWith("jdbc:mariadb:")) {
            throw new IllegalArgumentException("Expected mariadb JDBC URL");
        }
        return JdbcDocumentStore.pooled(
            jdbcUrl,
            user,
            password,
            SqlDialect.MARIADB,
            schema,
            limits,
            poolSize,
            timeout
        );
    }

    public static DocumentStore open(
        DataSource source,
        StorageSchema schema,
        StorageLimits limits,
        ProjectionUpgrade upgrade
    ) {
        return JdbcDocumentStore.open(source, SqlDialect.MARIADB, schema, limits, upgrade);
    }

    public static DocumentStore connect(
        String jdbcUrl,
        String user,
        String password,
        StorageSchema schema,
        StorageLimits limits,
        int poolSize,
        Duration timeout,
        ProjectionUpgrade upgrade
    ) {
        if (!jdbcUrl.startsWith("jdbc:mariadb:")) {
            throw new IllegalArgumentException("Expected mariadb JDBC URL");
        }
        return JdbcDocumentStore.pooled(
            jdbcUrl,
            user,
            password,
            SqlDialect.MARIADB,
            schema,
            limits,
            poolSize,
            timeout,
            upgrade
        );
    }
}
