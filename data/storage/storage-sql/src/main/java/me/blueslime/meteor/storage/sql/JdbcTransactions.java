package me.blueslime.meteor.storage.sql;

import me.blueslime.meteor.storage.api.StorageException;
import javax.sql.DataSource;
import java.sql.*;
import java.util.Objects;

/**
 * Advanced raw JDBC escape hatch for application-owned relational tables. The same supplied
 * Connection must be used for all work. Do not modify Meteor's metadata/projection tables directly.
 * use typed DocumentStore.inTransaction for its document invariants.
 */
public final class JdbcTransactions {
    private JdbcTransactions() {}

    @FunctionalInterface
    public interface Work<R> {
        R run(Connection connection) throws SQLException;
    }

    public static <R> R run(DataSource source, Work<R> work) throws SQLException {
        Objects.requireNonNull(source);
        Objects.requireNonNull(work);
        try (Connection c = source.getConnection()) {
            if (!c.getAutoCommit()) {
                throw new IllegalStateException("Expected fresh autocommit JDBC connection");
            }
            c.setAutoCommit(false);
            try {
                R result = work.run(c);
                try {
                    c.commit();
                } catch (SQLException ex) {
                    throw new StorageException(
                        StorageException.Code.COMMIT_UNKNOWN,
                        "JDBC transaction commit could not be confirmed",
                        ex
                    );
                }
                return result;
            } catch (SQLException | RuntimeException | Error failure) {
                try {
                    c.rollback();
                } catch (SQLException ex) {
                    failure.addSuppressed(ex);
                }
                throw failure;
            }
        }
    }
}
