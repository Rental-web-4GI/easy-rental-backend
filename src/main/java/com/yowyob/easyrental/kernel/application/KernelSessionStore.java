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
    /** Durée pendant laquelle le refresh token de l'espace système reste utilisable côté Rental. */
    private static final Duration SYSTEM_REFRESH_RETENTION = Duration.ofHours(12);

    private final Map<String, SessionEntry> sessions = new ConcurrentHashMap<>();
    /**
     * Jeton du propriétaire sur l'espace système (tenant Rental), gardé à part : l'inscription
     * (téléphone, profil business actor, MFA, création d'espace) l'exige même quand la session
     * principale est un jeton d'espace.
     */
    private final Map<String, SystemEntry> systemSessions = new ConcurrentHashMap<>();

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
            systemSessions.remove(normalize(email));
        }
    }

    /**
     * Mémorise le jeton de l'espace système du propriétaire (remplace le précédent). Un refresh
     * token {@code null} conserve celui déjà connu.
     */
    public void storeSystemSession(String email, String accessToken, String refreshToken) {
        if (email == null || email.isBlank() || accessToken == null || accessToken.isBlank()) {
            return;
        }
        String key = normalize(email);
        Instant now = Instant.now();
        SystemEntry existing = systemSessions.get(key);
        String refresh = refreshToken != null && !refreshToken.isBlank()
                ? refreshToken
                : Optional.ofNullable(existing).map(SystemEntry::refreshToken).orElse(null);
        systemSessions.put(key, new SystemEntry(accessToken, refresh, now.plus(DEFAULT_TTL),
                now.plus(SYSTEM_REFRESH_RETENTION)));
    }

    /** Jeton de l'espace système encore valide. */
    public Optional<String> resolveSystemToken(String email) {
        return systemEntry(email)
                .filter(entry -> entry.accessExpiresAt().isAfter(Instant.now()))
                .map(SystemEntry::accessToken);
    }

    /** Refresh token de l'espace système (conservé plus longtemps que le jeton d'accès). */
    public Optional<String> resolveSystemRefreshToken(String email) {
        return systemEntry(email).map(SystemEntry::refreshToken);
    }

    private Optional<SystemEntry> systemEntry(String email) {
        if (email == null || email.isBlank()) {
            return Optional.empty();
        }
        String key = normalize(email);
        SystemEntry entry = systemSessions.get(key);
        if (entry == null) {
            return Optional.empty();
        }
        if (!entry.retainedUntil().isAfter(Instant.now())) {
            systemSessions.remove(key);
            return Optional.empty();
        }
        return Optional.of(entry);
    }

    private static String normalize(String email) {
        return email.trim().toLowerCase();
    }

    private record SystemEntry(String accessToken, String refreshToken, Instant accessExpiresAt,
                               Instant retainedUntil) {
        @Override
        public String toString() {
            return "SystemEntry[accessExpiresAt=" + accessExpiresAt + "]";
        }
    }

    private record SessionEntry(String kernelAccessToken, String refreshToken, String tenantId, Instant expiresAt) {
        @Override
        public String toString() {
            return "SessionEntry[tenantId=" + tenantId + ", expiresAt=" + expiresAt + "]";
        }
    }
}
