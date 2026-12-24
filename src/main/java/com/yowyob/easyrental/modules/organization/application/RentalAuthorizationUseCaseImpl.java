package com.yowyob.easyrental.modules.organization.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.domain.KernelSessionExpiredException;
import com.yowyob.easyrental.kernel.infrastructure.KernelContextHolder;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelApplicationGrantAdapter;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelApplicationGrantAdapter.ApplicationGrant;
import com.yowyob.easyrental.kernel.security.KernelAuthenticationToken;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.domain.port.in.RentalAuthorizationUseCase;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.modules.organization.dto.RentalAuthorizationDTO;
import com.yowyob.easyrental.shared.exception.HttpStatusException;
import com.yowyob.easyrental.shared.exception.ValidationException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * Autorisation d'application Kernel donnée à Rental par le propriétaire de l'organisation.
 *
 * <p>Autoriser / retirer passe par la session Kernel du propriétaire (contexte de la requête).
 * La lecture vérifie l'état auprès du Kernel ({@code GET /api/application-grants/mine}, clé seule)
 * sans jamais échouer s'il est injoignable : l'état local est alors renvoyé.</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RentalAuthorizationUseCaseImpl implements RentalAuthorizationUseCase {

    public static final String STATUS_GRANTED = "GRANTED";
    public static final String STATUS_REVOKED = "REVOKED";
    public static final String STATUS_NOT_GRANTED = "NOT_GRANTED";

    /** Permissions demandées par défaut à l'entreprise. */
    public static final List<String> DEFAULT_PERMISSIONS = List.of(
            "resources:write",
            "organizations:read",
            "organizations:write",
            "third-parties:read",
            "third-parties:write");

    private static final int MAX_PERMISSIONS = 50;
    private static final int MAX_PERMISSION_LENGTH = 100;

    private final OrganizationRepositoryPort organizationRepository;
    private final UserRepositoryPort userRepository;
    private final KernelApplicationGrantAdapter grantAdapter;
    private final KernelClientProperties kernelProperties;

    @Override
    public Mono<RentalAuthorizationDTO> getAuthorization(UUID organizationId) {
        return findOwnedOrganization(organizationId)
                .flatMap(org -> {
                    if (org.getKernelOrganizationId() == null || !kernelProperties.isIntegrationEnabled()) {
                        return Mono.just(org);
                    }
                    return grantAdapter.mine().collectList()
                            .flatMap(grants -> reconcile(org, grants))
                            .onErrorResume(ex -> {
                                log.warn("[rental-authorization] vérification Kernel impossible pour {} : {}",
                                        org.getId(), ex.getMessage());
                                return Mono.just(org);
                            });
                })
                .map(this::toDto);
    }

    @Override
    public Mono<RentalAuthorizationDTO> grant(UUID organizationId, List<String> permissions) {
        List<String> requested;
        try {
            requested = sanitize(permissions);
        } catch (ValidationException ex) {
            return Mono.error(ex);
        }
        return findOwnedOrganization(organizationId)
                .flatMap(this::requireKernelLinked)
                .flatMap(org -> ownerKernelContext()
                        .flatMap(ctx -> grantAdapter.grant(org.getKernelOrganizationId(), requested, ctx))
                        .map(Optional::of)
                        .defaultIfEmpty(Optional.empty())
                        .onErrorMap(ValidationException.class, RentalAuthorizationUseCaseImpl::mapKernelError)
                        .flatMap(reply -> {
                            List<String> granted = reply.map(RentalAuthorizationUseCaseImpl::grantedPermissions)
                                    .filter(list -> !list.isEmpty())
                                    .orElse(requested);
                            org.setKernelAppGrantStatus(STATUS_GRANTED);
                            org.setKernelAppGrantedAt(LocalDateTime.now());
                            org.setKernelAppGrantPermissions(String.join(",", granted));
                            org.setNewRecord(false);
                            return organizationRepository.save(org);
                        }))
                .map(this::toDto);
    }

    @Override
    public Mono<RentalAuthorizationDTO> revoke(UUID organizationId) {
        return findOwnedOrganization(organizationId)
                .flatMap(this::requireKernelLinked)
                .flatMap(org -> ownerKernelContext()
                        .flatMap(ctx -> grantAdapter.revoke(org.getKernelOrganizationId(), ctx))
                        .onErrorResume(ValidationException.class, ex -> isNotFound(ex)
                                ? Mono.empty() // déjà retirée côté Kernel
                                : Mono.error(mapKernelError(ex)))
                        .then(Mono.defer(() -> {
                            org.setKernelAppGrantStatus(STATUS_REVOKED);
                            org.setKernelAppGrantPermissions(null);
                            org.setNewRecord(false);
                            return organizationRepository.save(org);
                        })))
                .map(this::toDto);
    }

    // ------------------------------------------------------------------ état

    /** Aligne l'état local sur la liste du Kernel. */
    private Mono<OrganizationEntity> reconcile(OrganizationEntity org, List<ApplicationGrant> grants) {
        Optional<ApplicationGrant> kernelGrant = grants.stream()
                .filter(grant -> org.getKernelOrganizationId().equals(grant.organizationId()))
                .findFirst();
        String status = org.getKernelAppGrantStatus();
        boolean changed = false;
        if (kernelGrant.isPresent()) {
            if (!STATUS_GRANTED.equals(status)) {
                org.setKernelAppGrantStatus(STATUS_GRANTED);
                if (org.getKernelAppGrantedAt() == null || STATUS_REVOKED.equals(status)) {
                    org.setKernelAppGrantedAt(LocalDateTime.now());
                }
                changed = true;
            }
            List<String> kernelPermissions = kernelGrant.get().permissions();
            String joined = String.join(",", kernelPermissions);
            if (!kernelPermissions.isEmpty() && !joined.equals(org.getKernelAppGrantPermissions())) {
                org.setKernelAppGrantPermissions(joined);
                changed = true;
            }
        } else if (STATUS_GRANTED.equals(status)) {
            // Retirée ailleurs (portail Yowyob) : l'entreprise n'est plus dans la liste.
            org.setKernelAppGrantStatus(STATUS_REVOKED);
            changed = true;
        }
        if (!changed) {
            return Mono.just(org);
        }
        org.setNewRecord(false);
        return organizationRepository.save(org);
    }

    private RentalAuthorizationDTO toDto(OrganizationEntity org) {
        String status = org.getKernelAppGrantStatus() != null ? org.getKernelAppGrantStatus() : STATUS_NOT_GRANTED;
        return new RentalAuthorizationDTO(
                status,
                org.getKernelAppGrantedAt(),
                splitPermissions(org.getKernelAppGrantPermissions()),
                DEFAULT_PERMISSIONS,
                org.getKernelOrganizationId() != null);
    }

    private static List<String> splitPermissions(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(permission -> !permission.isEmpty())
                .toList();
    }

    private static List<String> grantedPermissions(JsonNode reply) {
        JsonNode node = reply.path("permissions");
        List<String> values = new ArrayList<>();
        if (node.isArray()) {
            node.forEach(item -> {
                if (item.isTextual() && !item.asText().isBlank()) {
                    values.add(item.asText());
                }
            });
        }
        return values;
    }

    static List<String> sanitize(List<String> permissions) {
        if (permissions == null || permissions.isEmpty()) {
            return DEFAULT_PERMISSIONS;
        }
        List<String> values = new ArrayList<>();
        for (String permission : permissions) {
            if (permission == null || permission.isBlank()) {
                continue;
            }
            String value = permission.trim();
            if (value.length() > MAX_PERMISSION_LENGTH || value.contains(",")) {
                throw new ValidationException("Permission invalide : " + value);
            }
            if (!values.contains(value)) {
                values.add(value);
            }
        }
        if (values.size() > MAX_PERMISSIONS) {
            throw new ValidationException("Trop de permissions demandées.");
        }
        return values.isEmpty() ? DEFAULT_PERMISSIONS : List.copyOf(values);
    }

    // ------------------------------------------------------------------ garde-fous

    private Mono<OrganizationEntity> requireKernelLinked(OrganizationEntity org) {
        if (org.getKernelOrganizationId() == null) {
            return Mono.error(new HttpStatusException(HttpStatus.CONFLICT,
                    "Votre organisation n'est pas encore reliée à une entreprise Yowyob : "
                            + "terminez d'abord la création de l'entreprise."));
        }
        if (!kernelProperties.isIntegrationEnabled()) {
            return Mono.error(new HttpStatusException(HttpStatus.CONFLICT,
                    "La connexion à Yowyob est désactivée sur ce serveur."));
        }
        return Mono.just(org);
    }

    /** Session Kernel du propriétaire (jeton de son espace) : obligatoire pour autoriser / retirer. */
    private static Mono<KernelRequestContext> ownerKernelContext() {
        return KernelContextHolder.current()
                .flatMap(ctx -> ctx.bearerToken().isPresent()
                        ? Mono.just(ctx.toBuilder().userSession(true).build())
                        : Mono.error(new KernelSessionExpiredException()));
    }

    /** Erreur Kernel → 403 (droit manquant), 401 (session), 503 (injoignable), sinon 400 ; message conservé. */
    static Throwable mapKernelError(ValidationException ex) {
        String message = ex.getMessage() != null ? ex.getMessage() : "KERNEL_ERROR";
        String code = message.contains(":") ? message.substring(0, message.indexOf(':')).trim() : message;
        String upper = code.toUpperCase(Locale.ROOT);
        if (upper.startsWith("KERNEL_UNAVAILABLE")) {
            return new HttpStatusException(HttpStatus.SERVICE_UNAVAILABLE, message);
        }
        if (upper.equals("HTTP_401") || upper.equals("UNAUTHORIZED") || upper.contains("TOKEN")) {
            return new KernelSessionExpiredException();
        }
        if (upper.equals("HTTP_403") || upper.contains("FORBIDDEN") || upper.contains("ACCESS_DENIED")
                || upper.contains("PERMISSION") || upper.startsWith("APPLICATION_GRANT")) {
            return new HttpStatusException(HttpStatus.FORBIDDEN, message);
        }
        return ex;
    }

    private static boolean isNotFound(ValidationException ex) {
        String message = ex.getMessage() != null ? ex.getMessage().toUpperCase(Locale.ROOT) : "";
        return message.startsWith("HTTP_404") || message.startsWith("NOT_FOUND")
                || message.startsWith("APPLICATION_GRANT_NOT_FOUND") || message.startsWith("RESOURCE_NOT_FOUND");
    }

    /** Organisation {@code id} si l'utilisateur connecté en est le propriétaire ; 403 sinon. */
    private Mono<OrganizationEntity> findOwnedOrganization(UUID id) {
        return ReactiveSecurityContextHolder.getContext()
                .flatMap(ctx -> resolveCurrentUser(ctx.getAuthentication()))
                .switchIfEmpty(Mono.error(() -> new HttpStatusException(HttpStatus.UNAUTHORIZED,
                        "Utilisateur non authentifié.")))
                .flatMap(user -> organizationRepository.findById(id)
                        .switchIfEmpty(Mono.error(() -> new HttpStatusException(HttpStatus.NOT_FOUND,
                                "Organisation introuvable.")))
                        .flatMap(org -> user.getId() != null && user.getId().equals(org.getOwnerId())
                                ? Mono.just(org)
                                : Mono.error(new HttpStatusException(HttpStatus.FORBIDDEN,
                                        "Seul le propriétaire de l'organisation peut gérer l'accès de Rental."))));
    }

    private Mono<UserEntity> resolveCurrentUser(Authentication authentication) {
        if (authentication == null) {
            return Mono.empty();
        }
        if (authentication instanceof KernelAuthenticationToken kernelAuth) {
            try {
                return userRepository.findByKernelUserId(UUID.fromString(kernelAuth.getClaims().subject()));
            } catch (IllegalArgumentException ex) {
                return Mono.empty();
            }
        }
        return userRepository.findByEmail(authentication.getName());
    }
}
