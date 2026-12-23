package com.yowyob.easyrental.kernel.application;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stores short-lived kernel access tokens (and optional refresh tokens) keyed by user email
 * for local JWT sessions.
 *
 * <p>Pour un propriétaire connecté dans son espace Yowyob (contexte {@code SHARED_SPACE}),
 * la session mémorise aussi le tenant de l'espace : les appels Kernel faits avec ce jeton
 * doivent porter {@code X-Tenant-Id} = ce tenant (voir {@code KernelContextWebFilter}).</p>
 *
 * @author Easy Rental Team
 * @since 2026-06-29
 */
@Component
public class KernelSessionStore {

    private static final Duration DEFAULT_TTL = Duration.ofMinutes(14);

    private final Map<String, SessionEntry> sessions = new ConcurrentHashMap<>();

    /** Remplace le jeton d'accès en conservant le refresh token et le tenant déjà connus. */
    public void store(String email, String kernelAccessToken) {
        store(email, kernelAccessToken, DEFAULT_TTL);
    }

    /** Remplace le jeton d'accès en conservant le refresh token et le tenant déjà connus. */
    public void store(String email, String kernelAccessToken, Duration ttl) {
        if (email == null || email.isBlank() || kernelAccessToken == null || kernelAccessToken.isBlank()) {
            return;
        }
        String key = normalize(email);
        SessionEntry existing = sessions.get(key);
        String existingRefresh = Optional.ofNullable(existing).map(SessionEntry::refreshToken).orElse(null);
        String existingTenant = Optional.ofNullable(existing).map(SessionEntry::tenantId).orElse(null);
        sessions.put(key, new SessionEntry(kernelAccessToken, existingRefresh, existingTenant,
                Instant.now().plus(ttl)));
    }

    public void storeWithRefresh(String email, String accessToken, String refreshToken) {
        storeSession(email, accessToken, refreshToken, null);
    }

    /**
     * Ouvre une nouvelle session (remplace entièrement la précédente).
     *
     * @param tenantId tenant Kernel du jeton (espace du propriétaire), ou {@code null} pour le tenant Rental
     */
    public void storeSession(String email, String accessToken, String refreshToken, String tenantId) {
        if (email == null || email.isBlank() || accessToken == null || accessToken.isBlank()) {
            return;
        }
        String tenant = tenantId != null && !tenantId.isBlank() ? tenantId : null;
        sessions.put(normalize(email),
                new SessionEntry(accessToken, refreshToken, tenant, Instant.now().plus(DEFAULT_TTL)));
    }

    public Optional<String> resolve(String email) {
        if (email == null || email.isBlank()) {
            return Optional.empty();
        }
        String key = normalize(email);
        SessionEntry entry = sessions.get(key);
        if (entry == null || entry.expiresAt().isBefore(Instant.now())) {
            sessions.remove(key);
            return Optional.empty();
        }
        return Optional.of(entry.kernelAccessToken());
    }

    public Optional<String> resolveRefreshToken(String email) {
        if (email == null || email.isBlank()) {
            return Optional.empty();
        }
        String key = normalize(email);
        SessionEntry entry = sessions.get(key);
        if (entry == null || entry.expiresAt().isBefore(Instant.now())) {
            return Optional.empty();
        }
        return Optional.ofNullable(entry.refreshToken());
    }

    /** Tenant de l'espace Kernel associé à la session, s'il diffère du tenant Rental. */
    public Optional<String> resolveTenantId(String email) {
        if (email == null || email.isBlank()) {
            return Optional.empty();
        }
        SessionEntry entry = sessions.get(normalize(email));
        if (entry == null || entry.expiresAt().isBefore(Instant.now())) {
            return Optional.empty();
        }
        return Optional.ofNullable(entry.tenantId());
    }

    public void evict(String email) {
        if (email != null && !email.isBlank()) {
            sessions.remove(normalize(email));
        }
    }

    private static String normalize(String email) {
        return email.trim().toLowerCase();
    }

    private record SessionEntry(String kernelAccessToken, String refreshToken, String tenantId, Instant expiresAt) {
        @Override
        public String toString() {
            return "SessionEntry[tenantId=" + tenantId + ", expiresAt=" + expiresAt + "]";
        }
    }
}
