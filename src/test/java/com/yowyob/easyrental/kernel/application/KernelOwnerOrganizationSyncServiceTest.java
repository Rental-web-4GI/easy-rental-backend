package com.yowyob.easyrental.kernel.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Synchronisation des organisations et agences du propriétaire (tâche 2.3). Kernel simulé par mocks.
 */
@ExtendWith(MockitoExtension.class)
class KernelOwnerOrganizationSyncServiceTest {

    private final java.util.List<Boolean> orgInserts = new java.util.ArrayList<>();
    private final java.util.List<Boolean> agencyInserts = new java.util.ArrayList<>();

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TENANT = "6f1c2a52-0d55-4a1e-9b8e-3d2c1b0a9f87";
    private static final UUID KERNEL_ORG_ID = UUID.fromString("0b6f4f3e-55a4-4c55-a1c2-6a7d1b2c3d4e");
    private static final UUID KERNEL_AGENCY_HQ = UUID.fromString("1a2b3c4d-0000-4000-8000-000000000001");
    private static final UUID KERNEL_AGENCY_2 = UUID.fromString("1a2b3c4d-0000-4000-8000-000000000002");

    @Mock
    private KernelOrganizationAdapter kernelOrganizationAdapter;
    @Mock
    private OrganizationRepositoryPort organizationRepository;
    @Mock
    private AgencyRepositoryPort agencyRepository;
    @Mock
    private SubscriptionPlanRepositoryPort planRepository;
    @Mock
    private SubscriptionUseCase subscriptionUseCase;
    @Mock
    private KernelAgencyPushService kernelAgencyPushService;

    @InjectMocks
    private KernelOwnerOrganizationSyncService service;

    private UserEntity owner;

    @BeforeEach
    void setUp() {
        owner = UserEntity.builder().id(UUID.randomUUID()).email("owner@gmail.com")
                .fullname("Owner K2").role("ORGANIZATION").build();
        // On note si chaque sauvegarde est un INSERT au moment de l'appel (le service remet ensuite
        // l'entité à « existante » pour que les sauvegardes suivantes soient des UPDATE).
        lenient().when(organizationRepository.save(any())).thenAnswer(inv -> {
            OrganizationEntity e = inv.getArgument(0);
            orgInserts.add(e.isNew());
            return Mono.just(e);
        });
        lenient().when(agencyRepository.save(any())).thenAnswer(inv -> {
            AgencyEntity e = inv.getArgument(0);
            agencyInserts.add(e.isNew());
            return Mono.just(e);
        });
    }

    @Test
    void nouvelleOrganisation_creeeAvecSesAgences() throws Exception {
        when(kernelOrganizationAdapter.myOrganizations(any())).thenReturn(Flux.just(kernelOrg()));
        when(organizationRepository.findByKernelOrganizationId(KERNEL_ORG_ID)).thenReturn(Mono.empty());
        when(organizationRepository.findByOwnerId(owner.getId())).thenReturn(Mono.empty());
        SubscriptionPlanEntity free = new SubscriptionPlanEntity();
        free.setId(UUID.randomUUID());
        when(planRepository.findByName("FREE")).thenReturn(Mono.just(free));
        when(subscriptionUseCase.createHistoryRecord(any(), eq("FREE"), isNull())).thenReturn(Mono.empty());
        when(kernelOrganizationAdapter.listAgencies(eq(KERNEL_ORG_ID), any()))
                .thenReturn(Flux.just(kernelAgency(KERNEL_AGENCY_HQ, "Siège Douala"),
                        kernelAgency(KERNEL_AGENCY_2, "Agence Yaoundé")));
        when(agencyRepository.findAllByOrganizationId(any())).thenReturn(Flux.empty());
        when(agencyRepository.countByOrganizationId(any())).thenReturn(Mono.just(2L));

        StepVerifier.create(service.syncOwnerOrganizations(owner, "space-token", TENANT)).verifyComplete();

        ArgumentCaptor<KernelRequestContext> ctx = ArgumentCaptor.forClass(KernelRequestContext.class);
        verify(kernelOrganizationAdapter).myOrganizations(ctx.capture());
        assertThat(ctx.getValue().bearerToken()).contains("space-token");
        assertThat(ctx.getValue().tenantId()).contains(TENANT);

        ArgumentCaptor<OrganizationEntity> orgs = ArgumentCaptor.forClass(OrganizationEntity.class);
        verify(organizationRepository, times(2)).save(orgs.capture());
        OrganizationEntity created = orgs.getAllValues().get(0);
        assertThat(orgInserts).containsExactly(true, false);
        assertThat(created.getOwnerId()).isEqualTo(owner.getId());
        assertThat(created.getKernelOrganizationId()).isEqualTo(KERNEL_ORG_ID);
        assertThat(created.getKernelTenantId()).isEqualTo(UUID.fromString(TENANT));
        assertThat(created.getName()).isEqualTo("Rental Test K2");
        assertThat(created.getEmail()).isEqualTo("contact@rental-k2.cm");
        assertThat(created.getGovernanceStatus()).isEqualTo("APPROVED");
        assertThat(created.getSubscriptionPlanId()).isEqualTo(free.getId());
        assertThat(created.getCountry()).isEqualTo("CM");
        assertThat(created.getTimezone()).isEqualTo("Africa/Douala");
        assertThat(orgs.getAllValues().get(1).getCurrentAgencies()).isEqualTo(2);
        verify(subscriptionUseCase).createHistoryRecord(created.getId(), "FREE", null);

        ArgumentCaptor<AgencyEntity> agencies = ArgumentCaptor.forClass(AgencyEntity.class);
        verify(agencyRepository, times(2)).save(agencies.capture());
        assertThat(agencies.getAllValues()).extracting(AgencyEntity::getKernelAgencyId)
                .containsExactly(KERNEL_AGENCY_HQ, KERNEL_AGENCY_2);
        assertThat(agencies.getAllValues()).allMatch(a -> created.getId().equals(a.getOrganizationId()));
        assertThat(agencies.getAllValues().get(0).getName()).isEqualTo("Siège Douala");
        assertThat(agencies.getAllValues().get(0).getCity()).isEqualTo("Douala");
        assertThat(agencyInserts).first().isEqualTo(true);
    }

