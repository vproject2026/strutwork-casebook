package dev.strutwork.core.engine;

import dev.strutwork.core.model.Principal;
import dev.strutwork.core.spi.Authenticator;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Looks callers up by the SHA-256 of their API key, so configuration never holds a usable key.
 * Keys must be long and random; a plain hash does not protect a guessable password.
 */
public final class ApiKeyAuthenticator implements Authenticator {

    private final Map<String, Principal> principalsByHash;

    public ApiKeyAuthenticator(Map<String, Principal> principalsByHash) {
        this.principalsByHash = principalsByHash.entrySet().stream().collect(Collectors.toUnmodifiableMap(e -> {
            String hash = e.getKey().toLowerCase(Locale.ROOT);
            if (!hash.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("API key hash for " + e.getValue().id() + " must be a SHA-256 in hex");
            }
            return hash;
        }, Map.Entry::getValue));
    }

    @Override
    public Optional<Principal> authenticate(String credential) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(credential.getBytes(StandardCharsets.UTF_8));
            return Optional.ofNullable(principalsByHash.get(HexFormat.of().formatHex(hash)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
