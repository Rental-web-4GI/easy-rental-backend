package com.yowyob.easyrental.modules.onboarding.application;

import com.yowyob.easyrental.kernel.application.KernelOrganizationBootstrapService;
import com.yowyob.easyrental.kernel.application.KernelOwnerOrganizationSyncService;
import com.yowyob.easyrental.kernel.application.KernelOwnerSpaceService;
import com.yowyob.easyrental.kernel.application.KernelOwnerSpaceService.SpaceLogin;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.modules.onboarding.domain.KernelCallException;
import com.yowyob.easyrental.modules.onboarding.domain.OrganizationCreationResult;
import com.yowyob.easyrental.modules.onboarding.domain.OwnerKind;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.CreatedOrganization;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.Session;
import com.yowyob.easyrental.modules.onboarding.dto.OnboardingOrganizationRequest;
import com.yowyob.easyrental.modules.onboarding.dto.OnboardingOrganizationSummary;
import com.yowyob.easyrental.modules.onboarding.dto.OrganizationCreationResponse;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.shared.exception.ValidationException;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Étape « Organisation » de l'inscription du propriétaire.
 *
 * <ol>
 *   <li>Profil business actor du tenant <b>système</b> (jamais de second profil dans l'espace).</li>
 *   <li>Entrée dans l'espace du propriétaire : jeton d'espace déjà en session, sinon
 *       discover-contexts (mot de passe) → s'il n'y a pas d'espace, {@code POST /api/auth/me/spaces}
 *       (nom = nom de l'organisation) → select-context (sans MFA tant qu'il n'a pas d'organisation).</li>
 *   <li>{@code POST /api/organizations} (recette du portail : service COMOPS).</li>
 *   <li>Souscription des services par défaut, jeton d'espace en session, synchronisation locale.</li>
 * </ol>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OwnerOrganizationOnboardingService {

    static final String ORGANIZATION_SERVICE = "COMOPS";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private final OwnerOnboardingKernelPort kernelPort;
    private final OwnerKernelSessions sessions;
    private final KernelOwnerSpaceService ownerSpaceService;
    private final KernelOrganizationBootstrapService bootstrapService;
    private final KernelOwnerOrganizationSyncService syncService;
    private final OrganizationRepositoryPort organizationRepository;
    private final UserRepositoryPort userRepository;
    private final KernelClientProperties kernelProperties;
    private final OwnerOrganizationProfileFiller profileFiller;
    private final Set<String> inProgress = ConcurrentHashMap.newKeySet();

    /** Crée l'organisation du propriétaire (idempotent si elle existe déjà). */
    public Mono<OrganizationCreationResponse> create(UserEntity user, OnboardingOrganizationRequest request) {
        String name = request != null && request.name() != null ? request.name().trim().replaceAll("\\s+", " ") : "";
        if (name.length() < 2 || name.length() > 100) {
            return Mono.error(OnboardingErrors.of(HttpStatus.BAD_REQUEST,
                    "Le nom de l'organisation est obligatoire (2 à 100 caractères)."));
        }
        String password = request.password();
        String city = request.city() != null && !request.city().isBlank()
                ? request.city().trim().replaceAll("\\s+", " ")
                : null;
        if (city != null && city.length() > 100) {
            return Mono.error(OnboardingErrors.of(HttpStatus.BAD_REQUEST,
                    "Le nom de la ville est trop long (100 caractères au plus)."));
        }
        return organizationRepository.findByOwnerId(user.getId())
                .filter(org -> org.getKernelOrganizationId() != null)
                .map(org -> response(OrganizationCreationResult.fromGovernance(org.getGovernanceStatus()),
                        OnboardingStatusAssembler.summary(org)))
                .switchIfEmpty(Mono.defer(() -> guarded(user, name, password, city)));
    }

    private Mono<OrganizationCreationResponse> guarded(UserEntity user, String name, String password,
                                                       String city) {
        String key = user.getEmail().toLowerCase(Locale.ROOT);
        if (!inProgress.add(key)) {
            return Mono.error(OnboardingErrors.of(HttpStatus.CONFLICT,
                    "La création de votre organisation est déjà en cours."));
        }
        return businessActorId(user)
                .flatMap(actorId -> enterSpace(user, name, password)
                        .flatMap(space -> createInSpace(user, name, actorId, space, city)))
                .doFinally(signal -> inProgress.remove(key));
    }

    // ------------------------------------------------------------------ profil business actor

    /** Id du profil business actor du tenant système (local, sinon lu au Kernel puis mémorisé). */
    Mono<String> businessActorId(UserEntity user) {
        if (user.getKernelBusinessActorId() != null) {
            return Mono.just(user.getKernelBusinessActorId().toString());
        }
        Mono<String> missing = Mono.error(OnboardingErrors.of(HttpStatus.CONFLICT,
                "Complétez d'abord votre profil professionnel."));
        return sessions.system(user.getEmail())
                .flatMap(system -> system.isEmpty()
                        ? Mono.<String>empty()
                        : kernelPort.myBusinessActor(system.get())
                                .flatMap(profile -> Mono.justOrEmpty(profile.map(p -> p.id())))
                                .onErrorMap(ex -> OnboardingErrors.map(ex, Map.of())))
                .flatMap(id -> rememberBusinessActor(user, id).thenReturn(id))
                .switchIfEmpty(missing);
    }

    private Mono<UserEntity> rememberBusinessActor(UserEntity user, String id) {
        try {
            user.setKernelBusinessActorId(UUID.fromString(id));
        } catch (IllegalArgumentException ex) {
            return Mono.just(user);
        }
        return userRepository.save(user).defaultIfEmpty(user);
    }

    // ------------------------------------------------------------------ espace

    private Mono<Session> enterSpace(UserEntity user, String name, String password) {
        Optional<Session> current = sessions.space(user.getEmail());
        if (current.isPresent()) {
            return Mono.just(current.get());
        }
        if (password == null || password.isBlank()) {
            return Mono.error(OnboardingErrors.of(HttpStatus.PRECONDITION_REQUIRED,
                    "Confirmez votre mot de passe Yowyob pour créer votre organisation."));
        }
        String principal = user.getKernelPrincipal();
        if (principal == null || principal.isBlank() || principal.contains("@")) {
            return Mono.error(OnboardingErrors.of(HttpStatus.CONFLICT,
                    "Identifiant Yowyob inconnu : reconnectez-vous avec votre identifiant (prenom.nom)."));
        }
        return openSpace(principal, password, user.getEmail())
                .flatMap(space -> space.isPresent()
                        ? Mono.just(space.get())
                        : createSpaceAndEnter(user, name, principal, password))
                .doOnNext(space -> sessions.rememberSpace(user.getEmail(), space));
    }

    private Mono<Session> createSpaceAndEnter(UserEntity user, String name, String principal, String password) {
        return sessions.system(user.getEmail())
                .flatMap(system -> system.isEmpty()
                        ? Mono.error(OnboardingErrors.sessionExpired())
                        : kernelPort.createSpace(system.get(), name)
                                .onErrorMap(ex -> OnboardingErrors.map(ex, Map.of())))
                .flatMap(created -> {
                    log.info("[owner-onboarding] espace Yowyob créé (tenant {})", created.tenantId());
                    if (created.accessToken() != null && created.tenantId() != null) {
                        return Mono.just(new Session(created.accessToken(), created.refreshToken(),
                                created.tenantId()));
                    }
                    return openSpace(principal, password, user.getEmail())
                            .flatMap(space -> space.isPresent()
                                    ? Mono.just(space.get())
                                    : Mono.error(OnboardingErrors.of(HttpStatus.SERVICE_UNAVAILABLE,
                                            "Votre espace Yowyob a été créé mais n'est pas encore disponible. "
                                                    + "Réessayez dans quelques instants.")));
                });
    }

    /** discover-contexts → SHARED_SPACE → select-context ; vide s'il n'y a pas d'espace. */
    private Mono<Optional<Session>> openSpace(String principal, String password, String email) {
        return ownerSpaceService.openOwnerSpace(principal, password, email)
                .onErrorMap(OwnerOrganizationOnboardingService::mapSpaceError)
                .flatMap(login -> toSession(login));
    }

    private static Mono<Optional<Session>> toSession(SpaceLogin login) {
        switch (login.outcome()) {
            case AUTHENTICATED:
                return Mono.just(Optional.of(new Session(login.result().accessToken(),
                        login.result().refreshToken(), login.tenantId())));
            case MFA_REQUIRED:
                return Mono.error(OnboardingErrors.of(HttpStatus.CONFLICT,
                        "Votre espace Yowyob demande un code de vérification : déconnectez-vous, reconnectez-vous, "
                                + "puis reprenez la création de l'organisation."));
            default:
                return Mono.just(Optional.empty());
        }
    }

    static Throwable mapSpaceError(Throwable ex) {
        String message = ex.getMessage() != null ? ex.getMessage() : "";
        if (ex instanceof ValidationException
                && (message.contains("HTTP 401") || message.contains("HTTP 400") || message.contains("HTTP 403"))) {
            return OnboardingErrors.of(HttpStatus.BAD_REQUEST, "Mot de passe incorrect.");
        }
        return OnboardingErrors.of(HttpStatus.SERVICE_UNAVAILABLE, OnboardingErrors.UNAVAILABLE);
    }

    // ------------------------------------------------------------------ organisation

    private Mono<OrganizationCreationResponse> createInSpace(UserEntity user, String name, String actorId,
                                                             Session space, String city) {
        return kernelPort.createOrganization(space, payload(user, name, actorId))
                .onErrorResume(KernelCallException.class, ex -> isCodeConflict(ex)
                        ? kernelPort.createOrganization(space, payload(user, name, actorId))
                        : Mono.error(ex))
                .map(Optional::of)
                .onErrorResume(KernelCallException.class, ex -> {
                    if (ex.httpStatus() != 0 && ex.httpStatus() != 401
                            && OrganizationCreationResult.isPortalRefusal(ex.httpStatus(), ex.errorCode())) {
                        log.warn("[owner-onboarding] création d'organisation refusée par l'API (HTTP {} {}) : portail",
                                ex.httpStatus(), ex.errorCode());
                        return Mono.just(Optional.empty());
                    }
                    return Mono.error(OnboardingErrors.map(ex, Map.of()));
                })
                .flatMap(created -> created.isPresent()
                        ? afterCreation(user, name, created.get(), space, city)
                        : Mono.just(response(OrganizationCreationResult.PORTAL_REQUIRED, null)));
    }

    private static boolean isCodeConflict(KernelCallException ex) {
        return ex.httpStatus() == 409
                && !ex.errorCodeContains("BUSINESS_ACTOR")
                && ex.errorCodeContains("CODE", "DUPLICATE", "ALREADY_EXISTS");
    }

    Map<String, Object> payload(UserEntity user, String name, String actorId) {
        Map<String, Object> payload = new HashMap<>();
        payload.put("businessActorId", actorId);
        payload.put("code", organizationCode(name));
        payload.put("service", ORGANIZATION_SERVICE);
        payload.put("shortName", name);
        payload.put("longName", name);
        payload.put("isIndividualBusiness", OwnerKind.fromAccountType(user.getAccountType()) == OwnerKind.FREELANCE);
        payload.put("email", user.getEmail());
        return payload;
    }

    /** Slug MAJUSCULE du nom (20 caractères max) + suffixe aléatoire court. */
    static String organizationCode(String name) {
        String slug = Normalizer.normalize(name == null ? "" : name, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toUpperCase(Locale.ROOT)
                .replaceAll("[^A-Z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        if (slug.length() > 20) {
            slug = slug.substring(0, 20).replaceAll("-+$", "");
        }
        if (slug.isEmpty()) {
            slug = "ORG";
        }
        StringBuilder suffix = new StringBuilder(4);
        for (int i = 0; i < 4; i++) {
            suffix.append(CODE_ALPHABET.charAt(RANDOM.nextInt(CODE_ALPHABET.length())));
        }
        return slug + "-" + suffix;
    }

    private Mono<OrganizationCreationResponse> afterCreation(UserEntity user, String name, CreatedOrganization created,
                                                             Session space, String city) {
        OrganizationCreationResult result = OrganizationCreationResult.fromGovernance(created.governanceStatus());
        log.info("[owner-onboarding] organisation Kernel {} créée ({}) pour le propriétaire {}",
                created.id(), created.governanceStatus(), user.getId());
        UUID kernelOrgId = UUID.fromString(created.id());
        KernelRequestContext context = KernelRequestContext.builder()
                .bearerToken(Optional.of(space.accessToken()))
                .tenantId(Optional.ofNullable(space.tenantId()))
                .build();
        OnboardingOrganizationSummary fallback = new OnboardingOrganizationSummary(
                kernelOrgId, name, null, created.governanceStatus());
        return bootstrapService.subscribeDefaultServices(kernelOrgId, context)
                .onErrorResume(ex -> Mono.empty())
                .then(syncService.syncCreatedOrganization(user, created.raw(), space.accessToken(), space.tenantId()))
                .then(organizationRepository.findByKernelOrganizationId(kernelOrgId))
                // NIU, RCCM, adresse (profil Yowyob) et ville du siège recopiés dans la fiche Rental.
                .flatMap(org -> profileFiller.fill(user, org, city))
                .map(OnboardingStatusAssembler::summary)
                .defaultIfEmpty(fallback)
                .map(summary -> response(result, summary));
    }

    private OrganizationCreationResponse response(OrganizationCreationResult result,
                                                  OnboardingOrganizationSummary organization) {
        return new OrganizationCreationResponse(result.name(),
                result == OrganizationCreationResult.PORTAL_REQUIRED ? null : organization,
                kernelProperties.getPortalUrl());
    }
}
