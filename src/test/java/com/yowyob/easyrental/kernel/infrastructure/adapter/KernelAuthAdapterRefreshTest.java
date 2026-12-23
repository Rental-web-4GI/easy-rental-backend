package com.yowyob.easyrental.kernel.infrastructure.adapter;

import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.port.out.KernelHttpPort;
import com.yowyob.easyrental.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code POST /api/auth/refresh} : tenant transmis, refresh token tourné, refus distingué des pannes.
 */
class KernelAuthAdapterRefreshTest {

    private static final String SPACE_TENANT = "6f1c2a52-0d55-4a1e-9b8e-3d2c1b0a9f87";

    private final AtomicReference<ClientRequest> lastRequest = new AtomicReference<>();

    private KernelAuthAdapter adapter(HttpStatus status, String body) {
        KernelClientProperties properties = new KernelClientProperties();
        properties.setClientId("client-test");
        properties.setApiKey("api-key-test");
        properties.setTenantId("rental-tenant");
        WebClient webClient = WebClient.builder()
                .exchangeFunction(request -> {
                    lastRequest.set(request);
                    return Mono.just(ClientResponse.create(status)
                            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                            .body(body)
                            .build());
                })
                .build();
        return new KernelAuthAdapter(webClient, properties, Mockito.mock(KernelHttpPort.class));
    }

    @Test
    void refresh_tenantDeLEspaceTransmis_nouveauCoupleDeJetons() {
        KernelAuthAdapter adapter = adapter(HttpStatus.OK, """
                {"success":true,"data":{"session":{"accessToken":"access-2","refreshToken":"refresh-2",
                "expiresInSeconds":900,"refreshExpiresInSeconds":1209600}}}
                """);

        StepVerifier.create(adapter.refresh("refresh-1", SPACE_TENANT))
                .assertNext(result -> {
                    assertThat(result.accessToken()).isEqualTo("access-2");
                    assertThat(result.refreshToken()).isEqualTo("refresh-2");
                })
                .verifyComplete();

        assertThat(lastRequest.get().url().getPath()).isEqualTo("/api/auth/refresh");
        assertThat(lastRequest.get().headers().getFirst("X-Tenant-Id")).isEqualTo(SPACE_TENANT);
        assertThat(lastRequest.get().headers().getFirst(HttpHeaders.AUTHORIZATION)).isNull();
    }

    @Test
    void refresh_sansTenant_tenantRental() {
        KernelAuthAdapter adapter = adapter(HttpStatus.OK, "{\"data\":{\"accessToken\":\"access-2\"}}");

        StepVerifier.create(adapter.refresh("refresh-1", null))
                .assertNext(result -> assertThat(result.refreshToken()).isNull())
                .verifyComplete();

        assertThat(lastRequest.get().headers().getFirst("X-Tenant-Id")).isEqualTo("rental-tenant");
    }

    @Test
    void refresh_refuse_codeRejected() {
        KernelAuthAdapter adapter = adapter(HttpStatus.UNAUTHORIZED, "{\"errorCode\":\"INVALID_REFRESH_TOKEN\"}");

        StepVerifier.create(adapter.refresh("refresh-1", SPACE_TENANT))
                .expectErrorMatches(ex -> ex instanceof ValidationException
                        && ex.getMessage().equals("KERNEL_REFRESH_REJECTED: HTTP 401"))
                .verify();
    }

    @Test
    void refresh_panneKernel_codeFailed() {
        KernelAuthAdapter adapter = adapter(HttpStatus.SERVICE_UNAVAILABLE, "{}");

        StepVerifier.create(adapter.refresh("refresh-1", SPACE_TENANT))
                .expectErrorMatches(ex -> ex instanceof ValidationException
                        && ex.getMessage().startsWith("KERNEL_REFRESH_FAILED"))
                .verify();
    }
}
