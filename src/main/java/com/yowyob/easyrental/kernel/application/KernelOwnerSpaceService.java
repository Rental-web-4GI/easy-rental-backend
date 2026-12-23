package com.yowyob.easyrental.kernel.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.yowyob.easyrental.kernel.infrastructure.KernelResponseSupport;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelAuthAdapter;
import com.yowyob.easyrental.kernel.infrastructure.dto.KernelLoginResult;
import com.yowyob.easyrental.shared.exception.ValidationException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Connexion d'un propriétaire d'organisation dans <b>son espace</b> Yowyob (tâche 2.2).
 *
 * <p>Le propriétaire crée son espace, son organisation et ses agences sur le portail Yowyob.
 * Pour agir sur ces données, Rental a besoin d'un jeton émis pour le tenant de cet espace :</p>
 * <ol>
 *   <li>{@code discover-contexts} (nom d'utilisateur Kernel + mot de passe, sans MFA) ;</li>
 *   <li>choix du contexte {@code kind=SHARED_SPACE} ;</li>
 *   <li>{@code select-context} avec {@code X-Tenant-Id} = tenant de l'espace → jeton, ou
 *       HTTP 202 {@code CONFIRM_MFA} (cas normal d'un propriétaire) ;</li>
 *   <li>en cas de MFA, le tenant de l'espace est mémorisé côté serveur (5 min) sous le
 *       {@code mfaToken} : la confirmation doit porter le même {@code X-Tenant-Id}. Rien de
 *       tout cela n'est renvoyé au navigateur.</li>
 * </ol>
 *
 * <p>Aucun jeton, mot de passe, selectionToken ni mfaToken n'est journalisé.</p>
 */
@Service
@Slf4j
public class KernelOwnerSpaceService {

    /** Durée de vie d'un mfaToken côté Kernel ({@code expiresInSeconds = 300}). */
    static final Duration PENDING_MFA_TTL = Duration.ofMinutes(5);
    static final String SHARED_SPACE = "SHARED_SPACE";

    /** Issue de l'ouverture de l'espace. */
    public enum Outcome {
        /** Aucun contexte SHARED_SPACE : le propriétaire n'a pas encore créé son organisation sur le portail. */
        NO_SPACE,
        /** Un code MFA a été envoyé par email : il faut appeler {@link #confirmMfa}. */
        MFA_REQUIRED,
        /** Jeton de l'espace obtenu. */
        AUTHENTICATED
    }

    /**
     * Résultat d'ouverture de l'espace.
     *
     * @param outcome  issue
     * @param result   réponse Kernel (jeton ou défi MFA), {@code null} si {@link Outcome#NO_SPACE}
     * @param tenantId tenant de l'espace choisi, {@code null} si {@link Outcome#NO_SPACE}
     */
    public record SpaceLogin(Outcome outcome, KernelLoginResult result, String tenantId) {

        static SpaceLogin noSpace() {
            return new SpaceLogin(Outcome.NO_SPACE, null, null);
        }

        @Override
        public String toString() {
            return "SpaceLogin[outcome=" + outcome + ", tenantId=" + tenantId + "]";
        }
    }

    /**
     * MFA en attente pour un espace.
     *
     * @param tenantId   tenant de l'espace (X-Tenant-Id de la confirmation)
     * @param loginEmail email local du propriétaire s'il est connu au moment de la connexion
     * @param expiresAt  fin de validité
     */
    public record PendingSpaceMfa(String tenantId, String loginEmail, Instant expiresAt) {
    }

    private final KernelAuthAdapter kernelAuthAdapter;
    private final Clock clock;
    private final Map<String, PendingSpaceMfa> pendingMfa = new ConcurrentHashMap<>();

    @Autowired
    public KernelOwnerSpaceService(KernelAuthAdapter kernelAuthAdapter) {
        this(kernelAuthAdapter, Clock.systemUTC());
    }

    KernelOwnerSpaceService(KernelAuthAdapter kernelAuthAdapter, Clock clock) {
        this.kernelAuthAdapter = kernelAuthAdapter;
        this.clock = clock;
    }

    /**
     * Ouvre l'espace du propriétaire : discover-contexts → contexte SHARED_SPACE → select-context.
     *
     * @param principal  nom d'utilisateur Kernel (pas l'email)
     * @param password   mot de passe saisi
     * @param loginEmail email local du propriétaire (pour la synchronisation après MFA), peut être null
     */
    public Mono<SpaceLogin> openOwnerSpace(String principal, String password, String loginEmail) {
        return kernelAuthAdapter.discoverContexts(principal, password)
                .flatMap(data -> {
                    String selectionToken = KernelResponseSupport.textOrNull(data, "selectionToken");
                    Optional<JsonNode> space = chooseSharedSpace(data.path("contexts"));
                    if (space.isEmpty()) {
                        log.info("[kernel-owner-space] aucun contexte SHARED_SPACE : connexion simple");
                        return Mono.just(SpaceLogin.noSpace());
                    }
                    String contextId = KernelResponseSupport.textOrNull(space.get(), "contextId");
                    String tenantId = KernelResponseSupport.textOrNull(space.get(), "tenantId");
                    if (selectionToken == null || contextId == null || tenantId == null) {
                        return Mono.error(new ValidationException(
                                "KERNEL_DISCOVER_FAILED: contexte SHARED_SPACE incomplet "
                                        + "(selectionToken, contextId ou tenantId manquant)"));
                    }
                    return kernelAuthAdapter.selectContext(selectionToken, contextId, tenantId)
                            .map(result -> onSelected(result, tenantId, loginEmail));
                });
    }

    private SpaceLogin onSelected(KernelLoginResult result, String tenantId, String loginEmail) {
        if (!result.mfaRequired()) {
            log.info("[kernel-owner-space] espace ouvert sans MFA (tenant {})", tenantId);
            return new SpaceLogin(Outcome.AUTHENTICATED, result, tenantId);
        }
        if (result.mfaToken() == null) {
            throw new ValidationException("KERNEL_SELECT_CONTEXT_FAILED: étape MFA demandée sans mfaToken");
        }
        purgeExpired();
        pendingMfa.put(result.mfaToken(),
                new PendingSpaceMfa(tenantId, loginEmail, clock.instant().plus(PENDING_MFA_TTL)));
        log.info("[kernel-owner-space] MFA requis pour l'espace (tenant {}), code envoyé par {}",
                tenantId, result.mfaChannel());
        return new SpaceLogin(Outcome.MFA_REQUIRED, result, tenantId);
    }

    /**
     * Premier contexte {@code kind=SHARED_SPACE}. Le champ {@code organizations} du contexte
     * n'est pas fiable (souvent vide) : on ne s'en sert pas.
     */
    static Optional<JsonNode> chooseSharedSpace(JsonNode contexts) {
        if (contexts == null || !contexts.isArray()) {
            return Optional.empty();
        }
        JsonNode chosen = null;
        int count = 0;
        for (JsonNode ctx : contexts) {
            if (SHARED_SPACE.equalsIgnoreCase(ctx.path("kind").asText(""))) {
                count++;
                if (chosen == null) {
                    chosen = ctx;
                }
            }
        }
        if (count > 1) {
            // TODO(kernel 2.2) : laisser le propriétaire choisir son espace quand il en a plusieurs
            // (renvoyer la liste au front puis select-context sur le contexte choisi).
            log.warn("[kernel-owner-space] {} espaces SHARED_SPACE : le premier est utilisé (label={})",
                    count, chosen.path("label").asText("?"));
        }
        return Optional.ofNullable(chosen);
    }

    /** MFA d'espace en attente pour ce mfaToken (non expiré), sans le consommer. */
    public Optional<PendingSpaceMfa> pendingMfa(String mfaToken) {
        if (mfaToken == null || mfaToken.isBlank()) {
            return Optional.empty();
        }
        PendingSpaceMfa pending = pendingMfa.get(mfaToken);
        if (pending == null) {
            return Optional.empty();
        }
        if (!pending.expiresAt().isAfter(clock.instant())) {
            pendingMfa.remove(mfaToken);
            return Optional.empty();
        }
        return Optional.of(pending);
    }

    /**
     * Confirme le code MFA d'un espace avec le {@code X-Tenant-Id} mémorisé. Le défi n'est retiré
     * qu'en cas de succès (un code mal saisi peut être corrigé tant que le mfaToken est valide).
     */
    public Mono<KernelLoginResult> confirmMfa(String mfaToken, String code, PendingSpaceMfa pending) {
        return kernelAuthAdapter.confirmMfa(mfaToken, code, pending.tenantId())
                .doOnSuccess(result -> pendingMfa.remove(mfaToken));
    }

    private void purgeExpired() {
        Instant now = clock.instant();
        pendingMfa.values().removeIf(pending -> !pending.expiresAt().isAfter(now));
    }
}
