package example.storage;

import me.blueslime.meteor.storage.interfaces.StorageEntity;
import me.blueslime.meteor.storage.interfaces.StorageIdentifier;
import me.blueslime.meteor.storage.interfaces.StorageKey;
import me.blueslime.meteor.storage.interfaces.StorageObject;

/** Opt-in constructor, builder and accessor generation. Activate both compiler tools. */
@StorageEntity(autoConstructor = true, builder = true)
public class SuitPlayerEntity implements StorageObject {
    @StorageIdentifier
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

    // Keep any shorter creation constructor. The full hydration constructor is generated.
    public SuitPlayerEntity(String username, String uuid) {
        this.username = username;
        this.uuid = uuid;
    }
}
