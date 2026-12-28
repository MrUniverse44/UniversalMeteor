package me.blueslime.meteor.messaging.auth.ed25519;

import me.blueslime.meteor.core.api.NamespacedKey;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.EdECKey;
import java.util.*;

/**
 * One private key per node, trusted public keys per sender. Two or more pinned keys permit staged
 * rotation.
 */
public final class Ed25519Keys {
    private static final byte[] DOMAIN = "meteor-authenticated-wire-ed25519-v1\0".getBytes(StandardCharsets.US_ASCII);
    private final NamespacedKey node;
    private final byte[] realm;
    private final PrivateKey privateKey;
    private final Map<NamespacedKey, List<PublicKey>> trusted;

    public Ed25519Keys(
        String realm,
        NamespacedKey node,
        PrivateKey privateKey,
        Map<NamespacedKey, List<PublicKey>> trusted
    ) {
        if (!Objects.requireNonNull(realm).matches("[A-Za-z0-9_.:-]{1,128}")) {
            throw new IllegalArgumentException("Invalid signing realm");
        }
        this.realm = realm.getBytes(StandardCharsets.US_ASCII);
        this.node = Objects.requireNonNull(node);
        this.privateKey = Objects.requireNonNull(privateKey);
        requireEd25519(privateKey);
        var copy = new HashMap<NamespacedKey, List<PublicKey>>();
        var identities = new HashMap<String, NamespacedKey>();
        for (var entry : trusted.entrySet()) {
            var keys = List.copyOf(entry.getValue());
            if (keys.isEmpty() || keys.size() > 4) {
                throw new IllegalArgumentException(
                    "One to four pinned public keys per node required"
                );
            }
            var sender = Objects.requireNonNull(entry.getKey());
            for (var key : keys) {
                requireEd25519(key);
                var fingerprint = Base64.getEncoder().encodeToString(key.getEncoded());
                var prior = identities.putIfAbsent(fingerprint, sender);
                if (prior != null && !prior.equals(sender)) {
                    throw new IllegalArgumentException(
                        "A public key cannot authenticate multiple sender identities"
                    );
                }
            }
            copy.put(sender, keys);
        }
        this.trusted = Map.copyOf(copy);
        byte[] proof = { 1, 2, 3 };
        if (!verify(node, proof, sign(proof))) {
            throw new IllegalArgumentException(
                "Local private key does not match a trusted public key"
            );
        }
    }

    public NamespacedKey node() {
        return node;
    }

    private static void requireEd25519(Key key) {
        if (!(key instanceof EdECKey ed) || !"Ed25519".equals(ed.getParams().getName())) {
            throw new IllegalArgumentException("Ed25519 key required");
        }
    }

    public byte[] sign(byte[] wire) {
        try {
            var signature = Signature.getInstance("Ed25519");
            signature.initSign(privateKey);
            signature.update(DOMAIN);
            signature.update(realm);
            signature.update((byte) 0);
            signature.update(wire);
            return signature.sign();
        } catch (GeneralSecurityException error) {
            throw new IllegalStateException("Cannot sign Meteor wire", error);
        }
    }

    public boolean verify(NamespacedKey sender, byte[] wire, byte[] proof) {
        if (proof.length != 64) {
            return false;
        }
        var keys = trusted.get(sender);
        if (keys == null) {
            return false;
        }
        for (var key : keys) {
            try {
                var signature = Signature.getInstance("Ed25519");
                signature.initVerify(key);
                signature.update(DOMAIN);
                signature.update(realm);
                signature.update((byte) 0);
                signature.update(wire);
                if (signature.verify(proof)) {
                    return true;
                }
            } catch (SignatureException invalid) {
                /* Invalid signature encoding. Reject. */
            } catch (GeneralSecurityException error) {
                throw new IllegalStateException("Cannot verify Meteor wire", error);
            }
        }
        return false;
    }
}
