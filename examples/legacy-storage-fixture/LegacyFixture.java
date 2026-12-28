import me.blueslime.meteor.storage.mapper.ObjectMapper;
import me.blueslime.meteor.storage.interfaces.*;
import java.util.*;
import org.bson.json.*;

public class LegacyFixture {
    public static final class Account implements StorageObject {
        @StorageIdentifier
        String id = "account-1";
        @StorageExtraIdentifier
        String alias = "PLAYER-One";
        long sequence = 9007199254740993L;
        byte[] binary = { 0, 1, 2, -1 };
        Map<String, Integer> counts = Map.of("wins", 4);
        List<String> tags = List.of("one", "two");
    }

    public static void main(String[] args) {
        var mapper = new ObjectMapper();
        var row = new Account();
        System.out.println(mapper.toJson(row));
        System.out.println(
            mapper.toDocument(row)
                .toJson(
                    JsonWriterSettings.builder()
                        .outputMode(JsonMode.EXTENDED)
                        .build()
                )
        );
    }
}
