package com.yowyob.easyrental.modules.agency.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.yowyob.easyrental.kernel.application.KernelAgencyPushService;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.infrastructure.KernelContextHolder;
import com.yowyob.easyrental.kernel.infrastructure.KernelResponseSupport;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelOrganizationAdapter;
import com.yowyob.easyrental.modules.agency.domain.AgencyEntity;
import com.yowyob.easyrental.modules.agency.dto.AgencyRequestDTO;
import com.yowyob.easyrental.modules.agency.dto.AgencyResponseDTO;
import com.yowyob.easyrental.modules.agency.mapper.AgencyMapper;
import com.yowyob.easyrental.modules.agency.domain.port.out.AgencyRepositoryPort;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.modules.subscription.domain.port.out.SubscriptionPlanRepositoryPort;
import com.yowyob.easyrental.shared.events.AuditEvent;
import com.yowyob.easyrental.shared.utils.PhoneNumbers;
import com.yowyob.easyrental.modules.agency.domain.port.in.AgencyUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AgencyUseCaseImpl implements AgencyUseCase {

    private final AgencyRepositoryPort agencyRepository;
    private final OrganizationRepositoryPort organizationRepository;
    private final SubscriptionPlanRepositoryPort planRepository;
    private final AgencyMapper agencyMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final KernelClientProperties kernelProperties;
    private final KernelOrganizationAdapter kernelOrganizationAdapter;
    private final com.yowyob.easyrental.modules.rating.domain.port.in.RatingUseCase ratingUseCase;
    private final KernelAgencyPushService kernelAgencyPushService;

    /** Libellé du champ dans les messages d'erreur de téléphone. */
    private static final String PHONE_LABEL = "Téléphone de l'agence";

    @Transactional
    public Mono<AgencyResponseDTO> createAgency(UUID orgId, AgencyRequestDTO rawRequest) {
        // Téléphone d'agence : mobile ou fixe camerounais, enregistré en E.164 (400 si invalide).
        return Mono.fromCallable(() -> {
                    String phone = PhoneNumbers.normalizeOptional(rawRequest.phone(), PhoneNumbers.Kind.CM,
                            PHONE_LABEL);
                    return Objects.equals(phone, rawRequest.phone()) ? rawRequest : rawRequest.withPhone(phone);
                })
            .flatMap(request -> createAgencyNormalized(orgId, request));
    }

    private Mono<AgencyResponseDTO> createAgencyNormalized(UUID orgId, AgencyRequestDTO request) {
        return organizationRepository.findById(Objects.requireNonNull(orgId))
            .switchIfEmpty(Mono.error(new RuntimeException("Organisation non trouvée")))
            .flatMap(org -> {
                if (kernelProperties.isIntegrationEnabled() && org.getKernelOrganizationId() != null) {
                    return createAgencyViaKernel(org, request);
                }
                return createAgencyLocal(org, orgId, request);
            })
            .doOnSuccess(a -> eventPublisher.publishEvent(new AuditEvent("CREATE_AGENCY", "AGENCY",
                    "Agence créée : " + a.getName())))
            .map(agencyMapper::toDto);
    }

    private Mono<AgencyEntity> createAgencyViaKernel(
            com.yowyob.easyrental.modules.organization.domain.OrganizationEntity org,
            AgencyRequestDTO request) {
        return KernelContextHolder.current()
                .flatMap(ctx -> kernelOrganizationAdapter
                        .createAgency(org.getKernelOrganizationId(), buildKernelAgencyPayload(request), ctx))
                .flatMap(kernelNode -> planRepository.findById(Objects.requireNonNull(org.getSubscriptionPlanId()))
                        .flatMap(plan -> {
                            if (org.getCurrentAgencies() >= plan.getMaxAgencies()) {
                                return Mono.error(new RuntimeException(
                                        "Quota d'agences atteint pour votre plan (" + plan.getName() + ")"));
                            }
                            String kernelAgencyIdText = KernelResponseSupport.textOrNull(kernelNode, "id");
                            if (kernelAgencyIdText == null) {
                                return Mono.error(new RuntimeException(
                                        "Kernel agency creation did not return an agency id"));
                            }
                            UUID kernelAgencyId = UUID.fromString(kernelAgencyIdText);
                            AgencyEntity agency = buildAgencyEntity(org.getId(), request);
                            agency.setKernelAgencyId(kernelAgencyId);
                            applyKernelAgencyFields(agency, kernelNode);
                            return agencyRepository.save(Objects.requireNonNull(agency))
                                    .flatMap(savedAgency -> {
                                        org.setCurrentAgencies(org.getCurrentAgencies() + 1);
                                        return organizationRepository.save(org).thenReturn(savedAgency);
                                    });
                        }));
    }

    private Map<String, Object> buildKernelAgencyPayload(AgencyRequestDTO request) {
        Map<String, Object> payload = new HashMap<>();
        String name = request.name();
        payload.put("code", "AG-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
        payload.put("name", name);
        payload.put("shortName", name);
        payload.put("longName", name);
        payload.put("agencyType", "BRANCH");
        payload.put("isHeadquarter", false);
        payload.put("active", true);
        if (request.description() != null) {
            payload.put("description", request.description());
        }
        if (hasText(request.address())) {
            payload.put("address", request.address());
            // Nom du champ adresse dans CreateAgencyRequest.
            payload.put("location", request.address());
        }
        if (request.city() != null) {
            payload.put("city", request.city());
        }
        payload.put("country", request.country() != null ? request.country() : "CM");
        // Email facultatif : une chaîne vide n'est pas envoyée au Kernel.
        if (hasText(request.phone())) {
            payload.put("phone", request.phone());
        }
        if (hasText(request.email())) {
            payload.put("email", request.email());
        }
        return payload;
    }

    private void applyKernelAgencyFields(AgencyEntity agency, JsonNode kernelNode) {
        String kernelName = KernelResponseSupport.textOrNull(kernelNode, "name");
        if (kernelName != null) {
            agency.setName(kernelName);
        }
        String address = KernelResponseSupport.textOrNull(kernelNode, "address");
        if (address != null) {
            agency.setAddress(address);
        }
        String city = KernelResponseSupport.textOrNull(kernelNode, "city");
        if (city != null) {
            agency.setCity(city);
        }
        String country = KernelResponseSupport.textOrNull(kernelNode, "country");
        if (country != null) {
            agency.setCountry(country);
        }
        String phone = KernelResponseSupport.textOrNull(kernelNode, "phone");
        if (phone != null) {
            agency.setPhone(PhoneNumbers.toE164OrRaw(phone));
        }
        String email = KernelResponseSupport.textOrNull(kernelNode, "email");
        if (email != null) {
            agency.setEmail(email);
        }
    }

    private Mono<AgencyEntity> createAgencyLocal(
            com.yowyob.easyrental.modules.organization.domain.OrganizationEntity org,
            UUID orgId,
            AgencyRequestDTO request) {
        return planRepository.findById(Objects.requireNonNull(org.getSubscriptionPlanId()))
                .flatMap(plan -> {
                    if (org.getCurrentAgencies() >= plan.getMaxAgencies()) {
                        return Mono.error(new RuntimeException(
                                "Quota d'agences atteint pour votre plan (" + plan.getName() + ")"));
                    }
                    AgencyEntity agency = buildAgencyEntity(orgId, request);
                    return agencyRepository.save(Objects.requireNonNull(agency))
                            .flatMap(savedAgency -> {
                                org.setCurrentAgencies(org.getCurrentAgencies() + 1);
                                return organizationRepository.save(org).thenReturn(savedAgency);
                            });
                });
    }

    private AgencyEntity buildAgencyEntity(UUID orgId, AgencyRequestDTO request) {
        return AgencyEntity.builder()
                .id(UUID.randomUUID())
                .organizationId(orgId)
                .name(request.name())
                .description(request.description())
                .address(request.address())
                .city(request.city())
                .country(request.country() != null ? request.country() : "CM")
                .postalCode(request.postalCode())
                .region(request.region())
                .phone(request.phone())
                .email(request.email())
                .managerId(request.managerId())
                .latitude(request.latitude())
                .longitude(request.longitude())
                .geofenceRadius(request.geofenceRadius() != null ? request.geofenceRadius() : 500.0)
                .is24Hours(request.is24Hours() != null ? request.is24Hours() : false)
                .timezone(request.timezone() != null ? request.timezone() : "Africa/Douala")
                .workingHours(request.workingHours())
                .allowOnlineBooking(request.allowOnlineBooking() != null ? request.allowOnlineBooking() : true)
                .depositPercentage(request.depositPercentage() != null ? request.depositPercentage() : 0.0)
                .logoUrl(request.logoUrl())
                .primaryColor(request.primaryColor())
                .secondaryColor(request.secondaryColor())
                .isNewRecord(true)
                .build();
    }

    public Mono<Boolean> canAddResource(UUID orgId, String resourceType) {
        return organizationRepository.findById(Objects.requireNonNull(orgId))
            .flatMap(org -> planRepository.findById(Objects.requireNonNull(org.getSubscriptionPlanId()))
                .map(plan -> {
                    return switch (resourceType.toUpperCase()) {
                        case "VEHICLE" -> org.getCurrentVehicles() < plan.getMaxVehicles();
                        case "DRIVER" -> org.getCurrentDrivers() < plan.getMaxDrivers();
                        case "USER" -> org.getCurrentUsers() < plan.getMaxUsers();
                        default -> false;
                    };
                }));
    }

    public Flux<AgencyResponseDTO> getAgenciesByOrg(UUID orgId) {
        return organizationRepository.findById(Objects.requireNonNull(orgId))
                .flatMapMany(org -> {
                    if (kernelProperties.isIntegrationEnabled() && org.getKernelOrganizationId() != null) {
                        return syncAgenciesFromKernel(org)
                                .thenMany(agencyRepository.findAllByOrganizationId(orgId));
                    }
                    return agencyRepository.findAllByOrganizationId(orgId);
                })
                .map(agencyMapper::toDto);
    }

    private Mono<Void> syncAgenciesFromKernel(
            com.yowyob.easyrental.modules.organization.domain.OrganizationEntity org) {
        return KernelContextHolder.current()
                .flatMap(ctx -> kernelOrganizationAdapter.listAgencies(org.getKernelOrganizationId(), ctx)
                        .filter(this::isKernelAgencyActive)
                        .collectList()
                        .flatMap(kernelAgencies -> agencyRepository.findAllByOrganizationId(org.getId())
                                .collectList()
                                .flatMap(localAgencies -> planRepository
                                        .findById(Objects.requireNonNull(org.getSubscriptionPlanId()))
                                        .flatMap(plan -> {
                                            List<Mono<AgencyEntity>> upserts = kernelAgencies.stream()
                                                    .map(kernelNode -> upsertAgencyFromKernel(
                                                            org,
                                                            kernelNode,
                                                            localAgencies,
                                                            plan.getMaxAgencies()))
                                                    .toList();
                                            Mono<Void> upsertChain = upserts.isEmpty()
                                                    ? Mono.empty()
                                                    : Flux.mergeSequential(upserts).then();
                                            return upsertChain
                                                    .then(agencyRepository.countByOrganizationId(org.getId()))
                                                    .flatMap(count -> {
                                                        org.setCurrentAgencies(count.intValue());
                                                        return organizationRepository.save(org);
                                                    })
                                                    .then();
                                        }))))
                .onErrorResume(ex -> Mono.empty());
    }

    private boolean isKernelAgencyActive(JsonNode kernelNode) {
        if (!kernelNode.has("active")) {
            return true;
        }
        return kernelNode.path("active").asBoolean(true);
    }

    private Mono<AgencyEntity> upsertAgencyFromKernel(
            com.yowyob.easyrental.modules.organization.domain.OrganizationEntity org,
            JsonNode kernelNode, List<AgencyEntity> localAgencies, Integer maxAgencies) {
        UUID orgId = org.getId();
        String kernelAgencyIdText = KernelResponseSupport.textOrNull(kernelNode, "id");
        if (kernelAgencyIdText == null) {
            return Mono.empty();
        }
        UUID kernelAgencyId = UUID.fromString(kernelAgencyIdText);
        AgencyEntity existing = localAgencies.stream()
                .filter(agency -> kernelAgencyId.equals(agency.getKernelAgencyId()))
                .findFirst()
                .orElse(null);
        if (existing != null) {
            if (Boolean.TRUE.equals(existing.getKernelSyncPending())) {
                // Modification locale plus récente pas encore poussée : on la renvoie au lieu de l'écraser.
                return kernelAgencyPushService.retryPending(org, existing, kernelNode);
            }
            applyKernelAgencyFields(existing, kernelNode);
            return agencyRepository.save(existing);
        }
        return agencyRepository.countByOrganizationId(orgId)
                .flatMap(currentCount -> {
                    if (maxAgencies != null && currentCount >= maxAgencies) {
                        return Mono.empty();
                    }
                    AgencyEntity created = AgencyEntity.builder()
                            .id(UUID.randomUUID())
                            .organizationId(orgId)
                            .kernelAgencyId(kernelAgencyId)
                            .isNewRecord(true)
                            .build();
                    applyKernelAgencyFields(created, kernelNode);
                    String name = KernelResponseSupport.textOrNull(kernelNode, "name");
                    if (name != null) {
                        created.setName(name);
                    }
                    return agencyRepository.save(created);
                });
    }

    public Flux<AgencyResponseDTO> getAllAgencies() {
        return agencyRepository.findCatalogAgencies().flatMap(this::toCatalogDto, 16);
    }

    /**
     * Comme {@link #toDtoWithAccountType} mais EXCLUT du catalogue les agences dont
     * l'organisation est suspendue (cascade R3) — elles disparaissent de la marketplace.
     */
    private Mono<AgencyResponseDTO> toCatalogDto(AgencyEntity agency) {
        if (agency.getOrganizationId() == null) {
            return toDtoWithAccountType(agency);
        }
        return organizationRepository.findById(agency.getOrganizationId())
                .map(org -> "SUSPENDED".equalsIgnoreCase(org.getStatus()))
                .defaultIfEmpty(false)
                .flatMap(suspended -> suspended ? Mono.empty() : toDtoWithAccountType(agency));
    }

    public Mono<AgencyResponseDTO> getAgency(UUID id) {
        return agencyRepository.findById(Objects.requireNonNull(id))
                .flatMap(this::toDtoWithAccountType)
                .switchIfEmpty(Mono.error(new RuntimeException("Agence non trouvée")));
    }

    // NOUVEAU : Service de recherche d'agences
    public Flux<AgencyResponseDTO> searchAgencies(String keyword, String city) {
        return agencyRepository.searchAgencies(
                keyword != null && !keyword.isBlank() ? keyword : null,
                city != null && !city.isBlank() ? city : null
        ).flatMap(this::toCatalogDto, 16);
    }

    private Mono<AgencyResponseDTO> toDtoWithAccountType(AgencyEntity agency) {
        Mono<Optional<OrganizationEntity>> orgMono = agency.getOrganizationId() == null
                ? Mono.just(Optional.empty())
                : organizationRepository.findById(agency.getOrganizationId())
                        .map(Optional::of)
                        .defaultIfEmpty(Optional.empty());
        Mono<com.yowyob.easyrental.modules.rating.dto.RatingStatsDTO> statsMono =
                ratingUseCase.getStatsForTarget("AGENCY", agency.getId())
                        .onErrorReturn(new com.yowyob.easyrental.modules.rating.dto.RatingStatsDTO(
                                0.0, 0L, java.util.Map.of()));
        return Mono.zip(orgMono, statsMono)
                .map(t -> {
                    OrganizationEntity org = t.getT1().orElse(null);
                    // Agence sans email propre : on affiche l'email de contact de l'organisation
                    // (jamais l'email personnel du manager). Valeur d'affichage seulement, non enregistrée.
                    if (isBlank(agency.getEmail()) && org != null && !isBlank(org.getEmail())) {
                        agency.setEmail(org.getEmail());
                    }
                    // Même principe pour le logo : celui de l'organisation à défaut de logo d'agence.
                    if (isBlank(agency.getLogoUrl()) && org != null && !isBlank(org.getLogoUrl())) {
                        agency.setLogoUrl(org.getLogoUrl());
                    }
                    String accountType = org == null || isBlank(org.getAccountType()) ? null : org.getAccountType();
                    return agencyMapper.toDto(
                            agency,
                            accountType,
                            t.getT2().average(),
                            t.getT2().count());
                });
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    @Transactional
    public Mono<AgencyResponseDTO> updateAgency(UUID id, AgencyRequestDTO request) {
        return agencyRepository.findById(Objects.requireNonNull(id))
            .switchIfEmpty(Mono.error(new RuntimeException("Agence non trouvée avec l'ID : " + id)))
                .flatMap(existing -> {
                    if(request.name() != null) {
                        existing.setName(request.name());
                    }
                    if(request.address() != null) {
                        existing.setAddress(request.address());
                    }
                    if(request.city() != null) {
                        existing.setCity(request.city());
                    }
                    if(request.phone() != null) {
                        // Revalidé seulement s'il change : une ancienne valeur en base ne bloque pas la fiche.
                        existing.setPhone(PhoneNumbers.normalizeUpdate(request.phone(), existing.getPhone(),
                                PhoneNumbers.Kind.CM, PHONE_LABEL));
                    }
                    if(request.email() != null) {
                        existing.setEmail(request.email());
                    }
                    if(request.description() != null) {
                        existing.setDescription(request.description());
                    }
                    if(request.postalCode() != null) {
                        existing.setPostalCode(request.postalCode());
                    }
                    if(request.region() != null) {
                        existing.setRegion(request.region());
                    }
                    if(request.managerId() != null) {
                        existing.setManagerId(request.managerId());
                    }
                    if(request.latitude() != null) {
                        existing.setLatitude(request.latitude());
                    }
                    if(request.longitude() != null) {
                        existing.setLongitude(request.longitude());
                    }
                    if(request.geofenceRadius() != null) {
                        existing.setGeofenceRadius(request.geofenceRadius());
                    }
                    if(request.is24Hours() != null) {
                        existing.setIs24Hours(request.is24Hours());
                    }
                    if(request.timezone() != null) {
                        existing.setTimezone(request.timezone());
                    }
                    if(request.workingHours() != null) {
                        existing.setWorkingHours(request.workingHours());
                    }
                    if(request.allowOnlineBooking() != null) {
                        existing.setAllowOnlineBooking(request.allowOnlineBooking());
                    }
                    if(request.depositPercentage() != null) {
                        existing.setDepositPercentage(request.depositPercentage());
                    }
                    if(request.logoUrl() != null) {
                        existing.setLogoUrl(request.logoUrl());
                    }
                    if(request.primaryColor() != null) {
                        existing.setPrimaryColor(request.primaryColor());
                    }
                    if(request.secondaryColor() != null) {
                        existing.setSecondaryColor(request.secondaryColor());
                    }
                    boolean linkedToKernel = kernelProperties.isIntegrationEnabled()
                            && existing.getKernelAgencyId() != null;
                    if (linkedToKernel) {
                        // En attente jusqu'au succès de l'envoi : la synchro ne doit pas l'écraser entre-temps.
                        existing.setKernelSyncPending(true);
                    }
                    return agencyRepository.save(Objects.requireNonNull(existing))
                            .flatMap(saved -> linkedToKernel ? pushUpdateToKernel(saved) : Mono.just(saved));
                })
                .doOnSuccess(updated -> eventPublisher.publishEvent(
                        new AuditEvent("UPDATE_AGENCY", "AGENCY", "Updated agency: " + updated.getName())
                ))
                .map(agencyMapper::toDto);
    }

    /** Envoie au Kernel la modification d'une agence liée ; un échec la laisse en attente (jamais d'erreur). */
    private Mono<AgencyEntity> pushUpdateToKernel(AgencyEntity saved) {
        if (saved.getOrganizationId() == null) {
            return Mono.just(saved);
        }
        return organizationRepository.findById(saved.getOrganizationId())
                .flatMap(org -> kernelAgencyPushService.pushLocalUpdate(org, saved))
                .defaultIfEmpty(saved);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    public Mono<Void> deleteAgency(UUID id) {
        return agencyRepository.findById(Objects.requireNonNull(id))
                .flatMap(agency -> agencyRepository.deleteById(id)
                        .then(organizationRepository.findById(agency.getOrganizationId()))
                        .flatMap(org -> agencyRepository.countByOrganizationId(org.getId())
                                .flatMap(count -> {
                                    org.setCurrentAgencies(count.intValue());
                                    return organizationRepository.save(org);
                                }))
                        .then())
                .doOnSuccess(v -> eventPublisher.publishEvent(
                        new AuditEvent("DELETE_AGENCY", "AGENCY", "Deleted agency ID: " + id)
                ));
    }
}
