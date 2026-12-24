package com.yowyob.easyrental.kernel.infrastructure.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yowyob.easyrental.kernel.application.KernelAppTokenProvider;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelFileAdapter.KernelFileResult;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Envoi de photos au Kernel ; le Kernel est simulé (aucun appel réseau). */
class KernelFileAdapterTest {

    private final List<ClientRequest> requests = new ArrayList<>();
    private KernelClientProperties properties;
    private KernelAppTokenProvider appTokenProvider;
    private String responseBody;
    private KernelFileAdapter adapter;

    @BeforeEach
    void setUp() {
        properties = new KernelClientProperties();
        properties.setIntegrationEnabled(true);
        properties.setBaseUrl("http://kernel-core-kernel-layer-1:8080");
        properties.setPublicBaseUrl("https://kernel-core-dev.yowyob.com/kernel-api/");
        properties.setClientId("client-test");
        properties.setApiKey("key-test");
        properties.setTenantId("tenant-rental");
        appTokenProvider = mock(KernelAppTokenProvider.class);
        WebClient webClient = WebClient.builder()
                .baseUrl("http://kernel-core-kernel-layer-1:8080")
                .exchangeFunction(request -> {
                    requests.add(request);
                    return Mono.just(ClientResponse.create(HttpStatus.CREATED)
                            .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                            .body(responseBody)
                            .build());
                })
                .build();
        adapter = new KernelFileAdapter(webClient, properties, appTokenProvider);
    }

    @Test
    void modeAutorisations_applicationFilesCleSeule_adressePublique() {
        properties.setAppGrantsEnabled(true);
        responseBody = """
                {"success":true,"data":{"id":"f-1","tenantId":"t-1","fileName":"car.png",
                 "contentType":"image/png","size":10,"visibility":"PUBLIC",
                 "publicPath":"/api/public/files/t-1/f-1"},"message":"Image enregistrée."}""";

        StepVerifier.create(adapter.upload(filePart("car.png"), KernelRequestContext.ofBearer("owner-token")))
                .expectNext(new KernelFileResult("f-1",
                        "https://kernel-core-dev.yowyob.com/kernel-api/api/public/files/t-1/f-1", "car.png"))
                .verifyComplete();

        ClientRequest request = requests.get(0);
        assertThat(request.url().getPath()).isEqualTo("/api/application-files");
        assertThat(request.headers().containsKey(HttpHeaders.AUTHORIZATION)).isFalse();
        assertThat(request.headers().getFirst("X-Client-Id")).isEqualTo("client-test");
        assertThat(request.headers().getFirst("X-Api-Key")).isEqualTo("key-test");
        verifyNoInteractions(appTokenProvider);
    }

    @Test
    void modeAutorisations_sansPublicPath_adresseConstruiteDepuisTenantEtId() {
        properties.setAppGrantsEnabled(true);
        responseBody = "{\"success\":true,\"data\":{\"id\":\"f-2\",\"tenantId\":\"t-2\"}}";

        StepVerifier.create(adapter.upload(filePart("a.jpg"), KernelRequestContext.empty()))
                .expectNextMatches(result -> result.url()
                        .equals("https://kernel-core-dev.yowyob.com/kernel-api/api/public/files/t-2/f-2"))
                .verifyComplete();
    }

    @Test
    void sansAutorisations_apiFilesAvecJetonApplicatif_commeAvant() {
        when(appTokenProvider.freshToken()).thenReturn(Mono.just(Optional.of("app-token")));
        responseBody = "{\"success\":true,\"data\":{\"id\":\"f-3\",\"fileName\":\"b.jpg\"}}";

        StepVerifier.create(adapter.upload(filePart("b.jpg"), KernelRequestContext.empty()))
                .expectNext(new KernelFileResult("f-3",
                        "http://kernel-core-kernel-layer-1:8080/api/files/f-3/content", "b.jpg"))
                .verifyComplete();

        ClientRequest request = requests.get(0);
        assertThat(request.url().getPath()).isEqualTo("/api/files");
        assertThat(request.headers().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer app-token");
        assertThat(request.headers().getFirst("X-Tenant-Id")).isEqualTo("tenant-rental");
    }

    private static FilePart filePart(String name) {
        FilePart part = mock(FilePart.class);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.IMAGE_PNG);
        when(part.headers()).thenReturn(headers);
        when(part.filename()).thenReturn(name);
        when(part.content()).thenReturn(Flux.just(
                DefaultDataBufferFactory.sharedInstance.wrap("img".getBytes(StandardCharsets.UTF_8))));
        return part;
    }
}
