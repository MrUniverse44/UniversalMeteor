import example.storage.SuitPlayerEntity;
import me.blueslime.meteor.storage.mapper.ObjectMapper;
import org.bson.Document;

public class LegacyGeneratedRoundTrip {
    public static void main(String[] args) {
        var mapper = new ObjectMapper();
        var player = SuitPlayerEntity.builder()
            .username("Justin")
            .uuid("uuid")
            .rank("vip")
            .currentServer("lobby")
            .online(true)
            .playTime(123L)
            .wins(7)
            .build();
        var doc = mapper.toDocument(player);
        if (!doc.getString("_id").equals("Justin")
            || !doc.getString("current_server").equals("lobby")
            || doc.containsKey("currentServer")) {
            throw new AssertionError(doc);
        }
        var hydrated = mapper.fromDocument(SuitPlayerEntity.class, doc);
        if (hydrated == null
            || !hydrated.getUsername().equals("Justin")
            || !hydrated.getUuid().equals("uuid")
            || !hydrated.getRank().equals("vip")
            || !hydrated.isOnline()
            || hydrated.getPlayTime() != 123L
            || hydrated.getWins() != 7) {
            throw new AssertionError();
        }
        var missing = mapper.fromDocument(
            SuitPlayerEntity.class,
            new Document("_id", "new").append("uuid", "x")
        );
        if (missing == null
            || !missing.getRank().equals("player")
            || missing.isOnline()
            || missing.getWins() != 0) {
            throw new AssertionError();
        }
        System.out.println(
            "Original ObjectMapper round trip of generated constructor and persisted defaults: OK"
        );
    }
}
