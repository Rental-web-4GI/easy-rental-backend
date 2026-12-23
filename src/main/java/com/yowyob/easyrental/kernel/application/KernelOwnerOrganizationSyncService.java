package com.yowyob.easyrental.kernel.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.infrastructure.KernelResponseSupport;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelOrganizationAdapter;
import com.yowyob.easyrental.modules.agency.domain.AgencyEntity;
import com.yowyob.easyrental.modules.agency.domain.port.out.AgencyRepositoryPort;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.modules.subscription.domain.SubscriptionPlanEntity;
import com.yowyob.easyrental.modules.subscription.domain.port.in.SubscriptionUseCase;
import com.yowyob.easyrental.modules.subscription.domain.port.out.SubscriptionPlanRepositoryPort;
import com.yowyob.easyrental.shared.exception.ValidationException;
import com.yowyob.easyrental.shared.utils.PhoneNumbers;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Synchronise dans la base locale les organisations et agences qu'un propriétaire a créées
 * sur le portail Yowyob (tâche 2.3).
 *
 * <p>Appelé après l'obtention du jeton de l'espace du propriétaire :
 * {@code GET /api/organizations/my} puis, pour chaque organisation,
 * {@code GET /api/organizations/{id}/agencies}. Idempotent : organisations liées par
 * {@code kernel_organization_id}, agences par {@code kernel_agency_id}.</p>
 *
 * <p>Une organisation locale par propriétaire : le reste du backend lit l'organisation d'un
 * propriétaire avec {@code findByOwnerId} (un seul résultat attendu). Si le propriétaire a déjà
 * une organisation locale liée à une autre organisation Kernel, les organisations Kernel
 * supplémentaires sont ignorées (WARN).</p>
 *
 * <p>Une agence locale dont une modification n'a pas encore été poussée au Kernel
 * ({@code kernel_sync_pending}) n'est pas écrasée : l'envoi est retenté
 * (voir {@link KernelAgencyPushService}).</p>
 *
 * <p>La synchronisation ne fait jamais échouer la connexion : toute erreur est journalisée
 * (WARN, sans jeton ni corps de réponse) puis absorbée.</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class KernelOwnerOrganizationSyncService {

    private static final String FREE_PLAN = "FREE";
    /** Plan par défaut d'un freelance (limites d'un particulier) ; repli sur FREE s'il manque. */
    private static final String FREELANCE_FREE_PLAN = "FREELANCE_FREE";
    /** La connexion attend la synchro : on la borne (elle reprendra à la prochaine connexion). */
    static final Duration SYNC_TIMEOUT = Duration.ofSeconds(20);

    private final KernelOrganizationAdapter kernelOrganizationAdapter;
    private final OrganizationRepositoryPort organizationRepository;
    private final AgencyRepositoryPort agencyRepository;
    private final SubscriptionPlanRepositoryPort planRepository;
    private final SubscriptionUseCase subscriptionUseCase;
    private final KernelAgencyPushService kernelAgencyPushService;

    /**
     * Synchronise les organisations et agences du propriétaire.
     *
     * @param owner       utilisateur local (rôle ORGANIZATION)
     * @param accessToken jeton de l'espace du propriétaire
     * @param tenantId    tenant de l'espace (X-Tenant-Id des appels)
     * @return complète toujours sans erreur
     */
    public Mono<Void> syncOwnerOrganizations(UserEntity owner, String accessToken, String tenantId) {
        if (owner == null || owner.getId() == null || accessToken == null || accessToken.isBlank()) {
            return Mono.empty();
        }
        KernelRequestContext context = KernelRequestContext.builder()
                .bearerToken(Optional.of(accessToken))
                .tenantId(Optional.ofNullable(tenantId))
                .build();
        return kernelOrganizationAdapter.myOrganizations(context)
                .filter(kernelOrg -> belongsToSpace(kernelOrg, tenantId))
                // Séquentiel : la 2e organisation Kernel voit l'organisation locale créée pour la 1re.
                .concatMap(kernelOrg -> syncOrganization(owner, kernelOrg, tenantId, context)
                        .onErrorResume(ex -> {
                            log.warn("[kernel-owner-sync] organisation Kernel {} non synchronisée : {}",
                                    KernelResponseSupport.textOrNull(kernelOrg, "id"), describe(ex));
                            return Mono.empty();
                        }))
                .count()
                .doOnNext(count -> log.info("[kernel-owner-sync] propriétaire {} : {} organisation(s) synchronisée(s)",
                        owner.getId(), count))
                .then()
                .timeout(SYNC_TIMEOUT)
                .onErrorResume(ex -> {
                    log.warn("[kernel-owner-sync] synchronisation impossible pour le propriétaire {} : {}",
                            owner.getId(), describe(ex));
                    return Mono.empty();
                });
    }

    /**
     * Synchronise une organisation que Rental vient de créer pour le propriétaire (inscription) :
     * elle peut ne pas encore figurer dans {@code /api/organizations/my} (en attente de validation).
     * Même traitement que {@link #syncOwnerOrganizations} pour cette seule organisation.
     *
     * @param kernelOrg réponse de création ({@code id}, {@code shortName}, {@code governanceStatus}…)
     * @return l'organisation locale, ou vide si la synchronisation a échoué (WARN)
     */
    public Mono<OrganizationEntity> syncCreatedOrganization(
            UserEntity owner, JsonNode kernelOrg, String accessToken, String tenantId) {
        if (owner == null || owner.getId() == null || kernelOrg == null || accessToken == null) {
            return Mono.empty();
        }
        KernelRequestContext context = KernelRequestContext.builder()
                .bearerToken(Optional.of(accessToken))
                .tenantId(Optional.ofNullable(tenantId))
                .build();
        return syncOrganization(owner, kernelOrg, tenantId, context)
                .timeout(SYNC_TIMEOUT)
                .onErrorResume(ex -> {
                    log.warn("[kernel-owner-sync] organisation créée {} non synchronisée : {}",
                            KernelResponseSupport.textOrNull(kernelOrg, "id"), describe(ex));
                    return Mono.empty();
                });
    }

    /** Ignore une organisation d'un autre tenant (défense en profondeur). */
    private boolean belongsToSpace(JsonNode kernelOrg, String tenantId) {
        String orgTenant = KernelResponseSupport.textOrNull(kernelOrg, "tenantId");
        if (tenantId == null || orgTenant == null || orgTenant.equalsIgnoreCase(tenantId)) {
            return true;
        }
        log.warn("[kernel-owner-sync] organisation {} d'un autre tenant ignorée",
                KernelResponseSupport.textOrNull(kernelOrg, "id"));
        return false;
    }

    private Mono<OrganizationEntity> syncOrganization(
            UserEntity owner, JsonNode kernelOrg, String tenantId, KernelRequestContext context) {
        UUID kernelOrgId = parseUuid(KernelResponseSupport.textOrNull(kernelOrg, "id"));
        if (kernelOrgId == null) {
            return Mono.empty();
        }
        return upsertOrganization(owner, kernelOrg, kernelOrgId, parseUuid(tenantId))
                .flatMap(localOrg -> syncAgencies(localOrg, kernelOrgId, context));
    }

    private Mono<OrganizationEntity> upsertOrganization(
            UserEntity owner, JsonNode kernelOrg, UUID kernelOrgId, UUID tenantId) {
        return organizationRepository.findByKernelOrganizationId(kernelOrgId)
                .flatMap(existing -> {
                    applyKernelFields(existing, kernelOrg, kernelOrgId, tenantId);
                    return organizationRepository.save(existing);
                })
                .switchIfEmpty(Mono.defer(() -> organizationRepository.findByOwnerId(owner.getId())
                        .map(Optional::of)
                        .defaultIfEmpty(Optional.empty())
                        .flatMap(ownerOrg -> {
                            if (ownerOrg.isEmpty()) {
                                return createOrganization(owner, kernelOrg, kernelOrgId, tenantId);
                            }
                            OrganizationEntity local = ownerOrg.get();
                            if (local.getKernelOrganizationId() == null) {
                                // Organisation locale créée avant le portail : on la lie au lieu d'en créer une 2e.
                                applyKernelFields(local, kernelOrg, kernelOrgId, tenantId);
                                return organizationRepository.save(local);
                            }
                            log.warn("[kernel-owner-sync] le propriétaire {} a déjà une organisation locale liée"
                                    + " à {} : organisation Kernel {} ignorée"
                                    + " (une seule organisation locale par propriétaire)",
                                    owner.getId(), local.getKernelOrganizationId(), kernelOrgId);
                            return Mono.<OrganizationEntity>empty();
                        })));
    }

    private Mono<OrganizationEntity> createOrganization(
            UserEntity owner, JsonNode kernelOrg, UUID kernelOrgId, UUID tenantId) {
        return defaultPlan(owner)
                .flatMap(freePlan -> {
                    // Mêmes valeurs par défaut que KernelLocalOrganizationLinkService.createLocalFromKernel.
                    OrganizationEntity org = OrganizationEntity.builder()
                            .id(UUID.randomUUID())
                            .ownerId(owner.getId())
                            .name(fallbackName(owner))
                            .accountType(hasText(owner.getAccountType()) ? owner.getAccountType() : "COMPANY")
                            .country("CM")
                            .timezone("Africa/Douala")
                            .subscriptionPlanId(freePlan.getId())
                            .subscriptionAutoRenew(true)
                            .isVerified(false)
                            .isDriverBookingRequired(false)
                            .governanceStatus("APPROVED")
                            .isNewRecord(true)
                            .build();
                    applyKernelFields(org, kernelOrg, kernelOrgId, tenantId);
                    if (!hasText(org.getEmail())) {
                        org.setEmail(owner.getEmail());
                    }
                    return organizationRepository.save(Objects.requireNonNull(org))
                            .doOnNext(saved -> saved.setNewRecord(false))
                            .flatMap(saved -> subscriptionUseCase
                                    .createHistoryRecord(saved.getId(), planName(freePlan), null)
                                    .thenReturn(saved));
                })
                .doOnNext(saved -> log.info(
                        "[kernel-owner-sync] organisation locale {} créée pour l'organisation Kernel {}",
                        saved.getId(), kernelOrgId));
    }

    /**
     * Plan par défaut : le type déclaré à l'inscription (freelance / organisation) ne fait que
     * choisir ce plan, ce sont ses limites qui comptent.
     */
    private Mono<SubscriptionPlanEntity> defaultPlan(UserEntity owner) {
        Mono<SubscriptionPlanEntity> free = planRepository.findByName(FREE_PLAN)
                .switchIfEmpty(Mono.error(new ValidationException("Plan FREE not configured")));
        if (!"FREELANCE".equalsIgnoreCase(owner.getAccountType())) {
            return free;
        }
        return planRepository.findByName(FREELANCE_FREE_PLAN).switchIfEmpty(Mono.defer(() -> free));
    }

    private static String planName(SubscriptionPlanEntity plan) {
        return plan.getName() != null ? plan.getName() : FREE_PLAN;
    }

    /** Champs repris du Kernel : nom, gouvernance et logo ; l'email seulement s'il manque localement. */
    static void applyKernelFields(OrganizationEntity org, JsonNode kernelOrg, UUID kernelOrgId, UUID tenantId) {
        org.setKernelOrganizationId(kernelOrgId);
        if (tenantId != null) {
            org.setKernelTenantId(tenantId);
        }
        String name = firstText(kernelOrg, "shortName", "longName", "displayName", "legalName");
        if (name != null) {
            org.setName(name);
        }
        // Email de contact : le Kernel ne fait que l'initialiser (email du compte propriétaire à la création) ;
        // il se modifie ensuite dans « Paramètres de l'organisation » et n'est plus écrasé à la connexion.
        String email = firstText(kernelOrg, "email");
        if (email != null && !hasText(org.getEmail())) {
            org.setEmail(email);
        }
        String governance = firstText(kernelOrg, "governanceStatus");
        if (governance != null) {
            org.setGovernanceStatus(governance);
        }
        String logo = firstText(kernelOrg, "logoUri", "logoUrl");
        if (logo != null) {
            org.setLogoUrl(logo);
        }
    }

    // ------------------------------------------------------------------
    // Agences
    // ------------------------------------------------------------------

    private Mono<OrganizationEntity> syncAgencies(
            OrganizationEntity localOrg, UUID kernelOrgId, KernelRequestContext context) {
        return kernelOrganizationAdapter.listAgencies(kernelOrgId, context)
                .filter(node -> node.path("active").asBoolean(true))
                .collectList()
                .flatMap(kernelAgencies -> agencyRepository.findAllByOrganizationId(localOrg.getId())
                        .collectList()
                        .flatMap(localAgencies -> Flux.fromIterable(kernelAgencies)
                                .concatMap(node -> upsertAgency(localOrg.getId(), node, localAgencies,
                                        kernelOrgId, context))
                                .then(agencyRepository.countByOrganizationId(localOrg.getId()))))
                .flatMap(count -> {
                    localOrg.setCurrentAgencies(count.intValue());
                    return organizationRepository.save(localOrg);
                })
                .onErrorResume(ex -> {
                    log.warn("[kernel-owner-sync] agences de l'organisation Kernel {} non synchronisées : {}",
                            kernelOrgId, describe(ex));
                    return Mono.just(localOrg);
                })
                .defaultIfEmpty(localOrg);
    }

    private Mono<AgencyEntity> upsertAgency(UUID localOrgId, JsonNode node, List<AgencyEntity> localAgencies,
                                            UUID kernelOrgId, KernelRequestContext context) {
        UUID kernelAgencyId = parseUuid(KernelResponseSupport.textOrNull(node, "id"));
        if (kernelAgencyId == null) {
            return Mono.empty();
        }
        AgencyEntity pendingLocal = localAgencies.stream()
                .filter(local -> kernelAgencyId.equals(local.getKernelAgencyId()))
                .filter(local -> Boolean.TRUE.equals(local.getKernelSyncPending()))
                .findFirst()
                .orElse(null);
        if (pendingLocal != null) {
            // Modification locale plus récente pas encore poussée : on la renvoie (jeton de l'espace du
            // propriétaire) au lieu de recopier les champs du Kernel par-dessus.
            return kernelAgencyPushService.retryPending(kernelOrgId, pendingLocal, node, context);
        }
        AgencyEntity agency = localAgencies.stream()
                .filter(local -> kernelAgencyId.equals(local.getKernelAgencyId()))
                .findFirst()
                .orElseGet(() -> AgencyEntity.builder()
                        .id(UUID.randomUUID())
                        .organizationId(localOrgId)
                        .kernelAgencyId(kernelAgencyId)
                        .name("Agence")
                        .timezone("Africa/Douala")
                        .isNewRecord(true)
                        .build());
        applyKernelAgencyFields(agency, node);
        return agencyRepository.save(agency).doOnNext(saved -> saved.setNewRecord(false));
    }

    static void applyKernelAgencyFields(AgencyEntity agency, JsonNode node) {
        String name = firstText(node, "name", "code");
        if (name != null) {
            agency.setName(name);
        }
        String city = firstText(node, "city");
        if (city != null) {
            agency.setCity(city);
        }
        String phone = firstText(node, "phone");
        if (phone != null) {
            agency.setPhone(PhoneNumbers.toE164OrRaw(phone));
        }
        String email = firstText(node, "email");
        if (email != null) {
            agency.setEmail(email);
        }
        String address = firstText(node, "address");
        JsonNode location = node.path("location");
        if (location.isTextual() && hasText(location.asText())) {
            address = address != null ? address : location.asText();
        } else if (location.isObject()) {
            address = address != null ? address : firstText(location, "address", "label", "formattedAddress");
            if (location.path("latitude").isNumber() && location.path("longitude").isNumber()) {
                agency.setLatitude(location.path("latitude").asDouble());
                agency.setLongitude(location.path("longitude").asDouble());
            }
        }
        if (address != null) {
            agency.setAddress(address);
        }
        // Position au premier niveau (UpdateAgencyRequest) : reprise si renseignée, jamais vidée par la synchro.
        JsonNode lat = node.path("latitude");
        JsonNode lng = node.path("longitude");
        if (lat.isNumber() && lng.isNumber() && (lat.asDouble() != 0.0 || lng.asDouble() != 0.0)) {
            agency.setLatitude(lat.asDouble());
            agency.setLongitude(lng.asDouble());
        }
    }

    // ------------------------------------------------------------------
    // Utilitaires
    // ------------------------------------------------------------------

    private static String firstText(JsonNode node, String... fields) {
        for (String field : fields) {
            String value = KernelResponseSupport.textOrNull(node, field);
            if (hasText(value)) {
                return value.trim();
            }
        }
        return null;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String fallbackName(UserEntity owner) {
        return hasText(owner.getFullname()) ? owner.getFullname().trim() : owner.getEmail();
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    /** Type et message court de l'erreur : les messages Kernel ne contiennent ni jeton ni corps complet. */
    private static String describe(Throwable ex) {
        String message = ex.getMessage() != null ? ex.getMessage() : "";
        if (message.length() > 200) {
            message = message.substring(0, 200) + "…";
        }
        return ex.getClass().getSimpleName() + (message.isEmpty() ? "" : " — " + message);
    }
}
