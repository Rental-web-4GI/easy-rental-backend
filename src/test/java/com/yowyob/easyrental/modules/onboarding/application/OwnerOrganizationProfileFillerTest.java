package com.yowyob.easyrental.modules.onboarding.application;

import com.yowyob.easyrental.kernel.application.KernelAgencyPushService;
import com.yowyob.easyrental.kernel.application.KernelSessionStore;
import com.yowyob.easyrental.modules.agency.domain.AgencyEntity;
import com.yowyob.easyrental.modules.agency.domain.port.out.AgencyRepositoryPort;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.BusinessActorProfile;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Recopie du profil Yowyob et de la ville dans la fiche de l'organisation et dans le siège. */
@ExtendWith(MockitoExtension.class)
class OwnerOrganizationProfileFillerTest {

    private static final String EMAIL = "denny@gmail.com";

    @Mock
    private OwnerOnboardingKernelPort kernelPort;
    @Mock
    private OrganizationRepositoryPort organizationRepository;
    @Mock
    private AgencyRepositoryPort agencyRepository;
    @Mock
    private KernelAgencyPushService pushService;

    private OwnerOrganizationProfileFiller filler;
    private final UserEntity user = UserEntity.builder().id(UUID.randomUUID()).email(EMAIL).build();

    @BeforeEach
    void setUp() {
        KernelSessionStore store = new KernelSessionStore();
        store.storeSession(EMAIL, "system-token", "system-refresh", null);
        filler = new OwnerOrganizationProfileFiller(kernelPort, new OwnerKernelSessions(store, kernelPort),
                organizationRepository, agencyRepository, pushService);
        lenient().when(organizationRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        lenient().when(agencyRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
        lenient().when(pushService.pushLocalUpdate(any(), any())).thenAnswer(inv -> Mono.just(inv.getArgument(1)));
    }

    private static BusinessActorProfile profile() {
        return new BusinessActorProfile("a-1", "Global Fleet", "ER-1", false, "+237690000045",
                "M000123456789A", "RC/DLA/2024/B/0042", "Rue Njo-Njo, Bonapriso");
    }

    @Test
    void recopieNiuRccmAdresseEtVille_puisCompleteEtPousseLeSiege() {
        OrganizationEntity org = OrganizationEntity.builder().id(UUID.randomUUID()).name("Global Fleet").build();
        AgencyEntity hq = AgencyEntity.builder().id(UUID.randomUUID()).organizationId(org.getId())
                .name("Global Fleet - Siège").build();
        when(kernelPort.myBusinessActor(any())).thenReturn(Mono.just(Optional.of(profile())));
        when(agencyRepository.findAllByOrganizationId(org.getId())).thenReturn(Flux.just(hq));

        OrganizationEntity result = filler.fill(user, org, "Douala").block();

        assertThat(result.getTaxNumber()).isEqualTo("M000123456789A");
        assertThat(result.getRegistrationNumber()).isEqualTo("RC/DLA/2024/B/0042");
        assertThat(result.getAddress()).isEqualTo("Rue Njo-Njo, Bonapriso");
        assertThat(result.getCity()).isEqualTo("Douala");
        assertThat(hq.getCity()).isEqualTo("Douala");
        assertThat(hq.getAddress()).isEqualTo("Rue Njo-Njo, Bonapriso");
        assertThat(hq.getKernelSyncPending()).isTrue();
        verify(pushService).pushLocalUpdate(org, hq);
    }

    @Test
    void neRemplacePasUneValeurDejaSaisie() {
        OrganizationEntity org = OrganizationEntity.builder().id(UUID.randomUUID()).taxNumber("NIU-LOCAL")
                .city("Yaoundé").address("Bastos").build();
        AgencyEntity hq = AgencyEntity.builder().id(UUID.randomUUID()).organizationId(org.getId())
                .city("Kribi").address("Plage").build();
        when(kernelPort.myBusinessActor(any())).thenReturn(Mono.just(Optional.of(profile())));
        when(agencyRepository.findAllByOrganizationId(org.getId())).thenReturn(Flux.just(hq));

        OrganizationEntity result = filler.fill(user, org, "Douala").block();

        assertThat(result.getTaxNumber()).isEqualTo("NIU-LOCAL");
        assertThat(result.getCity()).isEqualTo("Yaoundé");
        assertThat(result.getRegistrationNumber()).isEqualTo("RC/DLA/2024/B/0042");
        assertThat(hq.getCity()).isEqualTo("Kribi");
        verify(pushService, never()).pushLocalUpdate(any(), any());
    }

    @Test
    void kernelEnPanne_lOrganisationEstRendueSansErreur() {
        OrganizationEntity org = OrganizationEntity.builder().id(UUID.randomUUID()).build();
        when(kernelPort.myBusinessActor(any())).thenReturn(Mono.error(new IllegalStateException("503")));
        when(agencyRepository.findAllByOrganizationId(org.getId())).thenReturn(Flux.empty());

        OrganizationEntity result = filler.fill(user, org, "Douala").block();

        assertThat(result).isSameAs(org);
        assertThat(result.getCity()).isEqualTo("Douala");
        assertThat(result.getTaxNumber()).isNull();
    }
}
