import example.storage.SuitPlayerEntity;
import me.blueslime.meteor.storage.mapper.ObjectMapper;
import org.bson.Document;

public class LegacyRoundTrip {
    public static void main(String... args) {
        var mapper = new ObjectMapper();
        var original = new SuitPlayerEntity(
            "Justin",
            "test-uuid",
            "vip",
            true,
            "survival",
            "first",
            "last",
            100L,
            7,
            4,
            "ctw"
        );
        var doc = mapper.toDocument(original);
        if (!doc.get("_id").equals("Justin")
            || !doc.get("current_server").equals("survival")
            || !doc.get("play_time").equals(100L)) {
            throw new AssertionError(doc);
        }
        var restored = mapper.fromDocument(SuitPlayerEntity.class, doc);
        if (!restored.getUsername().equals("Justin")
            || !restored.isOnline()
            || restored.getWins() != 4) {
            throw new AssertionError();
        }
        var defaults = mapper.fromDocument(SuitPlayerEntity.class, new Document("_id", "Other"));
        if (!defaults.getRank().equals("player")
            || defaults.getWins() != 0
            || defaults.isOnline()) {
            throw new AssertionError();
        }
        restored.setRank("admin");
        if (!restored.getRank().equals("admin")) {
            throw new AssertionError();
        }
        System.out.println(
            "PASS: original mapper + original annotations + Lombok 1.18.44 (no Lombok runtime)"
        );
    }
}
