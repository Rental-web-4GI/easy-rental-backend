package com.yowyob.easyrental.kernel.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.domain.KernelSessionExpiredException;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelOrganizationAdapter;
import com.yowyob.easyrental.modules.agency.domain.AgencyEntity;
import com.yowyob.easyrental.modules.agency.domain.port.out.AgencyRepositoryPort;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.shared.exception.ValidationException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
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

/**
 * Envoi au Kernel des modifications d'agence (PATCH) avec le jeton du propriétaire. Kernel simulé par mocks.
 */
@ExtendWith(MockitoExtension.class)
class KernelAgencyPushServiceTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TENANT = "6f1c2a52-0d55-4a1e-9b8e-3d2c1b0a9f87";
    private static final UUID KERNEL_ORG_ID = UUID.fromString("0b6f4f3e-55a4-4c55-a1c2-6a7d1b2c3d4e");
    private static final UUID KERNEL_AGENCY_ID = UUID.fromString("1a2b3c4d-0000-4000-8000-000000000001");

    @Mock
    private KernelOrganizationAdapter kernelOrganizationAdapter;
    @Mock
    private KernelSessionStore kernelSessionStore;
    @Mock
    private UserRepositoryPort userRepository;
    @Mock
    private AgencyRepositoryPort agencyRepository;

    @InjectMocks
    private KernelAgencyPushService service;

    private static final KernelSessionStore.OwnerSession OWNER_SESSION =
            new KernelSessionStore.OwnerSession("space-token", "space-refresh", TENANT);

    private OrganizationEntity org;
    private AgencyEntity agency;

    @BeforeEach
    void setUp() {
        UserEntity owner = UserEntity.builder().id(UUID.randomUUID()).email("owner@gmail.com").build();
        org = OrganizationEntity.builder().id(UUID.randomUUID()).ownerId(owner.getId())
                .kernelOrganizationId(KERNEL_ORG_ID).kernelTenantId(UUID.fromString(TENANT)).build();
        agency = AgencyEntity.builder().id(UUID.randomUUID()).organizationId(org.getId())
                .kernelAgencyId(KERNEL_AGENCY_ID).name("Agence Bonapriso").city("Douala").country("CM")
                .phone("699112233").email("bonapriso@kmer-auto.cm").address("Rue Njo-Njo")
                .kernelSyncPending(true).build();
        lenient().when(userRepository.findById(owner.getId())).thenReturn(Mono.just(owner));
        lenient().when(agencyRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
    }

    @Test
    void pushLocalUpdate_envoieLePatchAvecLeJetonDuProprietaire() throws Exception {
        when(kernelSessionStore.freshSession("owner@gmail.com")).thenReturn(Mono.just(OWNER_SESSION));
        when(kernelOrganizationAdapter.listAgencies(eq(KERNEL_ORG_ID), any()))
                .thenReturn(Flux.just(kernelAgency(UUID.randomUUID(), "AG-OTHER"), kernelAgency(KERNEL_AGENCY_ID,
                        "AG-1234")));
        when(kernelOrganizationAdapter.updateAgency(eq(KERNEL_ORG_ID), eq(KERNEL_AGENCY_ID), anyMap(), any()))
                .thenReturn(Mono.just(JSON.createObjectNode()));

        StepVerifier.create(service.pushLocalUpdate(org, agency))
                .expectNextMatches(saved -> Boolean.FALSE.equals(saved.getKernelSyncPending()))
                .verifyComplete();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        ArgumentCaptor<KernelRequestContext> ctx = ArgumentCaptor.forClass(KernelRequestContext.class);
        verify(kernelOrganizationAdapter).updateAgency(eq(KERNEL_ORG_ID), eq(KERNEL_AGENCY_ID),
                payload.capture(), ctx.capture());
        assertThat(payload.getValue())
                .containsEntry("code", "AG-1234")
                .containsEntry("name", "Agence Bonapriso")
                .containsEntry("city", "Douala")
                // Ancienne valeur locale (9 chiffres) envoyée au Kernel au format international.
                .containsEntry("phone", "+237699112233")
                .containsEntry("email", "bonapriso@kmer-auto.cm")
                .containsEntry("location", "Rue Njo-Njo")
                .doesNotContainKey("address");
        assertThat(ctx.getValue().bearerToken()).contains("space-token");
        assertThat(ctx.getValue().tenantId()).contains(TENANT);
        assertThat(ctx.getValue().organizationId()).contains(KERNEL_ORG_ID);
        assertThat(ctx.getValue().userSession()).isTrue();
        verify(agencyRepository).save(agency);
    }

    @Test
    void pushLocalUpdate_echecDuKernel_modificationGardeeEnAttente() throws Exception {
        when(kernelSessionStore.freshSession("owner@gmail.com")).thenReturn(Mono.just(OWNER_SESSION));
        when(kernelOrganizationAdapter.listAgencies(eq(KERNEL_ORG_ID), any()))
                .thenReturn(Flux.just(kernelAgency(KERNEL_AGENCY_ID, "AG-1234")));
        when(kernelOrganizationAdapter.updateAgency(any(), any(), anyMap(), any()))
                .thenReturn(Mono.error(new ValidationException("HTTP_403: Forbidden")));

        StepVerifier.create(service.pushLocalUpdate(org, agency))
                .expectNextMatches(kept -> Boolean.TRUE.equals(kept.getKernelSyncPending())
                        && "Agence Bonapriso".equals(kept.getName()))
                .verifyComplete();

        verify(agencyRepository, never()).save(any());
    }

    @Test
    void pushLocalUpdate_listeDesAgencesEnErreur_pasDErreurPropagee() {
        when(kernelSessionStore.freshSession("owner@gmail.com")).thenReturn(Mono.just(OWNER_SESSION));
        when(kernelOrganizationAdapter.listAgencies(eq(KERNEL_ORG_ID), any()))
                .thenReturn(Flux.error(new ValidationException("KERNEL_UNAVAILABLE: injoignable")));

        StepVerifier.create(service.pushLocalUpdate(org, agency))
                .expectNextMatches(kept -> Boolean.TRUE.equals(kept.getKernelSyncPending()))
                .verifyComplete();

        verify(kernelOrganizationAdapter, never()).updateAgency(any(), any(), anyMap(), any());
    }

    @Test
    void pushLocalUpdate_sansSessionKernelDuProprietaire_rienNEstEnvoye() {
        when(kernelSessionStore.freshSession("owner@gmail.com")).thenReturn(Mono.empty());

        StepVerifier.create(service.pushLocalUpdate(org, agency))
                .expectNextMatches(kept -> Boolean.TRUE.equals(kept.getKernelSyncPending()))
                .verifyComplete();

        verifyNoInteractions(kernelOrganizationAdapter);
        verify(agencyRepository, never()).save(any());
    }

    @Test
    void pushLocalUpdate_sessionKernelExpiree_resteEnAttenteSansCompteDeService() {
        when(kernelSessionStore.freshSession("owner@gmail.com"))
                .thenReturn(Mono.error(new KernelSessionExpiredException()));

        StepVerifier.create(service.pushLocalUpdate(org, agency))
                .expectNextMatches(kept -> Boolean.TRUE.equals(kept.getKernelSyncPending()))
                .verifyComplete();

        verifyNoInteractions(kernelOrganizationAdapter);
    }

    @Test
    void pushLocalUpdate_agenceNonLiee_rienNEstFait() {
        AgencyEntity local = AgencyEntity.builder().id(UUID.randomUUID()).name("Locale").build();

        StepVerifier.create(service.pushLocalUpdate(org, local))
                .expectNext(local)
                .verifyComplete();

        verifyNoInteractions(kernelOrganizationAdapter, kernelSessionStore, agencyRepository);
    }

    @Test
    void retryPending_avecContexteFourni_utiliseLeCodeDuKernel() throws Exception {
        KernelRequestContext ownerCtx = KernelRequestContext.builder()
                .bearerToken(Optional.of("space-token")).tenantId(Optional.of(TENANT)).build();
        when(kernelOrganizationAdapter.updateAgency(eq(KERNEL_ORG_ID), eq(KERNEL_AGENCY_ID), anyMap(), eq(ownerCtx)))
                .thenReturn(Mono.just(JSON.createObjectNode()));

        StepVerifier.create(service.retryPending(KERNEL_ORG_ID, agency, kernelAgency(KERNEL_AGENCY_ID, "AG-9"),
                        ownerCtx))
                .expectNextMatches(saved -> Boolean.FALSE.equals(saved.getKernelSyncPending()))
                .verifyComplete();

        verify(kernelOrganizationAdapter, never()).listAgencies(any(), any());
        verifyNoInteractions(kernelSessionStore);
    }

    @Test
    void retryPending_sansCodeKernel_resteEnAttente() throws Exception {
        JsonNode sansCode = JSON.readTree("{\"id\":\"" + KERNEL_AGENCY_ID + "\",\"name\":\"X\"}");

        StepVerifier.create(service.retryPending(KERNEL_ORG_ID, agency, sansCode, KernelRequestContext.empty()))
                .expectNextMatches(kept -> Boolean.TRUE.equals(kept.getKernelSyncPending()))
                .verifyComplete();

        verifyNoInteractions(kernelOrganizationAdapter);
    }

    @Test
    void payload_neContientPasLesChampsVides() throws Exception {
        AgencyEntity sparse = AgencyEntity.builder().name("Agence").email(" ").phone(null).country(null).build();
        JsonNode minimal = JSON.readTree("{\"id\":\"x\",\"code\":\"AG-1\"}");

        Map<String, Object> payload = KernelAgencyPushService.buildUpdatePayload(sparse, minimal);

        // La position part toujours (null ici : aucune position dans Rental).
        assertThat(payload).containsOnlyKeys("code", "name", "shortName", "longName", "agencyType",
                "latitude", "longitude");
        assertThat(payload).containsEntry("agencyType", "BRANCH");
    }

    @Test
    void payload_conserveLesChampsKernelNonGeresParRental() throws Exception {
        // Le PATCH Kernel remplace l'agence entière : un champ omis serait effacé.
        JsonNode kernel = JSON.readTree("""
                {"id":"x","code":"AG-1","name":"Ancien","logoUri":"https://logo","isHeadquarter":true,
                 "agencyType":"BRANCH","keywords":["a"],"active":true,"city":"Douala","tenantId":"t"}""");
        AgencyEntity local = AgencyEntity.builder().name("Nouveau").city("Limbe").build();

        Map<String, Object> payload = KernelAgencyPushService.buildUpdatePayload(local, kernel);

        assertThat(payload)
                .containsEntry("code", "AG-1")
                .containsEntry("name", "Nouveau")
                .containsEntry("city", "Limbe")
                .containsEntry("logoUri", "https://logo")
                .containsEntry("isHeadquarter", true)
                .containsEntry("agencyType", "BRANCH")
                .containsKey("keywords")
                .doesNotContainKey("tenantId")
                .doesNotContainKey("id");
    }

    private static JsonNode kernelAgency(UUID id, String code) throws Exception {
        return JSON.readTree("""
                {"id":"%s","code":"%s","name":"Nom Kernel","city":"Yaoundé","active":true}"""
                .formatted(id, code));
    }

    @Test
    void buildUpdatePayload_positionDeRental_faitFoi_etNullEnvoyeQuandElleEstRetiree() throws Exception {
        JsonNode kernelAgency = new ObjectMapper().readTree(
                "{\"code\":\"AG-1\",\"name\":\"Akwa\",\"latitude\":4.05,\"longitude\":9.7}");
        AgencyEntity moved = AgencyEntity.builder().name("Akwa").latitude(3.86).longitude(11.5).build();
        Map<String, Object> payload = KernelAgencyPushService.buildUpdatePayload(moved, kernelAgency);
        assertThat(payload).containsEntry("latitude", 3.86).containsEntry("longitude", 11.5);

        AgencyEntity cleared = AgencyEntity.builder().name("Akwa").build();
        Map<String, Object> clearedPayload = KernelAgencyPushService.buildUpdatePayload(cleared, kernelAgency);
        assertThat(clearedPayload).containsKey("latitude").containsKey("longitude");
        assertThat(clearedPayload.get("latitude")).isNull();
        assertThat(clearedPayload.get("longitude")).isNull();
        // Sérialisé tel quel par le client HTTP : la clé part avec la valeur JSON null.
        assertThat(new ObjectMapper().writeValueAsString(clearedPayload)).contains("\"latitude\":null");
    }
}
