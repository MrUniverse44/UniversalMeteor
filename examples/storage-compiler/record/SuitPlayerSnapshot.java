package example.storage;

import me.blueslime.meteor.storage.interfaces.StorageIdentifier;
import me.blueslime.meteor.storage.interfaces.StorageKey;
import me.blueslime.meteor.storage.interfaces.StorageObject;

/** Immutable snapshot. Never replace a mutable class silently with this record. */
public record SuitPlayerSnapshot(
    @StorageIdentifier String username,
    String uuid,
    @StorageKey(defaultValue = "player") String rank,
    @StorageKey(defaultValue = "false") boolean online,
    @StorageKey(key = "current_server") String currentServer,
    @StorageKey(key = "first_join") String firstJoin,
    @StorageKey(key = "last_seen") String lastSeen,
    @StorageKey(key = "play_time", defaultValue = "0") long playTime,
    @StorageKey(defaultValue = "0") int games,
    @StorageKey(defaultValue = "0") int wins,
    @StorageKey(key = "favorite_mode") String favoriteMode
)
    implements StorageObject {}
