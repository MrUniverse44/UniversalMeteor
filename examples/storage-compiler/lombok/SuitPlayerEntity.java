package example.storage;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import me.blueslime.meteor.storage.interfaces.StorageIdentifier;
import me.blueslime.meteor.storage.interfaces.StorageKey;
import me.blueslime.meteor.storage.interfaces.StorageObject;

/** Works with the existing no-arg hydration path. No @StorageConstructor necessary. */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
public class SuitPlayerEntity implements StorageObject {
    @StorageIdentifier
    @Setter(AccessLevel.NONE)
    private String username;

    private String uuid;

    @StorageKey(defaultValue = "player")
    private String rank = "player";

    @StorageKey(defaultValue = "false")
    private boolean online;

    @StorageKey(key = "current_server")
    private String currentServer;

    @StorageKey(key = "first_join")
    private String firstJoin;

    @StorageKey(key = "last_seen")
    private String lastSeen;

    @StorageKey(key = "play_time", defaultValue = "0")
    private long playTime;

    @StorageKey(defaultValue = "0")
    private int games;

    @StorageKey(defaultValue = "0")
    private int wins;

    @StorageKey(key = "favorite_mode")
    private String favoriteMode;
}
