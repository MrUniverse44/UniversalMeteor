import example.storage.SuitPlayerSnapshot;
import me.blueslime.meteor.storage.mapper.ObjectMapper;

public class RecordRoundTrip {
    public static void main(String... args) {
        var mapper = new ObjectMapper();
        var original = new SuitPlayerSnapshot(
            "Justin",
            "test",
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
        if (!doc.get("_id").equals("Justin") || !doc.get("current_server").equals("survival")) {
            throw new AssertionError(doc);
        }
        if (!original.equals(mapper.fromDocument(SuitPlayerSnapshot.class, doc))) {
            throw new AssertionError();
        }
        System.out.println("PASS: record component targets + original mapper round trip");
    }
}
