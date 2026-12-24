package com.yowyob.easyrental.kernel.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Kernel-core HTTP client configuration.
 *
 * @author Easy Rental Team
 * @since 2026-06-26
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "kernel")
public class KernelClientProperties {

    private boolean integrationEnabled = false;
    private String baseUrl = "https://kernel-core-dev.yowyob.com/kernel-api";
    /**
     * Si renseignée, remplace {@code baseUrl}. Sert en prod : le docker-compose yowyob fixe
     * KERNEL_BASE_URL sur l'ancien Kernel et n'est pas modifiable depuis ce dépôt.
     */
    private String baseUrlOverride = "";
    private String clientId = "";
    private String apiKey = "";
    /**
     * Si renseignés, remplacent {@code clientId} / {@code apiKey}. Sert en prod : le docker-compose yowyob
     * fixe KERNEL_CLIENT_ID sur une ancienne ClientApplication et n'est pas modifiable depuis ce dépôt.
     */
    private String clientIdOverride = "";
    private String apiKeyOverride = "";
    private String tenantId = "11111111-1111-1111-1111-111111111111";
    private String jwksUri = "";
    /**
     * Compte de service Kernel propre à Rental (compte machine fourni par Yowyob).
     * Ne jamais y mettre platform-admin : sans compte de service, les fonctions qui en dépendent
     * (envoi de fichiers, gouvernance des organisations) restent coupées.
     */
    private String serviceAccountUsername = "";
    private String serviceAccountPassword = "";
    private int connectTimeoutMs = 5000;
    private int readTimeoutMs = 30000;
    /**
     * Délai de réponse de {@code POST /api/auth/sign-up} : le Kernel envoie l'email de vérification
     * avant de répondre (souvent plus de 60 s).
     */
    private int signUpTimeoutMs = 150000;
    /** Portail Yowyob (lien de secours quand le Kernel refuse une création par l'API). */
    private String portalUrl = "https://dev.yowyob.com";
    private int fileUploadTimeoutMs = 300000;
    /**
     * Autorisations d'application (application grants) : chaque entreprise autorise Rental une fois,
     * puis Rental appelle le Kernel avec sa seule clé ({@code X-Client-Id}/{@code X-Api-Key}) et
     * l'espace de l'entreprise ({@code X-Tenant-Id}/{@code X-Organization-Id}), sans Authorization.
     * Le compte de service ({@code service-account-*}) n'est alors plus utilisé.
     */
    private boolean appGrantsEnabled = false;
    /**
     * Adresse PUBLIQUE du Kernel (vue du navigateur), pour les photos ({@code /api/public/files/...}).
     * Distincte de {@code baseUrl} : sur le serveur, le backend joint le Kernel par l'adresse interne.
     */
    private String publicBaseUrl = "https://kernel-core-dev.yowyob.com/kernel-api";
    private int fileUploadMaxBytes = 16 * 1024 * 1024;

    /** URL effective du Kernel : {@code baseUrlOverride} si renseignée, sinon {@code baseUrl}. */
    public String getBaseUrl() {
        return baseUrlOverride != null && !baseUrlOverride.isBlank() ? baseUrlOverride : baseUrl;
    }

    /** ClientApplication effective : {@code clientIdOverride} si renseigné, sinon {@code clientId}. */
    public String getClientId() {
        return clientIdOverride != null && !clientIdOverride.isBlank() ? clientIdOverride : clientId;
    }

    /** Clé effective : {@code apiKeyOverride} si renseignée, sinon {@code apiKey}. */
    public String getApiKey() {
        return apiKeyOverride != null && !apiKeyOverride.isBlank() ? apiKeyOverride : apiKey;
    }

    /** {@code publicBaseUrl} sans « / » final (repli sur l'URL effective si vide). */
    public String resolvedPublicBaseUrl() {
        String value = publicBaseUrl != null && !publicBaseUrl.isBlank() ? publicBaseUrl : getBaseUrl();
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    public String resolvedJwksUri() {
        if (jwksUri != null && !jwksUri.isBlank()) {
            return jwksUri;
        }
        String effective = getBaseUrl();
        String base = effective.endsWith("/") ? effective.substring(0, effective.length() - 1) : effective;
        return base + "/.well-known/jwks.json";
    }
}
