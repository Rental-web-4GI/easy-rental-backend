package com.yowyob.easyrental.modules.onboarding.application;

import com.yowyob.easyrental.kernel.application.KernelAgencyPushService;
import com.yowyob.easyrental.modules.agency.domain.AgencyEntity;
import com.yowyob.easyrental.modules.agency.domain.port.out.AgencyRepositoryPort;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.BusinessActorProfile;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Après la création de l'organisation par l'assistant : recopie dans la fiche Rental ce que le
 * propriétaire a déjà saisi (NIU, RCCM et adresse du profil professionnel Yowyob, ville du siège),
 * puis complète le siège (ville, adresse) et l'envoie au Kernel.
 *
 * <p>Ne remplace jamais une valeur déjà présente et n'échoue jamais : un manque ici n'empêche pas
 * l'inscription, les champs restent modifiables dans « Paramètres de l'organisation ».</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OwnerOrganizationProfileFiller {

    private final OwnerOnboardingKernelPort kernelPort;
    private final OwnerKernelSessions sessions;
    private final OrganizationRepositoryPort organizationRepository;
    private final AgencyRepositoryPort agencyRepository;
    private final KernelAgencyPushService agencyPushService;

    /**
     * @param city ville du siège saisie à l'étape « Organisation » ({@code null} si absente)
     * @return l'organisation, complétée si possible
     */
    public Mono<OrganizationEntity> fill(UserEntity user, OrganizationEntity org, String city) {
        return businessProfile(user)
                .flatMap(profile -> {
                    boolean changed = applyProfile(org, profile.orElse(null), city);
                    Mono<OrganizationEntity> saved = changed ? organizationRepository.save(org) : Mono.just(org);
                    return saved.flatMap(o -> fillHeadquarters(o).thenReturn(o));
                })
                .onErrorResume(ex -> {
                    log.warn("[owner-onboarding] fiche de l'organisation {} non complétée : {}",
                            org.getId(), ex.getMessage());
                    return Mono.just(org);
                });
    }

    /** NIU → n° fiscal, RCCM → n° d'immatriculation, adresse professionnelle → adresse, ville. */
    static boolean applyProfile(OrganizationEntity org, BusinessActorProfile profile, String city) {
        boolean changed = false;
        if (profile != null) {
            changed |= fillIfBlank(org::getTaxNumber, org::setTaxNumber, profile.niu());
            changed |= fillIfBlank(org::getRegistrationNumber, org::setRegistrationNumber,
                    profile.tradeRegistryNumber());
            changed |= fillIfBlank(org::getAddress, org::setAddress, profile.businessAddress());
        }
        changed |= fillIfBlank(org::getCity, org::setCity, city);
        return changed;
    }

    /** Agences sans ville ou sans adresse (le siège créé par le Kernel) : reprises de l'organisation. */
    private Mono<Void> fillHeadquarters(OrganizationEntity org) {
        if (isBlank(org.getCity()) && isBlank(org.getAddress())) {
            return Mono.empty();
        }
        return agencyRepository.findAllByOrganizationId(org.getId())
                .concatMap(agency -> {
                    boolean changed = applyHeadquarters(agency, org);
                    if (!changed) {
                        return Mono.<AgencyEntity>empty();
                    }
                    // Drapeau d'attente : si l'envoi au Kernel échoue, il sera retenté à la connexion
                    // au lieu d'être écrasé par la synchronisation.
                    agency.setKernelSyncPending(true);
                    return agencyRepository.save(agency)
                            .flatMap(saved -> agencyPushService.pushLocalUpdate(org, saved));
                })
                .then();
    }

    static boolean applyHeadquarters(AgencyEntity agency, OrganizationEntity org) {
        boolean changed = fillIfBlank(agency::getCity, agency::setCity, org.getCity());
        changed |= fillIfBlank(agency::getAddress, agency::setAddress, org.getAddress());
        return changed;
    }

    private Mono<Optional<BusinessActorProfile>> businessProfile(UserEntity user) {
        return sessions.system(user.getEmail())
                .flatMap(system -> system.isEmpty()
                        ? Mono.just(Optional.<BusinessActorProfile>empty())
                        : kernelPort.myBusinessActor(system.get()))
                .onErrorResume(ex -> Mono.just(Optional.empty()))
                .defaultIfEmpty(Optional.empty());
    }

    private static boolean fillIfBlank(Supplier<String> current, Consumer<String> setter, String value) {
        if (!isBlank(current.get()) || isBlank(value)) {
            return false;
        }
        setter.accept(value.trim());
        return true;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
