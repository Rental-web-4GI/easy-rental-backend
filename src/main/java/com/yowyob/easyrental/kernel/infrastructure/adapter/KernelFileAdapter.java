package com.yowyob.easyrental.kernel.infrastructure.adapter;

import com.fasterxml.jackson.databind.JsonNode;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.application.KernelAppTokenProvider;
import com.yowyob.easyrental.kernel.infrastructure.KernelResponseSupport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Mono;

import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Adapter for file upload operations against kernel file-core.
 *
 * <p>Mode autorisations d'application ({@code kernel.app-grants-enabled=true}) : envoi par
 * {@code POST /api/application-files} avec la seule clé de Rental (aucun jeton) ; le Kernel renvoie
 * un {@code publicPath} lisible sans jeton, et l'adresse stockée est
 * {@code kernel.public-base-url + publicPath}. Sinon : {@code POST /api/files} avec le jeton applicatif.</p>
 *
 * @author Easy Rental Team
 * @since 2026-07-15
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class KernelFileAdapter {

    static final String FILES_PATH = "/api/files";
    static final String APPLICATION_FILES_PATH = "/api/application-files";

    private final @Qualifier("kernelFileWebClient") WebClient kernelFileWebClient;
    private final KernelClientProperties kernelProperties;
    private final KernelAppTokenProvider appTokenProvider;

    public record KernelFileResult(String fileId, String url, String filename) {}

    public Mono<KernelFileResult> upload(FilePart filePart, KernelRequestContext context) {
        MediaType contentType = filePart.headers().getContentType() != null
                ? filePart.headers().getContentType()
                : MediaType.APPLICATION_OCTET_STREAM;
        String filename = filePart.filename();

        return DataBufferUtils.join(filePart.content())
                .map(buffer -> {
                    byte[] bytes = new byte[buffer.readableByteCount()];
                    buffer.read(bytes);
                    DataBufferUtils.release(buffer);
                    return bytes;
                })
                .flatMap(bytes -> sendMultipart(bytes, filename, contentType, context));
    }

    private Mono<KernelFileResult> sendMultipart(byte[] bytes,
                                                 String filename,
                                                 MediaType contentType,
                                                 KernelRequestContext context) {
        int maxBytes = kernelProperties.getFileUploadMaxBytes();
        if (bytes.length > maxBytes) {
            log.warn("[kernel-file] rejected {} ({} bytes > limit {})", filename, bytes.length, maxBytes);
            return Mono.error(new ResponseStatusException(
                    HttpStatus.PAYLOAD_TOO_LARGE,
                    "Fichier trop volumineux (" + (bytes.length / 1024 / 1024)
                            + " Mo). Limite : " + (maxBytes / 1024 / 1024) + " Mo."));
        }
        log.info("[kernel-file] uploading {} ({} bytes)", filename, bytes.length);

        if (kernelProperties.isAppGrantsEnabled()) {
            // Clé seule : pas de jeton, adresse publique renvoyée par le Kernel.
            return doUpload(bytes, filename, contentType, APPLICATION_FILES_PATH,
                    this::applyApplicationKeyHeaders, data -> toPublicFileResult(data, filename));
        }

        // File-core est un appel MACHINE (X-Client-Id/X-Api-Key + token app).
        // On force un token app frais (le kernel invalide l'ancien sur nouvelle session),
        // et on retente une fois sur 401 avec un token re-rafraîchi.
        return appTokenProvider.freshToken()
                .flatMap(freshOpt -> doTokenUpload(bytes, filename, contentType,
                        freshOpt.or(context::bearerToken).orElse(null)))
                .onErrorResume(err -> err.getMessage() != null && err.getMessage().contains("401")
                        ? appTokenProvider.freshToken()
                                .flatMap(freshOpt -> doTokenUpload(bytes, filename, contentType,
                                        freshOpt.or(context::bearerToken).orElse(null)))
                        : Mono.error(err));
    }

    private Mono<KernelFileResult> doTokenUpload(byte[] bytes, String filename,
                                                 MediaType contentType, String bearer) {
        return doUpload(bytes, filename, contentType, FILES_PATH,
                headers -> {
                    applyMachineHeaders(headers);
                    if (bearer != null) {
                        headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + bearer);
                    }
                },
                data -> toPrivateFileResult(data, filename));
    }

    private Mono<KernelFileResult> doUpload(byte[] bytes, String filename, MediaType contentType,
                                            String uri, Consumer<HttpHeaders> headersCustomizer,
                                            Function<JsonNode, KernelFileResult> resultMapper) {
        MultipartBodyBuilder builder = new MultipartBodyBuilder();
        builder.part("file", new ByteArrayResource(bytes) {
            @Override
            public String getFilename() {
                return filename;
            }
        }).contentType(contentType);

        return kernelFileWebClient.post()
                .uri(uri)
                .headers(headersCustomizer)
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .body(BodyInserters.fromMultipartData(builder.build()))
                .exchangeToMono(response -> response.bodyToMono(String.class)
                        .defaultIfEmpty("")
                        .flatMap(raw -> {
                            log.info("[kernel-file] status={} ({} octets)", response.statusCode(), raw.length());
                            if (!response.statusCode().is2xxSuccessful()) {
                                return Mono.error(new RuntimeException(
                                        "Kernel file upload failed: " + response.statusCode() + " " + raw));
                            }
                            if (raw.isEmpty()) {
                                return Mono.error(new RuntimeException("Kernel returned empty body"));
                            }
                            try {
                                JsonNode node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(raw);
                                return Mono.just(node);
                            } catch (Exception e) {
                                return Mono.error(new RuntimeException("Kernel returned non-JSON: " + raw, e));
                            }
                        })
                        .flatMap(KernelResponseSupport::unwrapData)
                        .flatMap(data -> Mono.fromCallable(() -> resultMapper.apply(data))));
    }

    private KernelFileResult toPrivateFileResult(JsonNode data, String filename) {
        String id = data.path("id").asText(null);
        String url = data.path("url").asText(null);
        if (url == null && id != null) {
            String base = kernelProperties.getBaseUrl();
            if (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            url = base + "/api/files/" + id + "/content";
        }
        return new KernelFileResult(id, url, fileName(data, filename));
    }

    /** Fichier d'application : adresse publique = {@code public-base-url} + {@code publicPath}. */
    private KernelFileResult toPublicFileResult(JsonNode data, String filename) {
        String id = data.path("id").asText(null);
        String publicPath = data.path("publicPath").asText(null);
        String tenantId = data.path("tenantId").asText(null);
        if ((publicPath == null || publicPath.isBlank()) && id != null && tenantId != null) {
            publicPath = "/api/public/files/" + tenantId + "/" + id;
        }
        if (publicPath == null || publicPath.isBlank()) {
            throw new IllegalStateException("Kernel application file without publicPath");
        }
        String path = publicPath.startsWith("/") ? publicPath : "/" + publicPath;
        return new KernelFileResult(id, kernelProperties.resolvedPublicBaseUrl() + path, fileName(data, filename));
    }

    private static String fileName(JsonNode data, String filename) {
        String fallbackName = data.path("filename").asText(filename);
        return data.path("fileName").asText(fallbackName);
    }

    /** Clé seule (contrat vérifié le 24/12) : X-Client-Id + X-Api-Key, sans Authorization ni tenant. */
    private void applyApplicationKeyHeaders(HttpHeaders headers) {
        headers.set("X-Client-Id", kernelProperties.getClientId());
        headers.set("X-Api-Key", kernelProperties.getApiKey());
    }

    private void applyMachineHeaders(HttpHeaders headers) {
        headers.set("X-Client-Id", kernelProperties.getClientId());
        headers.set("X-Api-Key", kernelProperties.getApiKey());
        headers.set("X-Tenant-Id", kernelProperties.getTenantId());
    }
}
