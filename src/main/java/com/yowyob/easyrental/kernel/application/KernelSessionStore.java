package com.yowyob.easyrental.kernel.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yowyob.easyrental.kernel.domain.KernelOwnerSessionRecord;
import com.yowyob.easyrental.kernel.domain.KernelSessionExpiredException;
import com.yowyob.easyrental.kernel.domain.port.out.KernelOwnerSessionRepositoryPort;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelAuthAdapter;
import com.yowyob.easyrental.kernel.infrastructure.dto.KernelLoginResult;
import com.yowyob.easyrental.shared.exception.ValidationException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Sessions Kernel des propriétaires (jeton d'accès, refresh token, tenant de l'espace), gardées
 * côté serveur et indexées par email : le navigateur n'a qu'un JWT Rental.
 *
 * <p>Pour un propriétaire connecté dans son espace Yowyob (contexte {@code SHARED_SPACE}), la
 * session mémorise le tenant de l'espace : les appels Kernel faits avec ce jeton doivent porter
 * {@code X-Tenant-Id} = ce tenant (voir {@code KernelContextWebFilter}).</p>
 *
 * <h2>Renouvellement</h2>
 * <ul>
 *   <li>La session est gardée tant que son <b>refresh token</b> est valide (14 jours sur le Kernel
 *       dev, repoussés à chaque refresh), pas seulement le temps du jeton d'accès (~15 min).</li>
 *   <li>{@link #freshSession(String)} renouvelle le jeton d'accès à la demande quand il expire dans
 *       moins de {@link #REFRESH_MARGIN} ({@code POST /api/auth/refresh} avec le tenant de la session,
 *       sans MFA). Une seule requête de refresh par session à la fois : les appels concurrents
 *       attendent son résultat. Le refresh token renvoyé (rotation) remplace l'ancien.</li>
 *   <li>Refresh refusé par le Kernel (expiré, révoqué) : session effacée (mémoire et base) et
 *       {@link KernelSessionExpiredException} (HTTP 401). Jamais de repli sur le compte de service.</li>
 *   <li>Échec technique (Kernel injoignable) : la session est conservée, l'erreur remonte (ou le
 *       jeton encore valide est rendu) ; nouvel essai au prochain appel.</li>
 * </ul>
 *
 * <h2>Persistance</h2>
 * Le refresh token (chiffré, voir {@code KernelTokenCipher}) et le tenant sont persistés dans
 * {@code kernel_owner_session} : après un redémarrage, la session est rechargée au premier appel et
 * le jeton d'accès renouvelé, sans nouveau code MFA. L'écriture en base est asynchrone ; la mémoire
 * fait foi pendant l'exécution. Le jeton de l'espace système (inscription, durée courte) n'est pas
 * persisté. Aucun jeton n'est jamais journalisé.
 *
 * @author Easy Rental Team
 * @since 2026-06-29
 */
@Component
@Slf4j
public class KernelSessionStore {

    /** Le jeton d'accès est renouvelé s'il expire dans moins de 60 s. */
    static final Duration REFRESH_MARGIN = Duration.ofSeconds(60);
    /** Durée du jeton d'accès si elle ne peut pas être lue dans le jeton (Kernel dev : 15 min). */
    static final Duration DEFAULT_ACCESS_TTL = Duration.ofMinutes(14);
    /** Validité du refresh token si elle ne peut pas être lue (Kernel dev : 14 jours, repoussés à chaque refresh). */
    static final Duration DEFAULT_REFRESH_TTL = Duration.ofDays(14);
    /** Durée pendant laquelle le refresh token de l'espace système reste utilisable côté Rental. */
    private static final Duration SYSTEM_REFRESH_RETENTION = Duration.ofHours(12);
    private static final String REFRESH_REJECTED = "KERNEL_REFRESH_REJECTED";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final Map<String, SessionEntry> sessions = new ConcurrentHashMap<>();
    /** Refresh en cours, par email : les appels concurrents partagent le même résultat. */
    private final Map<String, Mono<OwnerSession>> inflightRefresh = new ConcurrentHashMap<>();
    /**
     * Jeton du propriétaire sur l'espace système (tenant Rental), gardé à part : l'inscription
     * (téléphone, profil business actor, MFA, création d'espace) l'exige même quand la session
     * principale est un jeton d'espace.
     */
    private final Map<String, SystemEntry> systemSessions = new ConcurrentHashMap<>();

