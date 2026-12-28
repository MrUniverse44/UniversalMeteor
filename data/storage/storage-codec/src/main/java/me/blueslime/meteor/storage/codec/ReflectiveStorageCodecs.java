package me.blueslime.meteor.storage.codec;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.interfaces.StorageObject;
import java.util.*;

/**
 * Explicit root entity fallback using a scoped mapper plan. No static classloader-retaining cache.
 * nested codec graphs resolve once, before any document is read.
 */
public final class ReflectiveStorageCodecs {
    private ReflectiveStorageCodecs() {}

    public static <T extends StorageObject, I> StorageCodec<T, I> create(
        Class<T> model,
        Class<I> idType,
        NamespacedKey collection,
        int version
    ) {
        return create(model, idType, collection, version, StorageMapper.standard());
    }

    @SuppressWarnings({ "unchecked", "rawtypes" })
    public static <T extends StorageObject, I> StorageCodec<T, I> create(
        Class<T> model,
        Class<I> idType,
        NamespacedKey collection,
        int version,
        StorageMapper mapper
    ) {
        Objects.requireNonNull(model);
        Objects.requireNonNull(idType);
        Objects.requireNonNull(mapper);
        var plan = ReflectiveObjectPlan.build(model, mapper, mapper::codec);
        var memberFields = new IdentityHashMap<ReflectiveObjectPlan.Member, StorageField<Object>>();
        ReflectiveObjectPlan.Member id = null;
        for (var member : plan.members()) {
            memberFields.put(member, member.storageField());
            if (member.identity) {
                if (id != null) {
                    throw new IllegalArgumentException("Multiple identifiers");
                }
                id = member;
            }
        }
        if (id == null || !StorageTypeCodecs.boxed(id.field.getType()).equals(idType)) {
            throw new StorageException(
                StorageException.Code.CODEC,
                "Missing or incompatible primary identifier"
            );
        }
        var identity = id;
        var builder = StorageCodecs.builder(
            model,
            collection,
            version,
            (StorageField<I>) (StorageField<?>) memberFields.get(id),
            value -> idType.cast(identity.read(value)),
            values -> model.cast(
                plan.construct(
                    member -> values.get(memberFields.get(member))
                )
            )
        );
        for (var member : plan.members()) {
            if (!member.identity) {
                builder.field(memberFields.get(member), member::read);
            }
        }
        return builder.build();
    }
}
