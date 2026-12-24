package com.yowyob.easyrental.kernel.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.MissingNode;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelAppSessionEntity;
import com.yowyob.easyrental.kernel.domain.port.out.KernelAppSessionRepositoryPort;
import com.yowyob.easyrental.shared.exception.ValidationException;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Jeton applicatif Kernel (compte de service Rental) pour les appels machine-à-machine
 * (upload de fichiers, gouvernance des organisations, etc.) qui ne peuvent pas
 * s'appuyer sur la session d'un utilisateur.
 *
 * <h2>Cycle de vie</h2>
 * <ol>
 *   <li><b>Connexion initiale</b> : discover-contexts puis select-context sur le contexte
 *       {@code kind=PLATFORM} (repli sur le premier contexte avec un WARN). Sur le Kernel dev,
 *       select-context répond {@code 202 nextStep=CONFIRM_MFA} : un code est envoyé
 *       <b>par email</b> au détenteur du compte de service. Le provider garde le
 *       {@code mfaToken} en mémoire et passe en {@link Status#MFA_REQUIRED}.</li>
 *   <li><b>Confirmation</b> : l'admin Rental saisit le code dans la console admin
 *       ({@code POST /api/admin/kernel/session/confirm-mfa}) → {@code /api/auth/login/mfa/confirm}
 *       → access + refresh token, persistés dans {@code kernel_app_session}.</li>
 *   <li><b>Renouvellement</b> : uniquement via {@code POST /api/auth/refresh} (le refresh token
 *       tourne : le nouveau est toujours persisté). Au redémarrage, la session persistée
 *       est rechargée : pas de nouveau MFA tant que le refresh token est valide.</li>
 * </ol>
 *
 * <h2>Anti-spam d'emails</h2>
 * Chaque discover/select peut envoyer un email au détenteur du compte. Ils ne sont donc
 * lancés que : (a) une seule fois au démarrage s'il n'existe aucune session persistée
 * valide, (b) sur action explicite de l'admin ({@link #requestMfa()}). Ni le
 * rafraîchissement planifié ni {@link #freshToken()} ne relancent discover/select.
 * Si le refresh token est refusé (400/401), la session est effacée et le provider passe
 * en {@link Status#MFA_REQUIRED} sans redemander de code.
 *
 * <p>Rien ne part vers le Kernel si {@code kernel.integration-enabled=false}, ni en mode
 * autorisations d'application ({@code kernel.app-grants-enabled=true}) : Rental appelle alors le
 * Kernel avec sa seule clé, le compte de service ne se connecte jamais (aucun discover/select,
 * aucun email MFA) et {@link #currentToken()} / {@link #freshToken()} renvoient vide.
 * Aucun jeton n'est jamais logué.</p>
 */
@Service
@Slf4j
public class KernelAppTokenProvider {

    /** État de la session applicative. */
    public enum Status {
        /** {@code kernel.integration-enabled=false} : aucun appel Kernel. */
        DISABLED,
        /** Identifiants admin Kernel absents et aucune session persistée. */
        UNCONFIGURED,
        /** Pas encore de session (démarrage en cours). */
        DISCONNECTED,
        /** Jeton valide disponible. */
        READY,
        /** Un code MFA est nécessaire (en attente de saisie, ou à redemander). */
        MFA_REQUIRED,
        /** Échec technique (réseau, réponse inattendue). */
        ERROR
    }

    /**
     * Vue publique de la session — ne contient JAMAIS de jeton.
     */
    public record SessionState(
            Status status,
            String contextId,
            Instant accessExpiresAt,
            Instant refreshExpiresAt,
            boolean mfaPending,
            Instant mfaPendingSince,
            String lastError) {
    }

    static final String SESSION_ID = KernelAppSessionEntity.SESSION_ID;
    /** Le planificateur renouvelle le jeton quand il expire dans moins de 2 min. */
    static final Duration REFRESH_MARGIN = Duration.ofMinutes(2);
    /** {@link #freshToken()} renvoie le jeton en cache s'il reste au moins 30 s. */
    static final Duration FRESH_MARGIN = Duration.ofSeconds(30);
    /** Durée supposée d'un access token si le Kernel ne la donne pas. */
    static final Duration DEFAULT_ACCESS_TTL = Duration.ofMinutes(10);
    /** Délai minimal entre deux demandes de code (évite le double-clic = 2 emails). */
    static final Duration MFA_REQUEST_COOLDOWN = Duration.ofSeconds(60);

    private final WebClient kernelWebClient;
    private final KernelClientProperties kernelProperties;
    private final KernelAppSessionRepositoryPort sessionRepository;
    private final Clock clock;

    private volatile Status status = Status.DISCONNECTED;
    private volatile String accessToken;
    private volatile Instant accessExpiresAt;
    private volatile String refreshToken;
    private volatile Instant refreshExpiresAt;
    private volatile String contextId;
    private volatile String mfaToken;
    private volatile String mfaContextId;
    private volatile Instant mfaPendingSince;
    private volatile String lastError;

    private final AtomicReference<Mono<Boolean>> inflightRefresh = new AtomicReference<>();
    private final AtomicReference<Mono<SessionState>> inflightLogin = new AtomicReference<>();

    @Autowired
    public KernelAppTokenProvider(@Qualifier("kernelWebClient") WebClient kernelWebClient,
                                  KernelClientProperties kernelProperties,
                                  KernelAppSessionRepositoryPort sessionRepository) {
        this(kernelWebClient, kernelProperties, sessionRepository, Clock.systemUTC());
    }

    KernelAppTokenProvider(WebClient kernelWebClient,
                           KernelClientProperties kernelProperties,
                           KernelAppSessionRepositoryPort sessionRepository,
                           Clock clock) {
        this.kernelWebClient = kernelWebClient;
        this.kernelProperties = kernelProperties;
        this.sessionRepository = sessionRepository;
        this.clock = clock;
    }

    // ------------------------------------------------------------------
    // API utilisée par le reste du code (signatures inchangées)
    // ------------------------------------------------------------------

    /** Accès non bloquant : jeton en cache s'il n'est pas expiré. */
    public Optional<String> currentToken() {
        if (appGrantsMode()) {
            return Optional.empty();
        }
        return validToken(Duration.ZERO);
    }

    /**
     * Jeton le plus frais possible, sans jamais déclencher de MFA :
     * renvoie le jeton en cache s'il reste valide au moins 30 s, sinon tente un
     * {@code /api/auth/refresh} (une seule requête à la fois). En {@link Status#MFA_REQUIRED}
     * ou sans refresh token, aucun appel réseau : on renvoie le cache (souvent vide),
     * et l'appelant bascule sur son repli local.
     */
    public Mono<Optional<String>> freshToken() {
        if (!kernelProperties.isIntegrationEnabled() || appGrantsMode()) {
            return Mono.just(Optional.empty());
        }
        Optional<String> cached = validToken(FRESH_MARGIN);
        if (cached.isPresent()) {
            return Mono.just(cached);
        }
        if (status == Status.MFA_REQUIRED || refreshToken == null) {
            return Mono.just(currentToken());
        }
        return refreshSingleFlight("on-demand")
                .map(ok -> currentToken())
                .onErrorResume(ex -> Mono.just(currentToken()));
    }

    // ------------------------------------------------------------------
    // API admin (console « Connexion Kernel »)
    // ------------------------------------------------------------------

    /** État courant, sans jeton. */
    public SessionState getState() {
        Status effective = kernelProperties.isIntegrationEnabled() && !appGrantsMode() ? status : Status.DISABLED;
        return new SessionState(effective, contextId, accessExpiresAt, refreshExpiresAt,
                mfaToken != null, mfaPendingSince, lastError);
    }

    /**
     * Action explicite de l'admin : relance discover/select. Peut envoyer un email
     * contenant un code au détenteur du compte de service.
     */
    public Mono<SessionState> requestMfa() {
        Optional<ValidationException> guard = checkUsable();
        if (guard.isPresent()) {
            return Mono.error(guard.get());
        }
        if (!credentialsConfigured()) {
            return Mono.error(new ValidationException(
                    "KERNEL_UNCONFIGURED: compte de service Kernel non configuré."));
        }
        Instant since = mfaPendingSince;
        if (since != null && since.plus(MFA_REQUEST_COOLDOWN).isAfter(now())) {
            return Mono.error(new ValidationException(
                    "KERNEL_MFA_COOLDOWN: un code vient d'être envoyé. "
                            + "Attendez une minute avant d'en demander un autre."));
        }
        return loginSingleFlight("admin-request");
    }

    /** Valide le code MFA reçu par email et ouvre la session applicative. */
    public Mono<SessionState> confirmMfa(String code) {
        Optional<ValidationException> guard = checkUsable();
        if (guard.isPresent()) {
            return Mono.error(guard.get());
        }
        String pendingToken = mfaToken;
        if (pendingToken == null) {
            return Mono.error(new ValidationException(
                    "KERNEL_MFA_NOT_PENDING: aucun code en attente. "
                            + "Cliquez d'abord sur « Envoyer un code par email »."));
        }
        if (code == null || code.isBlank()) {
            return Mono.error(new ValidationException(
                    "KERNEL_MFA_CODE_REQUIRED: saisissez le code reçu par email."));
        }
        String pendingContext = mfaContextId;
        Map<String, Object> body = new HashMap<>();
        body.put("mfaToken", pendingToken);
        body.put("code", code.trim());
        return postJson("/api/auth/login/mfa/confirm", body)
                .flatMap(reply -> {
                    if (!reply.is2xx()) {
                        log.warn("[kernel-app-token] confirm-mfa refusé (HTTP {}){}",
                                reply.status(), kernelMessage(reply.body()));
                        return Mono.error(new ValidationException(
                                "KERNEL_MFA_REJECTED: code refusé par le Kernel (HTTP "
                                        + reply.status() + ")" + kernelMessage(reply.body())));
                    }
                    JsonNode data = unwrap(reply.body());
                    TokenBundle bundle = data != null ? buildBundle(tokenNode(data), pendingContext) : null;
                    if (bundle == null) {
                        return Mono.error(new ValidationException(
                                "KERNEL_MFA_REJECTED: le Kernel n'a pas renvoyé de jeton"
                                        + kernelMessage(reply.body())));
                    }
                    log.info("[kernel-app-token] MFA confirmé — session du compte de service ouverte");
                    return applyAndPersist(bundle).then(Mono.fromSupplier(this::getState));
                });
    }

    // ------------------------------------------------------------------
    // Démarrage et planification
    // ------------------------------------------------------------------

    @PostConstruct
    void bootstrap() {
        if (!kernelProperties.isIntegrationEnabled() || appGrantsMode()) {
            status = Status.DISABLED;
            return;
        }
        initialize()
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe(v -> { },
                        ex -> log.warn("[kernel-app-token] démarrage : {}", ex.getMessage()));
    }

    /**
     * Démarrage : session persistée valide → refresh ; sinon UNE seule tentative
     * discover/select (qui peut envoyer un email MFA).
     */
    Mono<Void> initialize() {
        if (!kernelProperties.isIntegrationEnabled() || appGrantsMode()) {
            status = Status.DISABLED;
            return Mono.empty();
        }
        return sessionRepository.findById(SESSION_ID)
                .onErrorResume(ex -> {
                    log.warn("[kernel-app-token] lecture de la session persistée impossible : {}", ex.getMessage());
                    return Mono.empty();
                })
                .filter(this::restore)
                .flatMap(saved -> {
                    log.info("[kernel-app-token] session persistée trouvée — renouvellement par refresh token");
                    return refreshSingleFlight("startup");
                })
                .switchIfEmpty(Mono.defer(this::startupLogin))
                .then();
    }

    private Mono<Boolean> startupLogin() {
        if (!credentialsConfigured()) {
            status = Status.UNCONFIGURED;
            log.warn("[kernel-app-token] compte de service Kernel non configuré — pas de jeton applicatif");
            return Mono.just(false);
        }
        return loginSingleFlight("startup")
                .map(state -> state.status() == Status.READY)
                .onErrorResume(ex -> Mono.just(false));
    }

    /** Toutes les minutes : renouvelle le jeton avant son expiration (jamais de discover/select). */
    @Scheduled(fixedDelay = 60_000L, initialDelay = 60_000L)
    void scheduledRefresh() {
        if (!kernelProperties.isIntegrationEnabled() || appGrantsMode()) {
            return;
        }
        scheduledTick()
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe(v -> { },
                        ex -> log.warn("[kernel-app-token] refresh planifié : {}", ex.getMessage()));
    }

    Mono<Void> scheduledTick() {
        if (!kernelProperties.isIntegrationEnabled() || appGrantsMode()) {
            return Mono.empty();
        }
        Status current = status;
        // MFA_REQUIRED / DISCONNECTED / UNCONFIGURED : on attend une action de l'admin.
        if (current != Status.READY && current != Status.ERROR) {
            return Mono.empty();
        }
        if (refreshToken == null) {
            return Mono.empty();
        }
        Instant now = now();
        if (refreshExpiresAt != null && !refreshExpiresAt.isAfter(now)) {
            return onRefreshRejected("refresh token expiré").then();
        }
        if (current == Status.READY && accessExpiresAt != null
                && accessExpiresAt.isAfter(now.plus(REFRESH_MARGIN))) {
            return Mono.empty();
        }
        return refreshSingleFlight("scheduled").then();
    }

    // ------------------------------------------------------------------
    // Refresh
    // ------------------------------------------------------------------

    private Mono<Boolean> refreshSingleFlight(String reason) {
        while (true) {
            Mono<Boolean> existing = inflightRefresh.get();
            if (existing != null) {
                return existing;
            }
            Mono<Boolean> created = doRefresh(reason)
                    .doFinally(signal -> inflightRefresh.set(null))
                    .cache();
            if (inflightRefresh.compareAndSet(null, created)) {
                return created;
            }
        }
    }

    private Mono<Boolean> doRefresh(String reason) {
        String currentRefresh = refreshToken;
        if (currentRefresh == null) {
            return Mono.just(false);
        }
        return postJson("/api/auth/refresh", Map.of("refreshToken", currentRefresh))
                .flatMap(reply -> {
                    if (reply.status() == 400 || reply.status() == 401) {
                        return onRefreshRejected("refresh refusé (HTTP " + reply.status() + ")"
                                + kernelMessage(reply.body()));
                    }
                    if (!reply.is2xx()) {
                        markError(reason + " refresh : HTTP " + reply.status() + kernelMessage(reply.body()));
                        return Mono.just(false);
                    }
                    JsonNode data = unwrap(reply.body());
                    TokenBundle bundle = data != null ? buildBundle(tokenNode(data), contextId) : null;
                    if (bundle == null) {
                        markError(reason + " refresh : réponse sans accessToken");
                        return Mono.just(false);
                    }
                    if (bundle.refreshToken() == null) {
                        // Pas de rotation renvoyée : on garde le refresh token actuel.
                        bundle = new TokenBundle(bundle.accessToken(), bundle.accessExpiresAt(),
                                currentRefresh, refreshExpiresAt, bundle.contextId());
                    }
                    TokenBundle finalBundle = bundle;
                    return applyAndPersist(finalBundle).thenReturn(true)
                            .doOnSuccess(ok -> log.info("[kernel-app-token] {} refresh OK — jeton valide jusqu'à {}",
                                    reason, finalBundle.accessExpiresAt()));
                })
                .onErrorResume(ex -> {
                    markError(reason + " refresh : " + ex.getMessage());
                    return Mono.just(false);
                });
    }

    /** Refresh token expiré ou révoqué : on efface la session et on attend l'admin. */
    private Mono<Boolean> onRefreshRejected(String why) {
        synchronized (this) {
            accessToken = null;
            accessExpiresAt = null;
            refreshToken = null;
            refreshExpiresAt = null;
            status = Status.MFA_REQUIRED;
            lastError = why;
        }
        log.warn("[kernel-app-token] {} — session effacée. Un nouveau code MFA est nécessaire : "
                + "l'admin doit cliquer sur « Envoyer un code par email » dans la console admin.", why);
        return sessionRepository.deleteById(SESSION_ID)
                .onErrorResume(ex -> {
                    log.warn("[kernel-app-token] suppression de la session persistée impossible : {}", ex.getMessage());
                    return Mono.empty();
                })
                .thenReturn(false);
    }

    // ------------------------------------------------------------------
    // discover-contexts + select-context
    // ------------------------------------------------------------------

    private Mono<SessionState> loginSingleFlight(String reason) {
        while (true) {
            Mono<SessionState> existing = inflightLogin.get();
            if (existing != null) {
                return existing;
            }
            Mono<SessionState> created = performLogin(reason)
                    .doFinally(signal -> inflightLogin.set(null))
                    .cache();
            if (inflightLogin.compareAndSet(null, created)) {
                return created;
            }
        }
    }

    private Mono<SessionState> performLogin(String reason) {
        log.info("[kernel-app-token] {} : discover-contexts + select-context", reason);
        return discoverAndSelect()
                .flatMap(outcome -> {
                    if (outcome instanceof MfaChallenge challenge) {
                        enterMfaPending(challenge);
                        return Mono.fromSupplier(this::getState);
                    }
                    TokenBundle bundle = ((Authenticated) outcome).tokens();
                    log.info("[kernel-app-token] {} : session ouverte sans MFA", reason);
                    return applyAndPersist(bundle).then(Mono.fromSupplier(this::getState));
                })
                .onErrorResume(ex -> {
                    markError(reason + " : " + ex.getMessage());
                    return Mono.error(ex instanceof ValidationException ? ex
                            : new ValidationException("KERNEL_LOGIN_FAILED: " + ex.getMessage()));
                });
    }

    private Mono<SelectOutcome> discoverAndSelect() {
        Map<String, Object> credentials = new HashMap<>();
        credentials.put("principal", kernelProperties.getServiceAccountUsername());
        credentials.put("password", kernelProperties.getServiceAccountPassword());
        return postJson("/api/auth/discover-contexts", credentials)
                .flatMap(reply -> {
                    if (!reply.is2xx()) {
                        return Mono.error(new ValidationException("KERNEL_LOGIN_FAILED: discover-contexts HTTP "
                                + reply.status() + kernelMessage(reply.body())));
                    }
                    return selectContext(unwrap(reply.body()));
                });
    }

    private Mono<SelectOutcome> selectContext(JsonNode data) {
        if (data == null) {
            return Mono.error(new ValidationException("KERNEL_LOGIN_FAILED: discover-contexts sans données"));
        }
        String selectionToken = text(data, "selectionToken");
        JsonNode contexts = data.path("contexts");
        if (selectionToken == null || !contexts.isArray() || contexts.isEmpty()) {
            return Mono.error(new ValidationException(
                    "KERNEL_LOGIN_FAILED: discover-contexts sans selectionToken ou sans contexte"));
        }
        JsonNode chosen = choosePlatformContext(contexts);
        String chosenContextId = text(chosen, "contextId");
        if (chosenContextId == null) {
            return Mono.error(new ValidationException("KERNEL_LOGIN_FAILED: contexte sans contextId"));
        }

        // IMPORTANT: NE PAS envoyer organizationId — on veut un token TENANT-WIDE
        // (avec tenant:admin) pour les opérations admin cross-organisation (approve, reject, etc.).
        // Si on set organizationId, le kernel émet un token scopé à cette org (avec "oid" dans le JWT),
        // ce qui provoque WWW-Authenticate: Basic sur les endpoints hors-scope.
        Map<String, Object> body = new HashMap<>();
        body.put("selectionToken", selectionToken);
        body.put("contextId", chosenContextId);
        return postJson("/api/auth/select-context", body)
                .flatMap(reply -> parseSelectReply(reply, chosenContextId));
    }

    /** Premier contexte {@code kind=PLATFORM}, sinon le premier de la liste (WARN). */
    static JsonNode choosePlatformContext(JsonNode contexts) {
        for (JsonNode ctx : contexts) {
            if ("PLATFORM".equalsIgnoreCase(ctx.path("kind").asText(""))) {
                return ctx;
            }
        }
        JsonNode first = contexts.get(0);
        log.warn("[kernel-app-token] aucun contexte kind=PLATFORM — repli sur le premier contexte (kind={}, label={})",
                first.path("kind").asText("?"), first.path("label").asText("?"));
        return first;
    }

    private Mono<SelectOutcome> parseSelectReply(KernelReply reply, String selectedContextId) {
        if (!reply.is2xx()) {
            return Mono.error(new ValidationException("KERNEL_LOGIN_FAILED: select-context HTTP "
                    + reply.status() + kernelMessage(reply.body())));
        }
        JsonNode data = unwrap(reply.body());
        if (data == null) {
            return Mono.error(new ValidationException(
                    "KERNEL_LOGIN_FAILED: select-context sans données" + kernelMessage(reply.body())));
        }
        TokenBundle bundle = buildBundle(tokenNode(data), selectedContextId);
        if (bundle != null) {
            return Mono.just(new Authenticated(bundle));
        }
        String pendingMfaToken = text(data, "mfaToken");
        if (pendingMfaToken == null) {
            pendingMfaToken = text(data.path("session"), "mfaToken");
        }
        if (pendingMfaToken != null) {
            return Mono.just(new MfaChallenge(pendingMfaToken, selectedContextId));
        }
        String nextStep = text(data, "nextStep");
        return Mono.error(new ValidationException(nextStep != null
                ? "KERNEL_LOGIN_FAILED: select-context demande l'étape " + nextStep + " sans mfaToken"
                : "KERNEL_LOGIN_FAILED: select-context missing accessToken"));
    }

    // ------------------------------------------------------------------
    // Transitions d'état
    // ------------------------------------------------------------------

    private void enterMfaPending(MfaChallenge challenge) {
        synchronized (this) {
            mfaToken = challenge.mfaToken();
            mfaContextId = challenge.contextId();
            mfaPendingSince = now();
            status = Status.MFA_REQUIRED;
            lastError = null;
        }
        log.warn("[kernel-app-token] MFA requis : code MFA envoyé par email au détenteur du compte de service — "
                + "saisir le code via la console admin (Connexion Kernel). Aucune nouvelle demande ne sera "
                + "envoyée automatiquement.");
    }

    private Mono<Void> applyAndPersist(TokenBundle bundle) {
        Instant now = now();
        synchronized (this) {
            accessToken = bundle.accessToken();
            accessExpiresAt = bundle.accessExpiresAt();
            refreshToken = bundle.refreshToken();
            refreshExpiresAt = bundle.refreshExpiresAt();
            contextId = bundle.contextId();
            mfaToken = null;
            mfaContextId = null;
            mfaPendingSince = null;
            lastError = null;
            status = Status.READY;
        }
        if (bundle.refreshToken() == null) {
            log.warn("[kernel-app-token] le Kernel n'a pas renvoyé de refresh token — session non persistée");
            return Mono.empty();
        }
        KernelAppSessionEntity entity = KernelAppSessionEntity.builder()
                .id(SESSION_ID)
                .refreshToken(bundle.refreshToken())
                .refreshExpiresAt(bundle.refreshExpiresAt())
                .accessToken(bundle.accessToken())
                .accessExpiresAt(bundle.accessExpiresAt())
                .contextId(bundle.contextId())
                .updatedAt(now)
                .build();
        return sessionRepository.upsert(entity)
                .onErrorResume(ex -> {
                    log.error("[kernel-app-token] persistance de la session impossible "
                            + "(un redémarrage redemandera un MFA) : {}", ex.getMessage());
                    return Mono.empty();
                });
    }

    /** Charge la session persistée en mémoire. Faux si inutilisable. */
    private boolean restore(KernelAppSessionEntity saved) {
        if (saved.getRefreshToken() == null || saved.getRefreshToken().isBlank()) {
            return false;
        }
        if (saved.getRefreshExpiresAt() != null && !saved.getRefreshExpiresAt().isAfter(now())) {
            log.info("[kernel-app-token] session persistée expirée (refresh token échu le {})",
                    saved.getRefreshExpiresAt());
            return false;
        }
        synchronized (this) {
            refreshToken = saved.getRefreshToken();
            refreshExpiresAt = saved.getRefreshExpiresAt();
            accessToken = saved.getAccessToken();
            accessExpiresAt = saved.getAccessExpiresAt();
            contextId = saved.getContextId();
        }
        return true;
    }

    private synchronized void markError(String message) {
        lastError = message;
        log.warn("[kernel-app-token] {}", message);
        if (status == Status.MFA_REQUIRED) {
            return; // un mfaToken peut encore être en attente : on garde l'état
        }
        if (validToken(Duration.ZERO).isEmpty()) {
            status = Status.ERROR;
        }
    }

    // ------------------------------------------------------------------
    // Utilitaires
    // ------------------------------------------------------------------

    private Optional<String> validToken(Duration margin) {
        String token = accessToken;
        Instant expiry = accessExpiresAt;
        if (token != null && expiry != null && expiry.isAfter(now().plus(margin))) {
            return Optional.of(token);
        }
        return Optional.empty();
    }

    private Optional<ValidationException> checkUsable() {
        if (!kernelProperties.isIntegrationEnabled()) {
            return Optional.of(new ValidationException(
                    "KERNEL_DISABLED: l'intégration Kernel est désactivée (kernel.integration-enabled=false)."));
        }
        if (appGrantsMode()) {
            return Optional.of(new ValidationException(
                    "KERNEL_APP_GRANTS: Rental utilise les autorisations d'application des entreprises ; "
                            + "le compte de service n'est plus utilisé (kernel.app-grants-enabled=true)."));
        }
        return Optional.empty();
    }

    /** Mode autorisations d'application : le compte de service ne se connecte jamais. */
    private boolean appGrantsMode() {
        return kernelProperties.isAppGrantsEnabled();
    }

    private boolean credentialsConfigured() {
        String username = kernelProperties.getServiceAccountUsername();
        String password = kernelProperties.getServiceAccountPassword();
        return username != null && !username.isBlank() && password != null && !password.isBlank();
    }

    private Instant now() {
        return clock.instant();
    }

    /** Les jetons sont dans data.session.* (select-context) ou directement dans data.*. */
    private static JsonNode tokenNode(JsonNode data) {
        JsonNode session = data.path("session");
        if (session.isObject() && text(session, "accessToken") != null) {
            return session;
        }
        return data;
    }

    private TokenBundle buildBundle(JsonNode node, String ctxId) {
        String access = text(node, "accessToken");
        if (access == null) {
            return null;
        }
        Instant now = now();
        Instant accessExpiry = null;
        long accessTtl = firstPositiveLong(node, "accessExpiresInSeconds", "expiresInSeconds");
        if (accessTtl > 0) {
            accessExpiry = now.plusSeconds(accessTtl);
        } else {
            long exp = extractJwtExpiry(access);
            accessExpiry = exp > 0 ? Instant.ofEpochSecond(exp) : now.plus(DEFAULT_ACCESS_TTL);
        }
        Instant refreshExpiry = parseInstant(text(node, "refreshExpiresAt"));
        if (refreshExpiry == null) {
            long refreshTtl = firstPositiveLong(node, "refreshExpiresInSeconds");
            refreshExpiry = refreshTtl > 0 ? now.plusSeconds(refreshTtl) : null;
        }
        return new TokenBundle(access, accessExpiry, text(node, "refreshToken"), refreshExpiry, ctxId);
    }

    private static long firstPositiveLong(JsonNode node, String... fields) {
        for (String field : fields) {
            JsonNode value = node.path(field);
            if (value.canConvertToLong() && value.asLong() > 0) {
                return value.asLong();
            }
            if (value.isTextual()) {
                try {
                    long parsed = Long.parseLong(value.asText().trim());
                    if (parsed > 0) {
                        return parsed;
                    }
                } catch (NumberFormatException ignored) {
                    // champ non numérique : on essaie le suivant
                }
            }
        }
        return 0L;
    }

    private static Instant parseInstant(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(raw);
        } catch (Exception ignored) {
            // format avec offset (ex. 2026-12-16T10:00:00+01:00)
        }
        try {
            return OffsetDateTime.parse(raw).toInstant();
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return null;
        }
        String value = node.get(field).asText();
        return value == null || value.isBlank() ? null : value;
    }

    private JsonNode unwrap(JsonNode response) {
        if (response == null || response.isMissingNode() || response.isNull()) {
            return null;
        }
        if (response.has("success") && !response.get("success").asBoolean(true)) {
            log.warn("[kernel-app-token] erreur Kernel :{}", kernelMessage(response));
            return null;
        }
        JsonNode data = response.get("data");
        return data != null && !data.isNull() ? data : response;
    }

    /** Message d'erreur Kernel (errorCode + message), tronqué — ne contient pas de jeton. */
    private static String kernelMessage(JsonNode body) {
        if (body == null || !body.isObject()) {
            return "";
        }
        String code = text(body, "errorCode");
        String message = text(body, "message");
        if (code == null && message == null) {
            return "";
        }
        String joined = " — " + (code != null ? code : "") + (code != null && message != null ? ": " : "")
                + (message != null ? message : "");
        return joined.length() > 240 ? joined.substring(0, 240) + "…" : joined;
    }

    private Mono<KernelReply> postJson(String uri, Map<String, Object> body) {
        return kernelWebClient.post()
                .uri(uri)
                .headers(this::applyMachineHeaders)
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .bodyValue(body)
                .exchangeToMono(response -> response.bodyToMono(JsonNode.class)
                        .onErrorResume(ex -> Mono.empty())
                        .defaultIfEmpty(MissingNode.getInstance())
                        .map(json -> new KernelReply(response.statusCode().value(), json)));
    }

    private void applyMachineHeaders(HttpHeaders headers) {
        headers.set("X-Client-Id", kernelProperties.getClientId());
        headers.set("X-Api-Key", kernelProperties.getApiKey());
        headers.set("X-Tenant-Id", kernelProperties.getTenantId());
    }

    private static long extractJwtExpiry(String jwt) {
        String[] parts = jwt.split("\\.");
        if (parts.length < 2) {
            return 0L;
        }
        try {
            String json = new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
            int idx = json.indexOf("\"exp\"");
            if (idx < 0) {
                return 0L;
            }
            int colon = json.indexOf(':', idx);
            int end = colon + 1;
            while (end < json.length() && (Character.isDigit(json.charAt(end)) || json.charAt(end) == ' ')) {
                end++;
            }
            return Long.parseLong(json.substring(colon + 1, end).trim());
        } catch (Exception ex) {
            return 0L;
        }
    }

    private record KernelReply(int status, JsonNode body) {
        boolean is2xx() {
            return status >= 200 && status < 300;
        }
    }

    private record TokenBundle(String accessToken, Instant accessExpiresAt,
                               String refreshToken, Instant refreshExpiresAt, String contextId) {
        @Override
        public String toString() {
            return "TokenBundle[contextId=" + contextId + ", accessExpiresAt=" + accessExpiresAt
                    + ", refreshExpiresAt=" + refreshExpiresAt + "]";
        }
    }

    private sealed interface SelectOutcome permits Authenticated, MfaChallenge {
    }

    private record Authenticated(TokenBundle tokens) implements SelectOutcome {
    }

    private record MfaChallenge(String mfaToken, String contextId) implements SelectOutcome {
        @Override
        public String toString() {
            return "MfaChallenge[contextId=" + contextId + "]";
        }
    }
}