    /** {@code null} : pas de renouvellement (tests). */
    private final KernelAuthAdapter authAdapter;
    /** {@code null} : sessions en mémoire uniquement (tests). */
    private final KernelOwnerSessionRepositoryPort repository;
    private final Clock clock;

    /** Store en mémoire, sans renouvellement ni persistance. */
    public KernelSessionStore() {
        this(null, null, Clock.systemUTC());
    }

    @Autowired
    public KernelSessionStore(KernelAuthAdapter authAdapter, KernelOwnerSessionRepositoryPort repository) {
        this(authAdapter, repository, Clock.systemUTC());
    }

    KernelSessionStore(KernelAuthAdapter authAdapter, KernelOwnerSessionRepositoryPort repository, Clock clock) {
        this.authAdapter = authAdapter;
        this.repository = repository;
        this.clock = clock;
    }

    /** Session utilisable pour un appel Kernel : jeton d'accès, refresh token, tenant ({@code null} = Rental). */
    public record OwnerSession(String accessToken, String refreshToken, String tenantId) {
        /** Jamais de jeton dans les journaux. */
        @Override
        public String toString() {
            return "OwnerSession[tenantId=" + tenantId + "]";
        }
    }

    /**
     * Ouvre une nouvelle session (remplace entièrement la précédente) et la persiste.
     *
     * @param tenantId tenant Kernel du jeton (espace du propriétaire), ou {@code null} pour le tenant Rental
     */
    public void storeSession(String email, String accessToken, String refreshToken, String tenantId) {
        if (email == null || email.isBlank() || accessToken == null || accessToken.isBlank()) {
            return;
        }
        String key = normalize(email);
        SessionEntry entry = newEntry(accessToken, refreshToken, blankToNull(tenantId));
        sessions.put(key, entry);
        persist(key, entry);
    }

    /**
     * Session du propriétaire avec un jeton d'accès valide encore au moins {@link #REFRESH_MARGIN},
     * renouvelé si besoin (session rechargée depuis la base après un redémarrage).
     *
     * @return vide si aucune session ; {@link KernelSessionExpiredException} si elle a expiré ou si
     *         le refresh est refusé (session effacée) ; autre erreur si le Kernel est injoignable
     */
    public Mono<OwnerSession> freshSession(String email) {
        if (email == null || email.isBlank()) {
            return Mono.empty();
        }
        String key = normalize(email);
        return Mono.defer(() -> {
            SessionEntry entry = sessions.get(key);
            return (entry != null ? Mono.just(entry) : loadPersisted(key))
                    .flatMap(current -> ensureFresh(key, current));
        });
    }

    /** Jeton d'accès encore valide (mémoire seulement, sans renouvellement). */
    public Optional<String> resolve(String email) {
        return entry(email)
                .filter(entry -> entry.accessValidAt(clock.instant()))
                .map(SessionEntry::accessToken);
    }

    /** Refresh token de la session (conservé tant qu'il est valide). */
    public Optional<String> resolveRefreshToken(String email) {
        return entry(email).map(SessionEntry::refreshToken);
    }

    /** Tenant de l'espace Kernel associé à la session, s'il diffère du tenant Rental. */
    public Optional<String> resolveTenantId(String email) {
        return entry(email).map(SessionEntry::tenantId);
    }