    @Test
    void secondeConnexion_organisationEtAgencesMisesAJour_sansDoublon() throws Exception {
        OrganizationEntity existing = OrganizationEntity.builder()
                .id(UUID.randomUUID()).ownerId(owner.getId()).name("Ancien nom")
                .kernelOrganizationId(KERNEL_ORG_ID).governanceStatus("PENDING_APPROVAL").build();
        AgencyEntity existingHq = AgencyEntity.builder()
                .id(UUID.randomUUID()).organizationId(existing.getId()).name("Ancien siège")
                .kernelAgencyId(KERNEL_AGENCY_HQ).build();
        when(kernelOrganizationAdapter.myOrganizations(any())).thenReturn(Flux.just(kernelOrg()));
        when(organizationRepository.findByKernelOrganizationId(KERNEL_ORG_ID)).thenReturn(Mono.just(existing));
        when(kernelOrganizationAdapter.listAgencies(eq(KERNEL_ORG_ID), any()))
                .thenReturn(Flux.just(kernelAgency(KERNEL_AGENCY_HQ, "Siège Douala"),
                        kernelAgency(KERNEL_AGENCY_2, "Agence Yaoundé")));
        when(agencyRepository.findAllByOrganizationId(existing.getId())).thenReturn(Flux.just(existingHq));
        when(agencyRepository.countByOrganizationId(existing.getId())).thenReturn(Mono.just(2L));

        StepVerifier.create(service.syncOwnerOrganizations(owner, "space-token", TENANT)).verifyComplete();

        verify(organizationRepository, never()).findByOwnerId(any());
        verify(planRepository, never()).findByName(any());
        verify(subscriptionUseCase, never()).createHistoryRecord(any(), any(), any());
        assertThat(existing.getName()).isEqualTo("Rental Test K2");
        assertThat(existing.getGovernanceStatus()).isEqualTo("APPROVED");
        assertThat(existing.getKernelTenantId()).isEqualTo(UUID.fromString(TENANT));
        assertThat(existing.isNew()).isFalse();

        ArgumentCaptor<AgencyEntity> agencies = ArgumentCaptor.forClass(AgencyEntity.class);
        verify(agencyRepository, times(2)).save(agencies.capture());
        AgencyEntity updatedHq = agencies.getAllValues().get(0);
        assertThat(updatedHq.getId()).isEqualTo(existingHq.getId());
        assertThat(updatedHq.isNew()).isFalse();
        assertThat(updatedHq.getName()).isEqualTo("Siège Douala");
        AgencyEntity created = agencies.getAllValues().get(1);
        assertThat(created.getKernelAgencyId()).isEqualTo(KERNEL_AGENCY_2);
        assertThat(agencyInserts.get(1)).isTrue();
    }

