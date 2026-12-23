package com.yowyob.easyrental.modules.organization.application;

import com.yowyob.easyrental.modules.agency.domain.port.out.AgencyRepositoryPort;
import com.yowyob.easyrental.modules.media.domain.MediaEntity;
import com.yowyob.easyrental.modules.media.domain.port.in.MediaUseCase;
import com.yowyob.easyrental.modules.organization.dto.OrgResponseDTO;
import com.yowyob.easyrental.modules.organization.dto.OrgUpdateDTO;
import com.yowyob.easyrental.modules.organization.dto.OrgUserResponseDTO;
import com.yowyob.easyrental.modules.organization.mapper.OrgMapper;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.modules.subscription.domain.port.in.SubscriptionUseCase;
import com.yowyob.easyrental.shared.enums.PaymentMethod;
import com.yowyob.easyrental.modules.subscription.dto.SubscriptionResponseDTO;
import com.yowyob.easyrental.modules.subscription.domain.port.out.SubscriptionPlanRepositoryPort;
import com.yowyob.easyrental.kernel.application.KernelLocalOrganizationLinkService;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.infrastructure.KernelContextHolder;
import com.yowyob.easyrental.kernel.infrastructure.KernelResponseSupport;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelOrganizationAdapter;
import com.yowyob.easyrental.kernel.security.KernelAuthenticationToken;
import com.yowyob.easyrental.modules.audit.domain.port.in.AuditUseCase;
import com.yowyob.easyrental.shared.exception.HttpStatusException;
import com.yowyob.easyrental.shared.exception.ValidationException;
import com.yowyob.easyrental.shared.utils.PhoneNumbers;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.domain.port.in.OrganizationUseCase;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OrganizationUseCaseImpl implements OrganizationUseCase {

    /** Libellé du champ dans les messages d'erreur de téléphone. */
    private static final String ORG_PHONE_LABEL = "Téléphone de l'organisation";
    /** Mode Kernel, aucune organisation Yowyob liée : elle se crée depuis l'assistant d'inscription. */
    static final String ONBOARDING_WIZARD_REQUIRED = "ONBOARDING_WIZARD_REQUIRED: aucune organisation Yowyob "
            + "n'est liée à votre compte. Créez-la depuis l'assistant d'inscription (étape « Organisation »), "
            + "puis complétez ici le profil local.";

    private final OrganizationRepositoryPort organizationRepository;
    private final SubscriptionPlanRepositoryPort planRepository;
    private final OrgMapper orgMapper;
    private final MediaUseCase mediaService;
    private final UserRepositoryPort userRepository;
    private final SubscriptionUseCase subscriptionUseCase;
    private final KernelClientProperties kernelProperties;
    private final KernelOrganizationAdapter kernelOrganizationAdapter;
    private final KernelLocalOrganizationLinkService kernelLocalOrganizationLinkService;
    private final AgencyRepositoryPort agencyRepositoryPort;
    private final AuditUseCase auditUseCase;

    public Mono<OrgResponseDTO> getOrganization(UUID id) {
        return organizationRepository.findById(id)
                .map(orgMapper::toDto)
                .switchIfEmpty(Mono.error(new RuntimeException("Organization not found")));
    }

    public Flux<OrgResponseDTO> getAllOrganizations() {
        return organizationRepository.findAll().map(orgMapper::toDto);
    }

    /**
     * « Paramètres de l'organisation » ({@code PUT /api/org/{id}}) : réservé au propriétaire. Mise à jour
     * partielle : un champ absent n'est pas modifié ; une chaîne vide efface un champ facultatif
     * (description, site, adresse, région, code postal, logo, RCCM, NIU). Nom, ville, email et téléphone
     * vides sont ignorés (jamais effacés).
     */
    @Transactional
    public Mono<OrgResponseDTO> updateOrganization(UUID id, OrgUpdateDTO request) {
        return findOwnedOrganization(id)
                .flatMap(org -> {
                    OrganizationRequestValidator.validate(request, org);
                    // Mêmes règles que l'onboarding, y compris le réglage « chauffeur obligatoire ».
                    applyUpdateFields(org, request, true);
                    return organizationRepository.save(org);
                })
                .map(orgMapper::toDto);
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
                                        "Vous ne pouvez modifier que votre propre organisation."))));
    }

    @Override
    @Transactional
    public Mono<OrgResponseDTO> completeOnboarding(OrgUpdateDTO request) {
        return ReactiveSecurityContextHolder.getContext()
                .flatMap(ctx -> resolveCurrentUser(ctx.getAuthentication()))
                .switchIfEmpty(Mono.error(new ValidationException("Authenticated user not found")))
                .flatMap(user -> organizationRepository.findByOwnerId(user.getId())
                        .flatMap(existing -> finalizeOnboardingUpdate(existing, request))
                        .switchIfEmpty(Mono.defer(() -> createOrganizationForOwner(user, request))));
    }

    private Mono<OrgResponseDTO> finalizeOnboardingUpdate(OrganizationEntity org, OrgUpdateDTO request) {
        try {
            OrganizationRequestValidator.validate(request, org);
        } catch (ValidationException ex) {
            return Mono.error(ex);
        }
        applyUpdateFields(org, request, false);
        boolean isProfileComplete = checkProfileCompleteness(org);
        org.setIsVerified(isProfileComplete);
        org.setVerificationDate(isProfileComplete ? java.time.LocalDateTime.now() : null);
        return organizationRepository.save(org).map(orgMapper::toDto);
    }

    private Mono<OrgResponseDTO> createOrganizationForOwner(UserEntity user, OrgUpdateDTO request) {
        // Téléphone vérifié avant toute création (Kernel compris) : 400 clair plutôt qu'une organisation
        // créée à moitié.
        return Mono.fromRunnable(() -> {
                    OrganizationRequestValidator.validate(request, null);
                    PhoneNumbers.normalizeOptional(request.phone(), PhoneNumbers.Kind.CM, ORG_PHONE_LABEL);
                })
                .then(Mono.defer(() -> kernelProperties.isIntegrationEnabled()
                        ? kernelCompleteOnboarding(user, request)
                        : localCompleteOnboarding(user, request)));
    }

    private Mono<OrgResponseDTO> localCompleteOnboarding(UserEntity user, OrgUpdateDTO request) {
        // Le user peut avoir été marqué FREELANCE au signup (parcours /organisation/freelance-signup)
        // Sinon accountType='COMPANY' par défaut sur la colonne organisations.
        String accountType = user.getAccountType() != null && !user.getAccountType().isBlank()
                ? user.getAccountType()
                : "COMPANY";
        // Pour un freelance, on choisit le plan FREELANCE_FREE au lieu de FREE
        String defaultPlan = "FREELANCE".equalsIgnoreCase(accountType) ? "FREELANCE_FREE" : "FREE";
        return planRepository.findByName(defaultPlan)
                .switchIfEmpty(Mono.error(new ValidationException("Plan " + defaultPlan + " not configured")))
                .flatMap(freePlan -> {
                    OrganizationEntity org = OrganizationEntity.builder()
                            .id(UUID.randomUUID())
                            .ownerId(user.getId())
                            .country("CM")
                            .subscriptionPlanId(freePlan.getId())
                            .subscriptionAutoRenew(true)
                            .isVerified(false)
                            .accountType(accountType)
                            .isDriverBookingRequired(
                                    request.isDriverBookingRequired() != null && request.isDriverBookingRequired())
                            .isNewRecord(true)
                            .build();
                    applyUpdateFields(org, request, false);
                    boolean isProfileComplete = checkProfileCompleteness(org);
                    org.setIsVerified(isProfileComplete);
                    org.setVerificationDate(isProfileComplete ? java.time.LocalDateTime.now() : null);
                    return organizationRepository.save(Objects.requireNonNull(org))
                            .flatMap(savedOrg -> subscriptionUseCase
                                    .createHistoryRecord(savedOrg.getId(), freePlan.getName(), null)
                                    .thenReturn(savedOrg));
                })
                .map(orgMapper::toDto);
    }

    /**
     * Mode Kernel : l'organisation Yowyob est créée par l'assistant d'inscription
     * ({@code /api/owner-onboarding}, contrat {@code 2026-12-23-owner-onboarding-contract.md}), jamais
     * ici. On relie seulement une organisation Kernel existante (ligne locale manquante) puis on
     * enregistre les champs locaux ; ni attribution du rôle OWNER, ni création d'organisation Kernel.
     */
    private Mono<OrgResponseDTO> kernelCompleteOnboarding(UserEntity user, OrgUpdateDTO request) {
        return kernelLocalOrganizationLinkService.ensureLocalOrganization(user, request)
                .flatMap(org -> finalizeOnboardingUpdate(org, request))
                .switchIfEmpty(Mono.error(() -> new HttpStatusException(HttpStatus.CONFLICT,
                        ONBOARDING_WIZARD_REQUIRED)));
    }

    /**
     * Recopie les champs renseignés.
     *
     * @param allowClear {@code true} (« Paramètres ») : une chaîne vide efface un champ facultatif ;
     *                   {@code false} (onboarding) : une chaîne vide est ignorée
     */
    private void applyUpdateFields(OrganizationEntity org, OrgUpdateDTO request, boolean allowClear) {
        if (hasText(request.name())) {
            org.setName(request.name().trim());
        }
        applyOptional(request.description(), allowClear, org::setDescription);
        applyOptional(request.address(), allowClear, org::setAddress);
        if (hasText(request.city())) {
            org.setCity(request.city().trim());
        }
        applyOptional(request.postalCode(), allowClear, org::setPostalCode);
        applyOptional(request.region(), allowClear, org::setRegion);
        if (hasText(request.phone())) {
            // Mobile ou fixe camerounais, en E.164 ; revalidé seulement s'il change (ancienne valeur tolérée).
            org.setPhone(PhoneNumbers.normalizeUpdate(request.phone(), org.getPhone(), PhoneNumbers.Kind.CM,
                    ORG_PHONE_LABEL));
        }
        if (hasText(request.email())) {
            org.setEmail(request.email().trim());
        }
        applyOptional(request.website(), allowClear, org::setWebsite);
        if (hasText(request.timezone())) {
            org.setTimezone(request.timezone().trim());
        }
        applyOptional(request.logoUrl(), allowClear, org::setLogoUrl);
        applyOptional(request.registrationNumber(), allowClear, org::setRegistrationNumber);
        if (hasText(request.taxNumber())) {
            org.setTaxNumber(OrganizationRequestValidator.normalizeTaxNumber(request.taxNumber(), org.getTaxNumber()));
        } else if (allowClear && request.taxNumber() != null) {
            org.setTaxNumber(null);
        }
        if (request.isDriverBookingRequired() != null) {
            org.setIsDriverBookingRequired(request.isDriverBookingRequired());
        }
    }

    /** Champ facultatif : texte → enregistré (sans espaces autour) ; vide → effacé si {@code allowClear}. */
    private void applyOptional(String value, boolean allowClear, java.util.function.Consumer<String> setter) {
        if (hasText(value)) {
            setter.accept(value.trim());
        } else if (allowClear && value != null) {
            setter.accept(null);
        }
    }

    @Transactional
    public Mono<OrgResponseDTO> updateOrganizationWithMedia(UUID id, OrgUpdateDTO request, FilePart logoFile,
            FilePart licenseFile) {
        return findOwnedOrganization(id)
                .flatMap(org -> {
                    OrganizationRequestValidator.validate(request, org);
                    Mono<String> logoMono = (logoFile != null)
                            ? mediaService.uploadFile(logoFile).map(MediaEntity::getFileUrl)
                            : Mono.justOrEmpty(org.getLogoUrl());

                    Mono<String> licenseMono = (licenseFile != null)
                            ? mediaService.uploadFile(licenseFile).map(MediaEntity::getFileUrl)
                            : Mono.justOrEmpty(org.getBusinessLicense());

                    return Mono.zip(logoMono.defaultIfEmpty(""), licenseMono.defaultIfEmpty(""))
                            .flatMap(tuple -> {
                                String newLogoUrl = tuple.getT1();
                                String newLicenseUrl = tuple.getT2();

                                // CORRECTION : On ne met à jour que si le texte n'est pas vide
                                if (hasText(request.name())) {
                                    org.setName(request.name());
                                }
                                if (hasText(request.description())) {
                                    org.setDescription(request.description());
                                }
                                if (hasText(request.phone())) {
                                    org.setPhone(PhoneNumbers.normalizeUpdate(request.phone(), org.getPhone(),
                                            PhoneNumbers.Kind.CM, ORG_PHONE_LABEL));
                                }
                                if (hasText(request.email())) {
                                    org.setEmail(request.email());
                                }
                                if (hasText(request.address())) {
                                    org.setAddress(request.address());
                                }
                                if (hasText(request.city())) {
                                    org.setCity(request.city());
                                }
                                if (hasText(request.postalCode())) {
                                    org.setPostalCode(request.postalCode());
                                }
                                if (hasText(request.region())) {
                                    org.setRegion(request.region());
                                }
                                if (hasText(request.website())) {
                                    org.setWebsite(request.website());
                                }
                                if (hasText(request.timezone())) {
                                    org.setTimezone(request.timezone());
                                }
                                if (hasText(request.registrationNumber())) {
                                    org.setRegistrationNumber(request.registrationNumber());
                                }
                                if (hasText(request.taxNumber())) {
                                    org.setTaxNumber(request.taxNumber());
                                }

                                if (hasText(newLogoUrl)) {
                                    org.setLogoUrl(newLogoUrl);
                                }
                                if (hasText(newLicenseUrl)) {
                                    org.setBusinessLicense(newLicenseUrl);
                                }

                                boolean isProfileComplete = checkProfileCompleteness(org);
                                org.setIsVerified(isProfileComplete);
                                org.setVerificationDate(isProfileComplete ? java.time.LocalDateTime.now() : null);

                                return organizationRepository.save(org);
                            });
                })
                .map(orgMapper::toDto);
    }

    private boolean checkProfileCompleteness(com.yowyob.easyrental.modules.organization.domain.OrganizationEntity org) {
        return hasText(org.getName()) && hasText(org.getDescription()) && hasText(org.getAddress()) &&
               hasText(org.getCity()) && hasText(org.getPhone()) && hasText(org.getEmail()) &&
               hasText(org.getRegistrationNumber()) && hasText(org.getTaxNumber()) && hasText(org.getLogoUrl());
    }

    private boolean hasText(String str) {
        return str != null && !str.trim().isEmpty();
    }

    @Override
    @Transactional public Mono<Void> updateAgencyCounter(UUID orgId, int increment) {
        return organizationRepository.findById(orgId).flatMap(org -> { org.setCurrentAgencies(org
                .getCurrentAgencies() + increment); return organizationRepository.save(org); }).then();
    }
    @Override
    @Transactional public Mono<Void> updateStaffCounter(UUID orgId, int increment) {
        return organizationRepository.findById(orgId).flatMap(org -> { org.setCurrentUsers(org
                .getCurrentUsers() + increment); return organizationRepository.save(org); }).then();
    }
    @Override
    @Transactional public Mono<Void> updateVehicleCounter(UUID orgId, int increment) {
        return organizationRepository.findById(orgId).flatMap(org -> { org.setCurrentVehicles(org
                .getCurrentVehicles() + increment); return organizationRepository.save(org); }).then();
    }
    @Override
    @Transactional public Mono<Void> updateDriverCounter(UUID orgId, int increment) {
        return organizationRepository.findById(orgId).flatMap(org -> { org.setCurrentDrivers(org
                .getCurrentDrivers() + increment); return organizationRepository.save(org); }).then();
    }

    public Mono<Boolean> validateQuota(UUID orgId, String resourceType) {
        return organizationRepository.findById(orgId)
                .flatMap(subscriptionUseCase::checkAndDowngrade)
                .flatMap(org -> planRepository.findById(org.getSubscriptionPlanId())
                        .map(plan -> switch (resourceType.toUpperCase()) {
                            case "AGENCY" -> org.getCurrentAgencies() < plan.getMaxAgencies();
                            case "VEHICLE" -> org.getCurrentVehicles() < plan.getMaxVehicles();
                            case "DRIVER" -> org.getCurrentDrivers() < plan.getMaxDrivers();
                            case "STAFF", "USER" -> org.getCurrentUsers() < plan.getMaxUsers();
                            default -> false;
                        }))
                .defaultIfEmpty(false);
    }

    public Mono<OrgUserResponseDTO> getCurrentOrgAndUser() {
        return ReactiveSecurityContextHolder.getContext()
            .flatMap(ctx -> resolveCurrentUser(ctx.getAuthentication()))
            .flatMap(user -> organizationRepository.findByOwnerId(user.getId())
                    .switchIfEmpty(Mono.defer(() -> kernelLocalOrganizationLinkService
                            .ensureLocalOrganization(user, null)))
                    .flatMap(this::syncGovernanceFromKernelIfNeeded)
                    .flatMap(org -> buildOrgUserResponse(user, org))
                    .defaultIfEmpty(new OrgUserResponseDTO(user, null, null)));
    }

    private Mono<OrgUserResponseDTO> buildOrgUserResponse(UserEntity user, OrganizationEntity org) {
        OrgResponseDTO orgDto = orgMapper.toDto(org);
        if (org.getAccountType() != null && "FREELANCE".equalsIgnoreCase(org.getAccountType())) {
            return agencyRepositoryPort.findAllByOrganizationId(org.getId())
                    .next()
                    .map(agency -> new OrgUserResponseDTO(user, orgDto, agency.getId()))
                    .defaultIfEmpty(new OrgUserResponseDTO(user, orgDto, null))
                    .onErrorResume(e -> Mono.just(new OrgUserResponseDTO(user, orgDto, null)));
        }
        return Mono.just(new OrgUserResponseDTO(user, orgDto, null));
    }

    private Mono<OrganizationEntity> syncGovernanceFromKernelIfNeeded(OrganizationEntity org) {
        if (!kernelProperties.isIntegrationEnabled() || org.getKernelOrganizationId() == null) {
            return Mono.just(org);
        }
        return KernelContextHolder.current()
                .flatMap(ctx -> {
                    if (ctx.bearerToken().isEmpty()) {
                        return Mono.just(org);
                    }
                    return kernelOrganizationAdapter.getOrganization(org.getKernelOrganizationId(), ctx)
                            .map(kernelOrg -> KernelResponseSupport.textOrNull(kernelOrg, "governanceStatus"))
                            .flatMap(kernelGovernance -> {
                                if (kernelGovernance == null
                                        || kernelGovernance.equals(org.getGovernanceStatus())) {
                                    return Mono.just(org);
                                }
                                org.setGovernanceStatus(kernelGovernance);
                                return organizationRepository.save(org);
                            })
                            .onErrorResume(ex -> Mono.just(org));
                });
    }

    private Mono<UserEntity> resolveCurrentUser(org.springframework.security.core.Authentication authentication) {
        if (authentication instanceof KernelAuthenticationToken kernelAuth) {
            try {
                UUID kernelUserId = UUID.fromString(kernelAuth.getClaims().subject());
                return userRepository.findByKernelUserId(kernelUserId);
            } catch (IllegalArgumentException ex) {
                return Mono.empty();
            }
        }
        return userRepository.findByEmail(authentication.getName());
    }

    @Override
    public Flux<OrgResponseDTO> getOrganizationsByPlan(UUID planId) {
        return organizationRepository.findAllBySubscriptionPlanId(planId).map(orgMapper::toDto);
    }

    @Override
    public Mono<SubscriptionResponseDTO> toggleAutoRenewWithResponse(UUID orgId, boolean enabled) {
        return subscriptionUseCase.toggleAutoRenew(orgId, enabled)
                .flatMap(subscriptionUseCase::buildSubscriptionResponse);
    }

    @Override
    public Mono<SubscriptionResponseDTO> getOrgSubscriptionStatus(UUID orgId) {
        return subscriptionUseCase.getOrgSubscriptionStatus(orgId);
    }

    @Override
    public Mono<SubscriptionResponseDTO> upgradePlanWithResponse(
            UUID orgId,
            String planName,
            PaymentMethod paymentMethod) {
        return subscriptionUseCase.upgradePlan(orgId, planName, paymentMethod)
                .flatMap(plan -> organizationRepository.findById(orgId)
                        .flatMap(subscriptionUseCase::buildSubscriptionResponse));
    }

    @Override
    public Mono<SubscriptionResponseDTO> adminAssignPlanWithResponse(UUID orgId, String planName) {
        return subscriptionUseCase.adminAssignPlan(orgId, planName)
                .flatMap(plan -> organizationRepository.findById(orgId)
                        .flatMap(subscriptionUseCase::buildSubscriptionResponse));
    }

    public Mono<OrganizationEntity> upgradeToCompany(UUID userId) {
        return organizationRepository.findByOwnerId(userId)
                .switchIfEmpty(Mono.error(new ValidationException("Organisation introuvable pour l'utilisateur")))
                .flatMap(org -> {
                    if (org.getAccountType() != null && "COMPANY".equalsIgnoreCase(org.getAccountType())) {
                        return Mono.just(org);
                    }
                    org.setAccountType("COMPANY");
                    return organizationRepository.save(org);
                })
                // Le record d'audit reste hors de la gestion d'erreur de la chaîne réactive :
                // il ne se déclenche que sur succès (doOnSuccess), jamais sur échec.
                .doOnSuccess(org -> {
                    if (org != null) {
                        auditUseCase.record(userId, "UPGRADE_TO_COMPANY", "ORGANIZATION", org.getId(),
                                null, null, null).subscribe();
                    }
                });
    }

    @Override
    public Mono<OrgResponseDTO> upgradeToCompanyForCurrentUser() {
        return ReactiveSecurityContextHolder.getContext()
                .flatMap(ctx -> resolveCurrentUser(ctx.getAuthentication()))
                .switchIfEmpty(Mono.error(new ValidationException("Utilisateur non authentifié")))
                .flatMap(user -> upgradeToCompany(user.getId()))
                .map(orgMapper::toDto);
    }
}
