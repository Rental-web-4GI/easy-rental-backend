package com.yowyob.easyrental.modules.media.infrastructure.adapter.in.web;

import com.yowyob.easyrental.kernel.application.KernelAppTokenProvider;
import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.modules.media.domain.port.in.MediaUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping("/api/media")
@Slf4j
@Tag(name = "Media Management", description = "Upload de fichiers pour Clients et Organisations")
@SecurityRequirement(name = "bearerAuth")
public class MediaController {

    /** Durée pendant laquelle un fichier refusé (403) ou absent (404) côté Kernel n'est plus redemandé. */
    static final Duration NEGATIVE_CACHE_TTL = Duration.ofMinutes(10);
    /** Taille maximale du cache négatif (les entrées expirées sont purgées avant d'en évincer). */
    static final int NEGATIVE_CACHE_MAX_ENTRIES = 1000;

    private final MediaUseCase mediaUseCase;
    private final WebClient kernelWebClient;
    private final KernelClientProperties kernelProperties;
    private final KernelAppTokenProvider appTokenProvider;
    private final Clock clock;

    /** Cache négatif : fileId → fin de validité. */
    private final Map<String, Instant> unavailableFiles = new ConcurrentHashMap<>();

    @Autowired
    public MediaController(MediaUseCase mediaUseCase, @Qualifier("kernelWebClient") WebClient kernelWebClient,
                           KernelClientProperties kernelProperties, KernelAppTokenProvider appTokenProvider) {
        this(mediaUseCase, kernelWebClient, kernelProperties, appTokenProvider, Clock.systemUTC());
    }

    MediaController(MediaUseCase mediaUseCase, WebClient kernelWebClient, KernelClientProperties kernelProperties,
                    KernelAppTokenProvider appTokenProvider, Clock clock) {
        this.mediaUseCase = mediaUseCase;
        this.kernelWebClient = kernelWebClient;
        this.kernelProperties = kernelProperties;
        this.appTokenProvider = appTokenProvider;
        this.clock = clock;
    }

    @Operation(summary = "Upload d'un fichier (Image, Doc, etc.)")
    @PostMapping(value = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Mono<ResponseEntity<MediaResponse>> upload(@RequestPart("file") FilePart file) {
        return mediaUseCase.uploadFile(file)
                .map(media -> ResponseEntity.ok(new MediaResponse(media.getFileUrl(), media.getFilename())));
    }

    @Operation(summary = "Proxy pour télécharger un fichier stocké côté kernel file-core")
    @GetMapping("/kernel-file/{fileId}")
    public Mono<ResponseEntity<byte[]>> proxyKernelFile(@PathVariable String fileId) {
        // Cache négatif : une ancienne photo privée refusée (403) ou absente (404) n'est pas
        // redemandée au Kernel à chaque affichage du catalogue pendant NEGATIVE_CACHE_TTL.
        if (isKnownUnavailable(fileId)) {
            return Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND).build());
        }
        // Force un refresh du token app : les tokens cachés peuvent être
        // invalidés côté Kernel sans qu'on le détecte (401 sinon). On retente
        // une fois sur 401 avec un token re-rafraîchi (file-core rejette le
        // token par intermittence — sans ce retry l'image ne charge pas).
        return appTokenProvider.freshToken()
                .flatMap(appToken -> fetchKernelFile(fileId, appToken))
                .flatMap(response -> response.getStatusCode().value() == 401
                        ? appTokenProvider.freshToken().flatMap(fresh -> fetchKernelFile(fileId, fresh))
                        : Mono.just(response))
                .doOnNext(response -> {
                    int status = response.getStatusCode().value();
                    if (status == 403 || status == 404) {
                        rememberUnavailable(fileId, status);
                    }
                });
    }

    /** Nombre d'entrées du cache négatif (tests). */
    int negativeCacheSize() {
        return unavailableFiles.size();
    }

    private boolean isKnownUnavailable(String fileId) {
        Instant expiresAt = unavailableFiles.get(fileId);
        if (expiresAt == null) {
            return false;
        }
        if (clock.instant().isBefore(expiresAt)) {
            return true;
        }
        unavailableFiles.remove(fileId, expiresAt);
        return false;
    }

    private void rememberUnavailable(String fileId, int status) {
        Instant now = clock.instant();
        if (unavailableFiles.size() >= NEGATIVE_CACHE_MAX_ENTRIES) {
            unavailableFiles.values().removeIf(expiresAt -> !now.isBefore(expiresAt));
            // Toujours plein : éviction arbitraire (ordre de ConcurrentHashMap) pour rester borné.
            Iterator<String> victims = unavailableFiles.keySet().iterator();
            while (unavailableFiles.size() >= NEGATIVE_CACHE_MAX_ENTRIES && victims.hasNext()) {
                victims.next();
                victims.remove();
            }
        }
        if (unavailableFiles.put(fileId, now.plus(NEGATIVE_CACHE_TTL)) == null) {
            log.info("[proxy-kernel-file] fileId={} status={} : non redemandé au Kernel pendant {} min",
                    fileId, status, NEGATIVE_CACHE_TTL.toMinutes());
        }
    }

    private Mono<ResponseEntity<byte[]>> fetchKernelFile(String fileId, Optional<String> appToken) {
        log.info("[proxy-kernel-file] fileId={} tokenPresent={}", fileId, appToken.isPresent());
        return kernelWebClient.get()
                .uri("/api/files/" + fileId)
                .headers(headers -> {
                    headers.set("X-Client-Id", kernelProperties.getClientId());
                    headers.set("X-Api-Key", kernelProperties.getApiKey());
                    headers.set("X-Tenant-Id", kernelProperties.getTenantId());
                    appToken.ifPresent(token ->
                            headers.set(HttpHeaders.AUTHORIZATION, "Bearer " + token));
                })
                .exchangeToMono(response -> response.bodyToMono(byte[].class)
                        .defaultIfEmpty(new byte[0])
                        .map(bytes -> {
                            MediaType ct = response.headers().contentType()
                                    .orElse(MediaType.APPLICATION_OCTET_STREAM);
                            log.info("[proxy-kernel-file] status={} → {} bytes ({})",
                                    response.statusCode(), bytes.length, ct);
                            return ResponseEntity.status(response.statusCode())
                                    .contentType(ct)
                                    .body(bytes);
                        }))
                .doOnError(ex -> log.error("[proxy-kernel-file] error: {}", ex.getMessage(), ex));
    }

    // DTO simple pour la réponse
    public record MediaResponse(String url, String filename) {}
}
