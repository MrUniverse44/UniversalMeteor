package me.blueslime.meteor.storage.migration.jdbc;

import me.blueslime.meteor.storage.migration.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.sqlite.SqliteStorage;
import me.blueslime.meteor.storage.runtime.StorageLimits;
import me.blueslime.meteor.serialization.api.Codecs;
import me.blueslime.meteor.core.api.NamespacedKey;
import java.sql.*;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class JdbcLegacySourceTest {
    @TempDir
    Path directory;

    @Test
    void realSqliteLegacyTablesCopyToNewV4File() throws Exception {
        String oldUrl = "jdbc:sqlite:" + directory.resolve("old.db");
        try (var source = DriverManager.getConnection(oldUrl);
            var statement = source.createStatement()) {
            // Exact v3 LocalDatabase SQL schema.
            statement.execute(
                "CREATE TABLE Account (_id TEXT NOT NULL PRIMARY KEY, json_data TEXT NOT NULL)"
            );
            statement.execute(
                "CREATE TABLE Account_StringNaming (_id TEXT NOT NULL PRIMARY KEY, referenced TEXT NOT NULL)"
            );
            try (var insert = source.prepareStatement("INSERT INTO Account VALUES (?,?)")) {
                insert.setString(1, "a");
                insert.setString(
                    2,
                    "{\"_id\":\"a\",\"alias\":\"Player\",\"balance\":{\"$numberLong\":\"9007199254740993\"}}"
                );
                insert.executeUpdate();
            }
            statement.execute("INSERT INTO Account_StringNaming VALUES ('player','a')");
            var snapshot = JdbcLegacySource.read(source, "Account", true, MigrationLimits.DEFAULT);
            var schema = new StorageSchema(
                NamespacedKey.parse("test:migration"),
                1,
                StorageField.id(Codecs.STRING),
                List.of(
                    StorageField.required("alias", Codecs.STRING).secondary(),
                    StorageField.required("balance", Codecs.LONG)
                )
            );
            var plan = MigrationPlan.build(
                snapshot,
                schema,
                MigrationPlan.Mapping.strict(),
                MigrationLimits.DEFAULT
            );
            try (var target = SqliteStorage.connect(
                "jdbc:sqlite:" + directory.resolve("new.db"),
                null,
                null,
                schema,
                StorageLimits.defaults(),
                2,
                Duration.ofSeconds(5)
            )) {
                var execution = new MigrationExecution(plan, target);
                assertTrue(execution.apply().complete());
                assertEquals(
                    9007199254740993L,
                    Codecs.LONG.decode(
                        target.find(StorageId.of("a"))
                            .orElseThrow()
                            .data()
                            .get("balance")
                            .orElseThrow()
                    )
                );
                assertEquals(1, execution.rollback().removed().size());
                assertEquals(0, target.count(StoragePredicate.all()));
            }
            try (var rs = statement.executeQuery("SELECT count(*) FROM Account")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
            }
            statement.execute("INSERT INTO Account_StringNaming VALUES ('ghost','absent')");
            assertThrows(
                IllegalArgumentException.class,
                () -> JdbcLegacySource.read(source, "Account", true, MigrationLimits.DEFAULT)
            );
            assertThrows(
                IllegalArgumentException.class,
                () -> JdbcLegacySource.read(
                    source,
                    "Account; DROP TABLE Account",
                    true,
                    MigrationLimits.DEFAULT
                )
            );
        }
    }
}
