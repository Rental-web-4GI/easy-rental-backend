package com.yowyob.easyrental.kernel.infrastructure.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yowyob.easyrental.kernel.application.KernelAppTokenProvider;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.modules.organization.domain.port.out.OrganizationRepositoryPort;
import com.yowyob.easyrental.shared.exception.ValidationException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * En-têtes envoyés au Kernel, en particulier en mode « clé seule » (autorisations d'application).
 * Le Kernel est simulé par une {@code ExchangeFunction} : aucun appel réseau.
 */
@ExtendWith(MockitoExtension.class)
class KernelWebClientAdapterTest {

    private static final String OK_BODY = "{\"success\":true,\"data\":{\"id\":\"x\"}}";

    @Mock
    private KernelAppTokenProvider appTokenProvider;
    @Mock
    private OrganizationRepositoryPort organizationRepository;

    private final List<ClientRequest> requests = new ArrayList<>();
    private KernelClientProperties properties;
    private int status = 200;
    private String responseBody = OK_BODY;
    private KernelWebClientAdapter adapter;

    @BeforeEach
    void setUp() {
        properties = new KernelClientProperties();
        properties.setIntegrationEnabled(true);
        properties.setClientId("client-test");
        properties.setApiKey("key-test");
        properties.setTenantId("tenant-rental");
        WebClient webClient = WebClient.builder()
                .baseUrl("http://kernel.test")
                .exchangeFunction(request -> {
                    requests.add(request);
                    return Mono.just(ClientResponse.create(HttpStatus.valueOf(status))
                            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                            .body(responseBody)
                            .build());
                })
                .build();
        adapter = new KernelWebClientAdapter(webClient, properties, new ObjectMapper(), appTokenProvider,
                organizationRepository);
    }

    @Test
    void modeCle_sansAuthorization_etTenantResoluDepuisLOrganisation() {
        properties.setAppGrantsEnabled(true);
        UUID kernelOrgId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        when(organizationRepository.findByKernelOrganizationId(kernelOrgId))
                .thenReturn(Mono.just(OrganizationEntity.builder().kernelOrganizationId(kernelOrgId)
                        .kernelTenantId(tenantId).build()));
        KernelRequestContext ctx = KernelRequestContext.builder().organizationId(Optional.of(kernelOrgId)).build();

        StepVerifier.create(adapter.get("/api/resources", ctx)).expectNextCount(1).verifyComplete();

        HttpHeaders headers = requests.get(0).headers();
        assertThat(headers.containsKey(HttpHeaders.AUTHORIZATION)).isFalse();
        assertThat(headers.getFirst("X-Client-Id")).isEqualTo("client-test");
        assertThat(headers.getFirst("X-Api-Key")).isEqualTo("key-test");
        assertThat(headers.getFirst("X-Tenant-Id")).isEqualTo(tenantId.toString());
        assertThat(headers.getFirst("X-Organization-Id")).isEqualTo(kernelOrgId.toString());
        verifyNoInteractions(appTokenProvider);
    }

    @Test
    void modeCle_tenantDejaFourni_pasDeLectureEnBase() {
        properties.setAppGrantsEnabled(true);
        KernelRequestContext ctx = KernelRequestContext.builder()
                .organizationId(Optional.of(UUID.randomUUID())).tenantId(Optional.of("tenant-espace")).build();

        StepVerifier.create(adapter.get("/api/resources", ctx)).expectNextCount(1).verifyComplete();

        assertThat(requests.get(0).headers().getFirst("X-Tenant-Id")).isEqualTo("tenant-espace");
        verifyNoInteractions(organizationRepository);
    }

    @Test
    void modeCle_organisationInconnue_tenantRentalParDefaut() {
        properties.setAppGrantsEnabled(true);
        UUID kernelOrgId = UUID.randomUUID();
        when(organizationRepository.findByKernelOrganizationId(kernelOrgId)).thenReturn(Mono.empty());

        StepVerifier.create(adapter.get("/api/resources",
                        KernelRequestContext.builder().organizationId(Optional.of(kernelOrgId)).build()))
                .expectNextCount(1).verifyComplete();

        assertThat(requests.get(0).headers().getFirst("X-Tenant-Id")).isEqualTo("tenant-rental");
    }

    @Test
    void modeCle_bearerFourni_estEnvoye() {
        properties.setAppGrantsEnabled(true);

        StepVerifier.create(adapter.get("/api/x", KernelRequestContext.ofBearer("user-token")))
                .expectNextCount(1).verifyComplete();

        assertThat(requests.get(0).headers().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer user-token");
        verifyNoInteractions(appTokenProvider, organizationRepository);
    }

    @Test
    void modeCle_401_pasDeRepliSurLeJetonApplicatif() {
        properties.setAppGrantsEnabled(true);
        status = 401;
        responseBody = "{\"errorCode\":\"UNAUTHORIZED\",\"message\":\"Jeton refusé\"}";

        StepVerifier.create(adapter.get("/api/x", KernelRequestContext.ofBearer("user-token")))
                .expectError(ValidationException.class)
                .verify();

        assertThat(requests).hasSize(1);
        verify(appTokenProvider, never()).freshToken();
    }

    @Test
    void modeCle_refusAutorisation_messageFrancaisAvecCode() {
        properties.setAppGrantsEnabled(true);
        for (String code : List.of("APPLICATION_GRANT_OUT_OF_SCOPE", "APPLICATION_GRANT_REQUIRED", "ACCESS_DENIED")) {
            status = 403;
            responseBody = "{\"success\":false,\"errorCode\":\"" + code + "\",\"message\":\"denied\"}";

            StepVerifier.create(adapter.get("/api/x", KernelRequestContext.empty()))
                    .expectErrorSatisfies(ex -> assertThat(ex)
                            .isInstanceOf(ValidationException.class)
                            .hasMessage(code + ": " + KernelWebClientAdapter.APP_GRANT_MISSING_MESSAGE))
                    .verify();
        }
    }

    @Test
    void sessionUtilisateur_refus_messageDuKernelConserve() {
        properties.setAppGrantsEnabled(true);
        status = 403;
        responseBody = "{\"errorCode\":\"ACCESS_DENIED\",\"message\":\"Permission manquante : resources:write\"}";
        KernelRequestContext ctx = KernelRequestContext.builder()
                .bearerToken(Optional.of("owner-token")).userSession(true).build();

        StepVerifier.create(adapter.get("/api/x", ctx))
                .expectErrorSatisfies(ex -> assertThat(ex)
                        .hasMessage("ACCESS_DENIED: Permission manquante : resources:write"))
                .verify();
    }

    @Test
    void sansAutorisationsApplication_jetonDuCompteDeServiceCommeAvant() {
        when(appTokenProvider.currentToken()).thenReturn(Optional.of("app-token"));

        StepVerifier.create(adapter.get("/api/x", KernelRequestContext.empty())).expectNextCount(1).verifyComplete();

        HttpHeaders headers = requests.get(0).headers();
        assertThat(headers.getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer app-token");
        assertThat(headers.getFirst("X-Tenant-Id")).isEqualTo("tenant-rental");
        verifyNoInteractions(organizationRepository);
    }

    @Test
    void contexteAnonyme_jamaisDAuthorization() {
        properties.setAppGrantsEnabled(true);

        StepVerifier.create(adapter.get("/api/application-grants/mine", KernelRequestContext.publicEndpoint()))
                .expectNextCount(1).verifyComplete();

        HttpHeaders headers = requests.get(0).headers();
        assertThat(headers.containsKey(HttpHeaders.AUTHORIZATION)).isFalse();
        assertThat(headers.getFirst("X-Api-Key")).isEqualTo("key-test");
    }
}