    /** Efface la session (mémoire et base) et le jeton de l'espace système. */
    public void evict(String email) {
        if (email != null && !email.isBlank()) {
            String key = normalize(email);
            sessions.remove(key);
            systemSessions.remove(key);
            deletePersisted(key);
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
        Instant now = clock.instant();
        SystemEntry existing = systemSessions.get(key);
        String refresh = refreshToken != null && !refreshToken.isBlank()
                ? refreshToken
                : Optional.ofNullable(existing).map(SystemEntry::refreshToken).orElse(null);
        systemSessions.put(key, new SystemEntry(accessToken, refresh, accessExpiry(accessToken, now),
                now.plus(SYSTEM_REFRESH_RETENTION)));
    }

    /** Jeton de l'espace système encore valide. */
    public Optional<String> resolveSystemToken(String email) {
        return systemEntry(email)
                .filter(entry -> entry.accessExpiresAt().isAfter(clock.instant()))
                .map(SystemEntry::accessToken);
    }

    /** Refresh token de l'espace système (conservé plus longtemps que le jeton d'accès). */
    public Optional<String> resolveSystemRefreshToken(String email) {
        return systemEntry(email).map(SystemEntry::refreshToken);
    }

    // ------------------------------------------------------------------ renouvellement

    private Mono<OwnerSession> ensureFresh(String key, SessionEntry entry) {
        Instant now = clock.instant();
        if (entry.accessValidAt(now.plus(REFRESH_MARGIN))) {
            return Mono.just(entry.toSession());
        }
        if (authAdapter != null && entry.refreshUsableAt(now)) {
            return refreshSingleFlight(key, entry);
        }
        if (entry.accessValidAt(now)) {
            return Mono.just(entry.toSession());
        }
        dropIfSame(key, entry);
        return Mono.error(new KernelSessionExpiredException());
    }

    private Mono<OwnerSession> refreshSingleFlight(String key, SessionEntry entry) {
        AtomicReference<Mono<OwnerSession>> created = new AtomicReference<>();
        return inflightRefresh.computeIfAbsent(key, k -> {
            Mono<OwnerSession> refresh = doRefresh(k, entry)
                    .doFinally(signal -> inflightRefresh.remove(k, created.get()))
                    .cache();
            created.set(refresh);
            return refresh;
        });
    }

    private Mono<OwnerSession> doRefresh(String key, SessionEntry entry) {
        return Mono.defer(() -> authAdapter.refresh(entry.refreshToken(), entry.tenantId()))
                .switchIfEmpty(Mono.error(() -> new ValidationException("KERNEL_REFRESH_FAILED: réponse vide")))
                .map(result -> applyRefresh(key, entry, result))
                .onErrorResume(ex -> {
                    if (isRejected(ex)) {
                        log.info("[kernel-session] refresh refusé par le Kernel : session effacée");
                        dropIfSame(key, entry);
                        return Mono.error(new KernelSessionExpiredException());
                    }
                    log.warn("[kernel-session] renouvellement impossible ({}), nouvel essai au prochain appel",
                            ex.getClass().getSimpleName());
                    return entry.accessValidAt(clock.instant()) ? Mono.just(entry.toSession()) : Mono.error(ex);
                });
    }

    private OwnerSession applyRefresh(String key, SessionEntry previous, KernelLoginResult result) {
        String refresh = result.refreshToken() != null && !result.refreshToken().isBlank()
                ? result.refreshToken()
                : previous.refreshToken();
        SessionEntry updated = newEntry(result.accessToken(), refresh, previous.tenantId());
        // Une connexion ouverte pendant le refresh (autre refresh token) n'est pas écrasée, une
        // session effacée entre-temps (déconnexion) n'est pas recréée.
        SessionEntry kept = sessions.computeIfPresent(key, (k, current) ->
                Objects.equals(current.refreshToken(), previous.refreshToken()) ? updated : current);
        if (kept == updated) {
            persist(key, updated);
            if (updated.tenantId() == null && systemSessions.containsKey(key)) {
                // Même session Kernel que le jeton système : l'ancien refresh token ne vaut plus rien.
                storeSystemSession(key, updated.accessToken(), updated.refreshToken());
            }
        }
        return updated.toSession();
    }

    private static boolean isRejected(Throwable ex) {
        return ex instanceof ValidationException && ex.getMessage() != null
                && ex.getMessage().startsWith(REFRESH_REJECTED);
    }

    private void dropIfSame(String key, SessionEntry entry) {
        boolean[] removed = {false};
        sessions.computeIfPresent(key, (k, current) -> {
            if (Objects.equals(current.refreshToken(), entry.refreshToken())
                    && Objects.equals(current.accessToken(), entry.accessToken())) {
                removed[0] = true;
                return null;
            }
            return current;
        });
        if (removed[0] || !sessions.containsKey(key)) {
            deletePersisted(key);
        }
    }

    // ------------------------------------------------------------------ persistance

    private Mono<SessionEntry> loadPersisted(String key) {
        if (repository == null) {
            return Mono.empty();
        }
        return repository.find(key)
                .onErrorResume(ex -> {
                    log.warn("[kernel-session] lecture de la session persistée impossible : {}",
                            ex.getClass().getSimpleName());
                    return Mono.empty();
                })
                .flatMap(stored -> {
                    Instant now = clock.instant();
                    if (stored.refreshToken() == null || stored.refreshExpiresAt() == null
                            || !stored.refreshExpiresAt().isAfter(now)) {
                        deletePersisted(key);
                        return Mono.empty();
                    }
                    // Jeton d'accès inconnu : il sera renouvelé par le refresh token.
                    SessionEntry restored = new SessionEntry(null, Instant.EPOCH, stored.refreshToken(),
                            stored.refreshExpiresAt(), blankToNull(stored.tenantId()));
                    return Mono.just(sessions.computeIfAbsent(key, k -> restored));
                });
    }

    private void persist(String key, SessionEntry entry) {
        if (repository == null) {
            return;
        }
        if (entry.refreshToken() == null) {
            // Sans refresh token, rien à restaurer après un redémarrage : on retire l'ancienne ligne.
            deletePersisted(key);
            return;
        }
        repository.save(new KernelOwnerSessionRecord(key, entry.refreshToken(), entry.tenantId(),
                        entry.refreshExpiresAt()))
                .subscribe(null, ex -> log.warn("[kernel-session] persistance de la session impossible : {}",
                        ex.getClass().getSimpleName()));
    }

    private void deletePersisted(String key) {
        if (repository == null) {
            return;
        }
        repository.delete(key)
                .subscribe(null, ex -> log.warn("[kernel-session] suppression de la session persistée impossible : {}",
                        ex.getClass().getSimpleName()));
    }

    // ------------------------------------------------------------------ utilitaires

    private SessionEntry newEntry(String accessToken, String refreshToken, String tenantId) {
        Instant now = clock.instant();
        String refresh = blankToNull(refreshToken);
        Instant refreshExpiresAt = refresh != null
                ? jwtExpiry(refresh).filter(exp -> exp.isAfter(now)).orElse(now.plus(DEFAULT_REFRESH_TTL))
                : null;
        return new SessionEntry(accessToken, accessExpiry(accessToken, now), refresh, refreshExpiresAt, tenantId);
    }

    private static Instant accessExpiry(String accessToken, Instant now) {
        return jwtExpiry(accessToken).orElse(now.plus(DEFAULT_ACCESS_TTL));
    }

    /** Claim {@code exp} d'un JWT (lu sans vérification : sert seulement à planifier le refresh). */
    static Optional<Instant> jwtExpiry(String token) {
        if (token == null) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.");
        if (parts.length < 2) {
            return Optional.empty();
        }
        try {
            byte[] payload = Base64.getUrlDecoder().decode(parts[1]);
            JsonNode claims = JSON.readTree(new String(payload, StandardCharsets.UTF_8));
            JsonNode exp = claims.path("exp");
            return exp.canConvertToLong() ? Optional.of(Instant.ofEpochSecond(exp.asLong())) : Optional.empty();
        } catch (Exception ex) {
            return Optional.empty();
        }
    }

    /** Session en mémoire tant que son refresh token (ou, sans refresh token, son jeton d'accès) est valide. */
    private Optional<SessionEntry> entry(String email) {
        if (email == null || email.isBlank()) {
            return Optional.empty();
        }
        String key = normalize(email);
        SessionEntry entry = sessions.get(key);
        if (entry == null) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        if (!entry.refreshUsableAt(now) && !entry.accessValidAt(now)) {
            sessions.remove(key, entry);
            return Optional.empty();
        }
        return Optional.of(entry);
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
        if (!entry.retainedUntil().isAfter(clock.instant())) {
            systemSessions.remove(key);
            return Optional.empty();
        }
        return Optional.of(entry);
    }

    private static String blankToNull(String value) {
        return value != null && !value.isBlank() ? value : null;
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

    private record SessionEntry(String accessToken, Instant accessExpiresAt, String refreshToken,
                                Instant refreshExpiresAt, String tenantId) {

        boolean accessValidAt(Instant instant) {
            return accessToken != null && accessExpiresAt.isAfter(instant);
        }

        boolean refreshUsableAt(Instant instant) {
            return refreshToken != null && refreshExpiresAt != null && refreshExpiresAt.isAfter(instant);
        }

        OwnerSession toSession() {
            return new OwnerSession(accessToken, refreshToken, tenantId);
        }

        @Override
        public String toString() {
            return "SessionEntry[tenantId=" + tenantId + ", accessExpiresAt=" + accessExpiresAt
                    + ", refreshExpiresAt=" + refreshExpiresAt + "]";
        }
    }
}
