package com.yowyob.easyrental.kernel.infrastructure.adapter;

import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.domain.port.out.KernelHttpPort;
import com.yowyob.easyrental.shared.exception.ValidationException;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lecture des réponses d'authentification Kernel : corps JSON traité comme avant, corps texte
 * (page d'erreur du proxy, 404 texte) traduit en {@code KERNEL_UNAVAILABLE}. Kernel simulé.
 */
class KernelAuthAdapterTest {

    private static final String UNAVAILABLE = "KERNEL_UNAVAILABLE: Le serveur Yowyob ne répond pas correctement";

    private KernelAuthAdapter adapter(HttpStatus status, String contentType, String body) {
        KernelClientProperties properties = new KernelClientProperties();
        properties.setClientId("client-test");
        properties.setApiKey("api-key-test");
        properties.setTenantId("rental-tenant");
        WebClient webClient = WebClient.builder()
                .exchangeFunction(request -> {
                    ClientResponse.Builder response = ClientResponse.create(status);
                    if (contentType != null) {
                        response.header(HttpHeaders.CONTENT_TYPE, contentType);
                    }
                    if (body != null) {
                        response.body(body);
                    }
                    return Mono.just(response.build());
                })
                .build();
        return new KernelAuthAdapter(webClient, properties, Mockito.mock(KernelHttpPort.class));
    }

    private static boolean isUnavailable(Throwable ex, int status) {
        return ex instanceof ValidationException
                && ex.getMessage().equals(UNAVAILABLE + " (HTTP " + status + "). Réessayez dans un instant.");
    }

    @Test
    void login_json_jetonRenvoye() {
        KernelAuthAdapter adapter = adapter(HttpStatus.OK, MediaType.APPLICATION_JSON_VALUE,
                "{\"success\":true,\"data\":{\"accessToken\":\"access-1\",\"refreshToken\":\"refresh-1\"}}");

        StepVerifier.create(adapter.login("owner", "secret"))
                .assertNext(result -> {
                    assertThat(result.accessToken()).isEqualTo("access-1");
                    assertThat(result.refreshToken()).isEqualTo("refresh-1");
                })
                .verifyComplete();
    }

    @Test
    void login_pageTexteDuProxy_kernelUnavailableSansCorps() {
        KernelAuthAdapter adapter = adapter(HttpStatus.BAD_GATEWAY, "text/plain;charset=utf-8",
                "upstream connect error secret-detail");

        StepVerifier.create(adapter.login("owner", "secret"))
                .expectErrorMatches(ex -> isUnavailable(ex, 502) && !ex.getMessage().contains("secret-detail"))
                .verify();
    }

    @Test
    void login_jsonAvecContentTypeTexte_luQuandMeme() {
        KernelAuthAdapter adapter = adapter(HttpStatus.OK, "text/plain;charset=utf-8",
                "{\"data\":{\"accessToken\":\"access-1\"}}");

        StepVerifier.create(adapter.login("owner", "secret"))
                .assertNext(result -> assertThat(result.accessToken()).isEqualTo("access-1"))
                .verifyComplete();
    }

    @Test
    void login_erreurKernelJson_messageInchange() {
        KernelAuthAdapter adapter = adapter(HttpStatus.UNAUTHORIZED, MediaType.APPLICATION_JSON_VALUE,
                "{\"success\":false,\"errorCode\":\"AUTH_INVALID_CREDENTIALS\",\"message\":\"Bad credentials\"}");

        StepVerifier.create(adapter.login("owner", "secret"))
                .expectErrorMatches(ex -> ex instanceof ValidationException
                        && ex.getMessage().equals("AUTH_INVALID_CREDENTIALS: Bad credentials"))
                .verify();
    }

    @Test
    void confirmMfa_erreurKernelJson_messageInchange() {
        KernelAuthAdapter adapter = adapter(HttpStatus.BAD_REQUEST, MediaType.APPLICATION_JSON_VALUE,
                "{\"success\":false,\"errorCode\":\"AUTH_INVALID_REQUEST\",\"message\":\"Invalid MFA challenge\"}");

        StepVerifier.create(adapter.confirmMfa("mfa-token", "123456", "space-tenant"))
                .expectErrorMatches(ex -> ex instanceof ValidationException
                        && ex.getMessage().equals("AUTH_INVALID_REQUEST: Invalid MFA challenge"))
                .verify();
    }

    @Test
    void confirmMfa_json_jetonRenvoye() {
        KernelAuthAdapter adapter = adapter(HttpStatus.OK, MediaType.APPLICATION_JSON_VALUE,
                "{\"success\":true,\"data\":{\"session\":{\"accessToken\":\"access-2\"}}}");

        StepVerifier.create(adapter.confirmMfa("mfa-token", "123456", null))
                .assertNext(result -> assertThat(result.accessToken()).isEqualTo("access-2"))
                .verifyComplete();
    }

    @Test
    void confirmMfa_404Texte_kernelUnavailable() {
        KernelAuthAdapter adapter = adapter(HttpStatus.NOT_FOUND, "text/plain;charset=utf-8", "Not Found");

        StepVerifier.create(adapter.confirmMfa("mfa-token", "123456", null))
                .expectErrorMatches(ex -> isUnavailable(ex, 404))
                .verify();
    }

    @Test
    void confirmMfa_corpsVideSurErreur_kernelUnavailable() {
        KernelAuthAdapter adapter = adapter(HttpStatus.GATEWAY_TIMEOUT, null, null);

        StepVerifier.create(adapter.confirmMfa("mfa-token", "123456", null))
                .expectErrorMatches(ex -> isUnavailable(ex, 504))
                .verify();
    }

    @Test
    void requestEmailVerification_pageHtml_kernelUnavailable() {
        KernelAuthAdapter adapter = adapter(HttpStatus.SERVICE_UNAVAILABLE, MediaType.TEXT_HTML_VALUE,
                "<html><body>503 Service Unavailable</body></html>");

        StepVerifier.create(adapter.requestEmailVerification(KernelRequestContext.ofBearer("owner-token")))
                .expectErrorMatches(ex -> isUnavailable(ex, 503))
                .verify();
    }

    @Test
    void confirmEmailVerification_json_blocData() {
        KernelAuthAdapter adapter = adapter(HttpStatus.OK, MediaType.APPLICATION_JSON_VALUE,
                "{\"success\":true,\"data\":{\"verified\":true}}");

        StepVerifier.create(adapter.confirmEmailVerification("verif-token", KernelRequestContext.ofBearer("t")))
                .assertNext(data -> assertThat(data.path("verified").asBoolean()).isTrue())
                .verifyComplete();
    }

    @Test
    void confirmEmailVerification_texte_kernelUnavailable() {
        KernelAuthAdapter adapter = adapter(HttpStatus.INTERNAL_SERVER_ERROR, "text/plain", "Internal error");

        StepVerifier.create(adapter.confirmEmailVerification("verif-token", KernelRequestContext.ofBearer("t")))
                .expectErrorMatches(ex -> isUnavailable(ex, 500))
                .verify();
    }
}
