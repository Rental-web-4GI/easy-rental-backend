package com.yowyob.easyrental.kernel.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.yowyob.easyrental.kernel.domain.KernelAuthClaims;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelAuthAdapter;
import com.yowyob.easyrental.kernel.infrastructure.KernelResponseSupport;
import com.yowyob.easyrental.kernel.security.KernelJwtValidator;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Synchronizes local user records with kernel identities.
 *
 * @author Easy Rental Team
 * @since 2026-06-26
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KernelUserMappingService {

    private static final Duration PROFILE_TIMEOUT = Duration.ofSeconds(10);

    private final UserRepositoryPort userRepository;
    private final KernelJwtValidator kernelJwtValidator;
    private final KernelAuthAdapter kernelAuthAdapter;

    public Mono<UserEntity> syncFromKernelLogin(String loginEmail, String accessToken) {
        return kernelJwtValidator.validate(accessToken)
                .flatMap(claims -> upsertUser(loginEmail, claims, null)
                        .flatMap(user -> completeNamesIfMissing(user, claims, accessToken)));
    }

    public Mono<UserEntity> syncFromAccessToken(String accessToken) {
        return kernelJwtValidator.validate(accessToken)
                .flatMap(claims -> syncFromClaims(claims, accessToken));
    }

    public Mono<UserEntity> syncFromKernelUser(JsonNode kernelUser, String accessToken) {
        return kernelJwtValidator.validate(accessToken)
                .flatMap(claims -> {
                    String email = KernelResponseSupport.textOrNull(kernelUser, "email");
                    if (email == null) {
                        email = claims.principal();
                    }
                    return upsertUser(email, claims, kernelUser);
                });
    }

    public Mono<UserEntity> syncFromClaims(KernelAuthClaims claims, String accessToken) {
        return upsertUser(claims.principal(), claims, null)
                .flatMap(user -> completeNamesIfMissing(user, claims, accessToken));
    }

    /**
     * Le JWT Kernel ne porte ni prénom ni nom : à la création, le compte local reçoit l'email à la place.
     * Si le prénom est vide ou ressemble à un email, on lit le profil Yowyob ({@code GET /api/users/me}).
     * Un nom déjà saisi dans Rental n'est jamais écrasé. Échec silencieux : la connexion n'en dépend pas.
     */
    Mono<UserEntity> completeNamesIfMissing(UserEntity user, KernelAuthClaims claims, String accessToken) {
        if (!needsName(user) || accessToken == null || accessToken.isBlank()) {
            return Mono.just(user);
        }
        KernelRequestContext context = KernelRequestContext.builder()
                .bearerToken(Optional.of(accessToken))
                .tenantId(claims.tenantId().map(UUID::toString))
                .build();
        return kernelAuthAdapter.getCurrentUser(context)
                .timeout(PROFILE_TIMEOUT)
                .flatMap(profile -> {
                    JsonNode node = profile.has("data") ? profile.get("data") : profile;
                    // Garde-fou : le client HTTP peut relayer un 401 avec le jeton du compte de service ;
                    // on n'applique que le profil de CET utilisateur.
                    String profileId = KernelResponseSupport.textOrNull(node, "id");
                    if (profileId == null || !profileId.equals(claims.subject())) {
                        return Mono.just(user);
                    }
                    String first = KernelResponseSupport.textOrNull(node, "firstName");
                    String last = KernelResponseSupport.textOrNull(node, "lastName");
                    if (first == null && last == null) {
                        return Mono.just(user);
                    }
                    user.setFirstname(first != null ? first : "");
                    user.setLastname(last != null ? last : "");
                    user.setFullname(((first != null ? first : "") + " " + (last != null ? last : "")).trim());
                    return userRepository.save(user);
                })
                .defaultIfEmpty(user)
                .onErrorResume(ex -> {
                    log.warn("[kernel-user] profil Yowyob illisible pour l'utilisateur {} : {}",
                            user.getId(), ex.getClass().getSimpleName());
                    return Mono.just(user);
                });
    }

    static boolean needsName(UserEntity user) {
        String first = user.getFirstname();
        return first == null || first.isBlank() || first.contains("@");
    }

    private Mono<UserEntity> upsertUser(String email, KernelAuthClaims claims, JsonNode kernelUser) {
        return userRepository.findByEmail(email)
                .switchIfEmpty(findByKernelUserId(claims))
                .flatMap(existing -> updateExisting(existing, claims, kernelUser, email))
                .switchIfEmpty(Mono.defer(() -> createNew(email, claims, kernelUser)));
    }

    private Mono<UserEntity> findByKernelUserId(KernelAuthClaims claims) {
        if (claims.subject() == null) {
            return Mono.empty();
        }
        try {
            return userRepository.findByKernelUserId(UUID.fromString(claims.subject()));
        } catch (IllegalArgumentException ex) {
            return Mono.empty();
        }
    }

    private Mono<UserEntity> updateExisting(
            UserEntity user, KernelAuthClaims claims, JsonNode kernelUser, String email) {
        String previousRole = user.getRole();
        applyKernelFields(user, claims, kernelUser, email);
        if ("ORGANIZATION".equals(previousRole) && "CLIENT".equals(user.getRole())) {
            user.setRole("ORGANIZATION");
        }
        return userRepository.save(user);
    }

    private Mono<UserEntity> createNew(String email, KernelAuthClaims claims, JsonNode kernelUser) {
        UserEntity user = UserEntity.builder()
                .id(UUID.randomUUID())
                .email(email)
                .firstname(readName(kernelUser, "firstName", email))
                .lastname(readName(kernelUser, "lastName", ""))
                .fullname(readName(kernelUser, "firstName", email) + " " + readName(kernelUser, "lastName", ""))
                .role(resolveRole(claims))
                .password(null)
                .isNewRecord(true)
                .build();
        applyKernelFields(user, claims, kernelUser, email);
        // Après l'INSERT, l'entité redevient « existante » : une sauvegarde suivante du même objet doit
        // faire un UPDATE (sinon clé primaire en double à la première connexion d'un propriétaire).
        return userRepository.save(Objects.requireNonNull(user))
                .map(saved -> {
                    saved.setNewRecord(false);
                    return saved;
                });
    }

    private void applyKernelFields(
            UserEntity user, KernelAuthClaims claims, JsonNode kernelUser, String email) {
        claims.tenantId();
        claims.subject();
        if (claims.subject() != null) {
            try {
                user.setKernelUserId(UUID.fromString(claims.subject()));
            } catch (IllegalArgumentException ignored) {
                // keep existing mapping
            }
        }
        claims.actorId().ifPresent(user::setKernelActorId);
        user.setRole(resolveRole(claims));
        if (email != null && !email.isBlank()) {
            user.setEmail(email);
        }
        // Backfill hiredAt pour les anciens comptes qui n'ont pas de date d'inscription
        if (user.getHiredAt() == null) {
            user.setHiredAt(java.time.LocalDateTime.now());
        }
        if (kernelUser != null) {
            String first = KernelResponseSupport.textOrNull(kernelUser, "firstName");
            String last = KernelResponseSupport.textOrNull(kernelUser, "lastName");
            if (first != null) {
                user.setFirstname(first);
            }
            if (last != null) {
                user.setLastname(last);
            }
            if (first != null || last != null) {
                user.setFullname((first != null ? first : "") + " " + (last != null ? last : ""));
            }
        }
    }

    private String resolveRole(KernelAuthClaims claims) {
        if (com.yowyob.easyrental.kernel.security.KernelPermissionMapper.isOrganizationOwner(claims)
                || com.yowyob.easyrental.kernel.security.KernelPermissionMapper.isOrganizationOwnerCandidate(claims)) {
            return "ORGANIZATION";
        }
        if (com.yowyob.easyrental.kernel.security.KernelPermissionMapper.isAgencyStaff(claims)) {
            return "STAFF";
        }
        if (claims.roles().stream().anyMatch(r -> r.equalsIgnoreCase("ADMIN"))) {
            return "ADMIN";
        }
        return "CLIENT";
    }

    private String readName(JsonNode node, String field, String fallback) {
        if (node == null) {
            return fallback;
        }
        String value = KernelResponseSupport.textOrNull(node, field);
        return value != null ? value : fallback;
    }
}