    @Test
    void agenceModifieeLocalementEnAttente_pasEcrasee_envoiRetente() throws Exception {
        OrganizationEntity existing = OrganizationEntity.builder()
                .id(UUID.randomUUID()).ownerId(owner.getId()).name("Rental Test K2")
                .kernelOrganizationId(KERNEL_ORG_ID).build();
        AgencyEntity pendingHq = AgencyEntity.builder()
                .id(UUID.randomUUID()).organizationId(existing.getId()).name("Siège renommé localement")
                .city("Kribi").kernelAgencyId(KERNEL_AGENCY_HQ).kernelSyncPending(true).build();
        when(kernelOrganizationAdapter.myOrganizations(any())).thenReturn(Flux.just(kernelOrg()));
        when(organizationRepository.findByKernelOrganizationId(KERNEL_ORG_ID)).thenReturn(Mono.just(existing));
        when(kernelOrganizationAdapter.listAgencies(eq(KERNEL_ORG_ID), any()))
                .thenReturn(Flux.just(kernelAgency(KERNEL_AGENCY_HQ, "Siège Douala")));
        when(agencyRepository.findAllByOrganizationId(existing.getId())).thenReturn(Flux.just(pendingHq));
        when(agencyRepository.countByOrganizationId(existing.getId())).thenReturn(Mono.just(1L));
        when(kernelAgencyPushService.retryPending(eq(KERNEL_ORG_ID), eq(pendingHq), any(), any()))
                .thenReturn(Mono.just(pendingHq));

        StepVerifier.create(service.syncOwnerOrganizations(owner, "space-token", TENANT)).verifyComplete();

        assertThat(pendingHq.getName()).isEqualTo("Siège renommé localement");
        assertThat(pendingHq.getCity()).isEqualTo("Kribi");
        verify(agencyRepository, never()).save(any());
        ArgumentCaptor<KernelRequestContext> ctx = ArgumentCaptor.forClass(KernelRequestContext.class);
        verify(kernelAgencyPushService).retryPending(eq(KERNEL_ORG_ID), eq(pendingHq), any(), ctx.capture());
        assertThat(ctx.getValue().bearerToken()).contains("space-token");
        assertThat(ctx.getValue().tenantId()).contains(TENANT);
    }

    @Test
    void organisationLocaleSansLienKernel_estLieeAuLieuDEnCreerUneAutre() throws Exception {
        OrganizationEntity local = OrganizationEntity.builder()
                .id(UUID.randomUUID()).ownerId(owner.getId()).name("Créée dans Rental").build();
        when(kernelOrganizationAdapter.myOrganizations(any())).thenReturn(Flux.just(kernelOrg()));
        when(organizationRepository.findByKernelOrganizationId(KERNEL_ORG_ID)).thenReturn(Mono.empty());
        when(organizationRepository.findByOwnerId(owner.getId())).thenReturn(Mono.just(local));
        when(kernelOrganizationAdapter.listAgencies(eq(KERNEL_ORG_ID), any())).thenReturn(Flux.empty());
        when(agencyRepository.findAllByOrganizationId(local.getId())).thenReturn(Flux.empty());
        when(agencyRepository.countByOrganizationId(local.getId())).thenReturn(Mono.just(0L));

        StepVerifier.create(service.syncOwnerOrganizations(owner, "space-token", TENANT)).verifyComplete();

        assertThat(local.getKernelOrganizationId()).isEqualTo(KERNEL_ORG_ID);
        assertThat(local.getName()).isEqualTo("Rental Test K2");
        verify(planRepository, never()).findByName(any());
        verify(agencyRepository, never()).save(any());
    }

    @Test
    void proprietaireDejaLieAUneAutreOrganisation_organisationSupplementaireIgnoree() throws Exception {
        OrganizationEntity local = OrganizationEntity.builder()
                .id(UUID.randomUUID()).ownerId(owner.getId()).name("Autre")
                .kernelOrganizationId(UUID.randomUUID()).build();
        when(kernelOrganizationAdapter.myOrganizations(any())).thenReturn(Flux.just(kernelOrg()));
        when(organizationRepository.findByKernelOrganizationId(KERNEL_ORG_ID)).thenReturn(Mono.empty());
        when(organizationRepository.findByOwnerId(owner.getId())).thenReturn(Mono.just(local));

        StepVerifier.create(service.syncOwnerOrganizations(owner, "space-token", TENANT)).verifyComplete();

        verify(organizationRepository, never()).save(any());
        verify(kernelOrganizationAdapter, never()).listAgencies(any(), any());
        assertThat(local.getName()).isEqualTo("Autre");
    }

