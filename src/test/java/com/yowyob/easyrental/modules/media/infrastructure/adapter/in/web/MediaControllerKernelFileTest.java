package com.yowyob.easyrental.modules.media.infrastructure.adapter.in.web;

import com.yowyob.easyrental.kernel.application.KernelAppTokenProvider;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.modules.media.domain.port.in.MediaUseCase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Proxy {@code /api/media/kernel-file/{id}} : cache négatif des 403 / 404 Kernel. Kernel simulé. */
class MediaControllerKernelFileTest {

    private final AtomicInteger kernelCalls = new AtomicInteger();
    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-24T08:00:00Z"));
    private HttpStatus kernelStatus;
    private MediaController controller;

    @BeforeEach
    void setUp() {
        KernelClientProperties properties = new KernelClientProperties();
        properties.setClientId("client-test");
        properties.setApiKey("key-test");
        properties.setTenantId("tenant-rental");
        KernelAppTokenProvider appTokenProvider = mock(KernelAppTokenProvider.class);
        when(appTokenProvider.freshToken()).thenReturn(Mono.just(Optional.empty()));
        WebClient webClient = WebClient.builder()
                .exchangeFunction(request -> {
                    kernelCalls.incrementAndGet();
                    ClientResponse.Builder response = ClientResponse.create(kernelStatus);
                    if (kernelStatus.is2xxSuccessful()) {
                        response.header(HttpHeaders.CONTENT_TYPE, MediaType.IMAGE_PNG_VALUE).body("png");
                    } else {
                        response.header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                                .body("{\"success\":false,\"errorCode\":\"FORBIDDEN\"}");
                    }
                    return Mono.just(response.build());
                })
                .build();
        controller = new MediaController(mock(MediaUseCase.class), webClient, properties, appTokenProvider, clock);
    }

    @Test
    void kernel403_ensuite404SansRappelerLeKernel() {
        kernelStatus = HttpStatus.FORBIDDEN;

        StepVerifier.create(controller.proxyKernelFile("f-1"))
                .assertNext(response -> assertThat(response.getStatusCode().value()).isEqualTo(403))
                .verifyComplete();
        StepVerifier.create(controller.proxyKernelFile("f-1"))
                .assertNext(response -> {
                    assertThat(response.getStatusCode().value()).isEqualTo(404);
                    assertThat(response.getBody()).isNull();
                })
                .verifyComplete();

        assertThat(kernelCalls).hasValue(1);
    }

    @Test
    void kernel404_cacheExpireApres10Minutes() {
        kernelStatus = HttpStatus.NOT_FOUND;
        controller.proxyKernelFile("f-2").block();

        clock.advance(Duration.ofMinutes(9));
        assertThat(controller.proxyKernelFile("f-2").block().getStatusCode().value()).isEqualTo(404);
        assertThat(kernelCalls).hasValue(1);

        clock.advance(Duration.ofMinutes(1));
        kernelStatus = HttpStatus.OK;
        assertThat(controller.proxyKernelFile("f-2").block().getStatusCode().value()).isEqualTo(200);
        assertThat(kernelCalls).hasValue(2);
    }

    @Test
    void succesOuAutreErreur_pasMisEnCache() {
        kernelStatus = HttpStatus.OK;
        controller.proxyKernelFile("f-3").block();
        controller.proxyKernelFile("f-3").block();

        kernelStatus = HttpStatus.BAD_GATEWAY;
        controller.proxyKernelFile("f-4").block();
        controller.proxyKernelFile("f-4").block();

        assertThat(kernelCalls).hasValue(4);
    }

    @Test
    void cacheBorne_autresFichiersToujoursDemandes() {
        kernelStatus = HttpStatus.NOT_FOUND;
        for (int i = 0; i < MediaController.NEGATIVE_CACHE_MAX_ENTRIES + 50; i++) {
            controller.proxyKernelFile("missing-" + i).block();
        }
        int callsAfterFill = kernelCalls.get();

        controller.proxyKernelFile("other").block();

        assertThat(callsAfterFill).isEqualTo(MediaController.NEGATIVE_CACHE_MAX_ENTRIES + 50);
        assertThat(controller.negativeCacheSize()).isLessThanOrEqualTo(MediaController.NEGATIVE_CACHE_MAX_ENTRIES);
        assertThat(kernelCalls).hasValue(callsAfterFill + 1);
    }

    /** Horloge de test avançable à la main. */
    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
