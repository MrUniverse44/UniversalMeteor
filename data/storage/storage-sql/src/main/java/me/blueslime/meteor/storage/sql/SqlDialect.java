package me.blueslime.meteor.storage.sql;

public enum SqlDialect {
    MARIADB("LONGTEXT", "INSERT IGNORE INTO "),
    MYSQL("LONGTEXT", "INSERT IGNORE INTO "),
    POSTGRESQL("TEXT", "INSERT INTO "),
    SQLITE("TEXT", "INSERT INTO ");

    private final String payloadType;

    SqlDialect(String payloadType, String insertPrefix) {
        this.payloadType = payloadType;
    }

    public String payloadType() {
        return payloadType;
    }

    public boolean mysqlFamily() {
        return this == MARIADB || this == MYSQL;
    }

    public String tableSuffix() {
        return mysqlFamily() ? " ENGINE=InnoDB" : "";
    }

    // ON DUPLICATE KEY is a no-op on the existing metadata. Avoid INSERT IGNORE swallowing
    // unrelated validation errors.
    public String createMetadata(String table) {
        return "INSERT INTO "
            + table
            + " (slot,collection_name,schema_version,clock,doc_count,doc_limit) VALUES (1,?,?,0,0,?)"
            + (this == MARIADB || this == MYSQL
                ? " ON DUPLICATE KEY UPDATE slot=slot"
                : " ON CONFLICT(slot) DO NOTHING");
    }
}
