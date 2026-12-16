package com.yowyob.easyrental.kernel.application;

import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;

/**
 * Vérifie au démarrage que l'application cliente Kernel (X-Client-Id / X-Api-Key) est acceptée.
 *
 * <p>Si le Kernel la refuse (401/403) ou si les identifiants manquent, l'intégration est coupée :
 * Rental tourne alors en mode local au lieu d'échouer sur chaque connexion ou inscription.
 * Une erreur réseau ou 5xx ne coupe rien (Kernel peut-être momentanément indisponible).</p>
 *
 * @author Easy Rental Team
 * @since 2026-12-16
 */
@Component
@Slf4j
public class KernelStartupProbe implements ApplicationRunner {

    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private final WebClient kernelWebClient;
    private final KernelClientProperties properties;

    public KernelStartupProbe(@Qualifier("kernelWebClient") WebClient kernelWebClient,
                              KernelClientProperties properties) {
        this.kernelWebClient = kernelWebClient;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!properties.isIntegrationEnabled()) {
            log.info("[kernel-probe] intégration Kernel désactivée — mode local");
            return;
        }
        if (isBlank(properties.getClientId()) || isBlank(properties.getApiKey())) {
            disable("KERNEL_CLIENT_ID ou KERNEL_API_KEY manquant");
            return;
        }
        try {
            HttpStatusCode status = kernelWebClient.get()
                    .uri("/api/plans")
                    .headers(h -> {
                        h.set("X-Client-Id", properties.getClientId());
                        h.set("X-Api-Key", properties.getApiKey());
                        h.set("X-Tenant-Id", properties.getTenantId());
                    })
                    .exchangeToMono(response -> response.releaseBody().thenReturn(response.statusCode()))
                    .block(TIMEOUT);
            if (status != null && (status.value() == 401 || status.value() == 403)) {
                disable("client « " + properties.getClientId() + " » refusé par le Kernel (HTTP "
                        + status.value() + ")");
            } else {
                log.info("[kernel-probe] Kernel {} joignable, client « {} » accepté (HTTP {})",
                        properties.getBaseUrl(), properties.getClientId(), status != null ? status.value() : "?");
            }
        } catch (RuntimeException ex) {
            log.warn("[kernel-probe] Kernel injoignable au démarrage ({}) — intégration conservée",
                    ex.getMessage());
        }
    }

    private void disable(String reason) {
        properties.setIntegrationEnabled(false);
        log.error("[kernel-probe] {} — intégration Kernel DÉSACTIVÉE, Rental passe en mode local", reason);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