    @Test
    void organisationDUnAutreTenant_ignoree() throws Exception {
        JsonNode foreign = JSON.readTree("""
                {"id":"%s","tenantId":"11111111-1111-1111-1111-111111111111","shortName":"Plateforme"}"""
                .formatted(KERNEL_ORG_ID));
        when(kernelOrganizationAdapter.myOrganizations(any())).thenReturn(Flux.just(foreign));

        StepVerifier.create(service.syncOwnerOrganizations(owner, "space-token", TENANT)).verifyComplete();

        verify(organizationRepository, never()).findByKernelOrganizationId(any());
        verify(organizationRepository, never()).save(any());
    }

    @Test
    void erreurKernel_neFaitPasEchouer() {
        when(kernelOrganizationAdapter.myOrganizations(any()))
                .thenReturn(Flux.error(new ValidationException("HTTP_401: Unauthorized")));

        StepVerifier.create(service.syncOwnerOrganizations(owner, "space-token", TENANT)).verifyComplete();

        verify(organizationRepository, never()).save(any());
    }

    @Test
    void erreurSurLesAgences_lOrganisationResteSynchronisee() throws Exception {
        OrganizationEntity existing = OrganizationEntity.builder()
                .id(UUID.randomUUID()).ownerId(owner.getId()).name("Ancien nom")
                .kernelOrganizationId(KERNEL_ORG_ID).build();
        when(kernelOrganizationAdapter.myOrganizations(any())).thenReturn(Flux.just(kernelOrg()));
        when(organizationRepository.findByKernelOrganizationId(KERNEL_ORG_ID)).thenReturn(Mono.just(existing));
        when(kernelOrganizationAdapter.listAgencies(eq(KERNEL_ORG_ID), any()))
                .thenReturn(Flux.error(new ValidationException("HTTP_403: Forbidden")));

        StepVerifier.create(service.syncOwnerOrganizations(owner, "space-token", TENANT)).verifyComplete();

        verify(organizationRepository).save(existing);
        assertThat(existing.getName()).isEqualTo("Rental Test K2");
    }

    @Test
    void sansJeton_rienNEstAppele() {
        StepVerifier.create(service.syncOwnerOrganizations(owner, null, TENANT)).verifyComplete();

        verify(kernelOrganizationAdapter, never()).myOrganizations(any());
    }

    // ---------------------------------------------------------------- données Kernel

    private static JsonNode kernelOrg() throws Exception {
        return JSON.readTree("""
                {"id":"%s","tenantId":"%s","code":"RTK2","shortName":"Rental Test K2",
                 "longName":"Rental Test K2 SARL","displayName":"Rental Test K2","legalName":"Rental Test K2 SARL",
                 "email":"contact@rental-k2.cm","logoUri":null,"status":"ACTIVE","governanceStatus":"APPROVED",
                 "businessActorId":"9e8d7c6b-0000-4000-8000-000000000009"}"""
                .formatted(KERNEL_ORG_ID, TENANT));
    }

    private static JsonNode kernelAgency(UUID id, String name) throws Exception {
        return JSON.readTree("""
                {"id":"%s","code":"AG","name":"%s","isHeadquarter":true,"city":"Douala",
                 "location":null,"phone":"+237600000000","email":"agence@rental-k2.cm"}"""
                .formatted(id, name));
    }

    @Test
    void applyKernelFields_emailLocalModifie_nestPasEcraseALaConnexion() throws Exception {
        JsonNode kernelOrg = new ObjectMapper()
                .readTree("{\"shortName\":\"Rental K2\",\"email\":\"owner@gmail.com\"}");
        OrganizationEntity edited = OrganizationEntity.builder().email("contact@rental-k2.cm").build();
        KernelOwnerOrganizationSyncService.applyKernelFields(edited, kernelOrg, KERNEL_ORG_ID, null);
        assertThat(edited.getEmail()).isEqualTo("contact@rental-k2.cm");
        assertThat(edited.getName()).isEqualTo("Rental K2");

        OrganizationEntity blank = OrganizationEntity.builder().build();
        KernelOwnerOrganizationSyncService.applyKernelFields(blank, kernelOrg, KERNEL_ORG_ID, null);
        assertThat(blank.getEmail()).isEqualTo("owner@gmail.com");
    }

    @Test
    void applyKernelAgencyFields_positionDePremierNiveau_reprise() throws Exception {
        JsonNode node = new ObjectMapper()
                .readTree("{\"name\":\"Akwa\",\"latitude\":4.05,\"longitude\":9.7}");
        AgencyEntity agency = AgencyEntity.builder().build();
        KernelOwnerOrganizationSyncService.applyKernelAgencyFields(agency, node);
        assertThat(agency.getLatitude()).isEqualTo(4.05);
        assertThat(agency.getLongitude()).isEqualTo(9.7);
    }
}
