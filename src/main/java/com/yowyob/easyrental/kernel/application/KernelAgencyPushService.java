package com.yowyob.easyrental.kernel.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.infrastructure.KernelResponseSupport;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelOrganizationAdapter;
import com.yowyob.easyrental.modules.agency.domain.AgencyEntity;
import com.yowyob.easyrental.modules.agency.domain.port.out.AgencyRepositoryPort;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.modules.organization.domain.OrganizationEntity;
import com.yowyob.easyrental.shared.utils.PhoneNumbers;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Pousse au Kernel les modifications locales d'une agence liée ({@code kernel_agency_id}).
 *
 * <p>Principe (« drapeau d'attente ») : toute modification locale d'une agence liée met
 * {@code kernel_sync_pending} à vrai avant l'envoi ; un {@code PATCH} réussi le remet à faux. Tant
 * qu'il est vrai, les synchronisations Kernel → Rental ({@code AgencyUseCaseImpl} au chargement de
 * la liste, {@link KernelOwnerOrganizationSyncService} à la connexion) ne recopient pas les champs du
 * Kernel sur l'agence : elles retentent l'envoi. La modification locale n'est donc jamais perdue,
 * même après un redémarrage.</p>
 *
 * <p>Les appels utilisent le jeton Kernel du propriétaire de l'organisation conservé par
 * {@link KernelSessionStore} ({@code X-Tenant-Id} = tenant de son espace, {@code X-Organization-Id}
 * = id Kernel de l'organisation). Aucune erreur n'est propagée : un échec est journalisé en WARN
 * (sans jeton ni corps de réponse) et l'agence reste en attente.</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class KernelAgencyPushService {

    /** L'envoi a lieu pendant la requête de modification : on le borne. */
    static final Duration PUSH_TIMEOUT = Duration.ofSeconds(15);

    private final KernelOrganizationAdapter kernelOrganizationAdapter;
    private final KernelSessionStore kernelSessionStore;
    private final UserRepositoryPort userRepository;
    private final AgencyRepositoryPort agencyRepository;

    /**
     * Envoie une modification locale qui vient d'être enregistrée (drapeau d'attente déjà à vrai).
     * Le {@code code} Kernel de l'agence (obligatoire dans {@code UpdateAgencyRequest}) est relu
     * dans la liste des agences de l'organisation.
     *
     * @return l'agence, drapeau remis à faux si l'envoi a réussi ; jamais d'erreur
     */
    public Mono<AgencyEntity> pushLocalUpdate(OrganizationEntity org, AgencyEntity agency) {
        if (!isLinked(org, agency)) {
            return Mono.just(agency);
        }
        return ownerContext(org)
                .flatMap(ctx -> findKernelAgency(org.getKernelOrganizationId(), agency.getKernelAgencyId(), ctx)
                        .flatMap(node -> patch(org.getKernelOrganizationId(), agency, node, ctx)))
                .switchIfEmpty(Mono.defer(() -> pending(agency, "session Kernel du propriétaire absente"
                        + " ou agence introuvable dans le Kernel")))
                .onErrorResume(ex -> pending(agency, describe(ex)));
    }

    /**
     * Synchronisation Kernel → Rental tombée sur une agence en attente : on retente l'envoi avec le
     * jeton du propriétaire au lieu de recopier les champs du Kernel.
     *
     * @param kernelNode agence telle que listée par le Kernel (fournit le {@code code})
     */
    public Mono<AgencyEntity> retryPending(OrganizationEntity org, AgencyEntity agency, JsonNode kernelNode) {
        if (!isLinked(org, agency)) {
            return Mono.just(agency);
        }
        return ownerContext(org)
                .flatMap(ctx -> retryPending(org.getKernelOrganizationId(), agency, kernelNode, ctx))
                .switchIfEmpty(Mono.defer(() -> pending(agency, "session Kernel du propriétaire absente")))
                .onErrorResume(ex -> pending(agency, describe(ex)));
    }

    /**
     * Variante quand l'appelant détient déjà le contexte du propriétaire (synchronisation à la
     * connexion, faite avec le jeton de son espace).
     */
    public Mono<AgencyEntity> retryPending(
            UUID kernelOrgId, AgencyEntity agency, JsonNode kernelNode, KernelRequestContext ownerContext) {
        String code = KernelResponseSupport.textOrNull(kernelNode, "code");
        if (kernelOrgId == null || agency.getKernelAgencyId() == null || !hasText(code)) {
            return pending(agency, "code Kernel de l'agence inconnu");
        }
        return patch(kernelOrgId, agency, kernelNode, ownerContext);
    }

    /**
     * Champs de {@code UpdateAgencyRequest}. Vérifié sur le Kernel dev : le PATCH d'agence REMPLACE l'agence
     * entière (un champ omis est effacé) et plante (500) sans {@code agencyType}. On part donc de l'agence
     * telle que le Kernel la renvoie, puis on applique les champs modifiés dans Rental.
     */
    static final List<String> UPDATABLE_FIELDS = List.of(
            "code", "ownerId", "managerId", "name", "location", "description", "transferable", "active",
            "logoUri", "logoId", "shortName", "longName", "isIndividualBusiness", "isHeadquarter", "country",
            "city", "latitude", "longitude", "openTime", "closeTime", "phone", "email", "whatsapp",
            "greetingMessage", "averageRevenue", "capitalShare", "registrationNumber", "socialNetwork",
            "taxNumber", "keywords", "isPublic", "isBusiness", "totalAffiliatedCustomers", "agencyType");

    static final String DEFAULT_AGENCY_TYPE = "BRANCH";

    /**
     * Corps complet du PATCH : agence Kernel actuelle + champs Rental (nom, ville, téléphone, email, adresse,
     * position…). La position est envoyée même à {@code null} (clé présente, valeur JSON {@code null}).
     */
    static Map<String, Object> buildUpdatePayload(AgencyEntity agency, JsonNode kernelAgency) {
        Map<String, Object> payload = new HashMap<>();
        if (kernelAgency != null && kernelAgency.isObject()) {
            for (String field : UPDATABLE_FIELDS) {
                JsonNode value = kernelAgency.get(field);
                if (value != null && !value.isNull()) {
                    payload.put(field, plain(value));
                }
            }
        }
        if (!payload.containsKey("agencyType")) {
            payload.put("agencyType", DEFAULT_AGENCY_TYPE);
        }
        payload.put("name", agency.getName());
        payload.put("shortName", agency.getName());
        payload.put("longName", agency.getName());
        putIfText(payload, "city", agency.getCity());
        putIfText(payload, "country", agency.getCountry());
        // Format international attendu par le Kernel (+237…) ; une ancienne valeur illisible part telle quelle.
        putIfText(payload, "phone", PhoneNumbers.toE164OrRaw(agency.getPhone()));
        putIfText(payload, "email", agency.getEmail());
        // Le Kernel appelle l'adresse « location » (pas de champ « address » dans UpdateAgencyRequest).
        putIfText(payload, "location", agency.getAddress());
        // Position : celle de Rental fait foi (la synchro reprend celle du Kernel tant qu'aucune modification
        // locale n'est en attente). Toujours envoyée, null compris : « Retirer la position » l'efface aussi
        // dans le Kernel au lieu de recopier l'ancienne valeur.
        payload.put("latitude", agency.getLatitude());
        payload.put("longitude", agency.getLongitude());
        return payload;
    }

    private Mono<AgencyEntity> patch(
            UUID kernelOrgId, AgencyEntity agency, JsonNode kernelAgency, KernelRequestContext ctx) {
        return kernelOrganizationAdapter
                .updateAgency(kernelOrgId, agency.getKernelAgencyId(), buildUpdatePayload(agency, kernelAgency), ctx)
                .timeout(PUSH_TIMEOUT)
                .then(Mono.defer(() -> {
                    agency.setKernelSyncPending(false);
                    log.info("[kernel-agency-push] agence {} poussée au Kernel ({})",
                            agency.getId(), agency.getKernelAgencyId());
                    return agencyRepository.save(agency);
                }))
                .onErrorResume(ex -> pending(agency, describe(ex)));
    }

    private Mono<AgencyEntity> pending(AgencyEntity agency, String reason) {
        // Déjà vrai en base (posé avant l'envoi) ; on le rétablit en mémoire si l'échec suit un succès partiel.
        agency.setKernelSyncPending(true);
        log.warn("[kernel-agency-push] modification de l'agence {} (Kernel {}) non envoyée au Kernel, "
                        + "gardée en attente : {}",
                agency.getId(), agency.getKernelAgencyId(), reason);
        return Mono.just(agency);
    }

    /** Agence telle que listée par le Kernel (fournit le {@code code} et les champs à conserver). */
    private Mono<JsonNode> findKernelAgency(UUID kernelOrgId, UUID kernelAgencyId, KernelRequestContext ctx) {
        return kernelOrganizationAdapter.listAgencies(kernelOrgId, ctx)
                .filter(node -> kernelAgencyId.toString().equalsIgnoreCase(
                        KernelResponseSupport.textOrNull(node, "id")))
                .next()
                .filter(node -> hasText(KernelResponseSupport.textOrNull(node, "code")))
                .timeout(PUSH_TIMEOUT);
    }

    /**
     * Jeton Kernel du propriétaire de l'organisation (et tenant de son espace), renouvelé si besoin ;
     * vide s'il n'a pas de session, erreur si elle a expiré (l'agence reste alors en attente).
     */
    private Mono<KernelRequestContext> ownerContext(OrganizationEntity org) {
        if (org.getOwnerId() == null) {
            return Mono.empty();
        }
        return userRepository.findById(org.getOwnerId())
                .flatMap(owner -> kernelSessionStore.freshSession(owner.getEmail()))
                .map(session -> KernelRequestContext.builder()
                        .bearerToken(Optional.of(session.accessToken()))
                        .tenantId(Optional.ofNullable(session.tenantId()))
                        .organizationId(Optional.of(org.getKernelOrganizationId()))
                        .userSession(true)
                        .build());
    }

    private static boolean isLinked(OrganizationEntity org, AgencyEntity agency) {
        return org != null && org.getKernelOrganizationId() != null && agency.getKernelAgencyId() != null;
    }

    /** Valeur JSON simple (texte, nombre, booléen) en objet Java ; tableaux et objets gardés tels quels. */
    private static Object plain(JsonNode value) {
        if (value.isTextual()) {
            return value.asText();
        }
        if (value.isBoolean()) {
            return value.asBoolean();
        }
        if (value.isNumber()) {
            return value.numberValue();
        }
        return value;
    }

    private static void putIfText(Map<String, Object> payload, String key, String value) {
        if (hasText(value)) {
            payload.put(key, value.trim());
        }
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * Type de l'erreur et code Kernel éventuel (préfixe « CODE: » des messages de l'adaptateur HTTP) :
     * ni jeton, ni corps de réponse, ni valeur saisie.
     */
    private static String describe(Throwable ex) {
        String message = ex.getMessage() != null ? ex.getMessage() : "";
        int colon = message.indexOf(':');
        String code = colon > 0 && colon <= 60 ? message.substring(0, colon) : "";
        return ex.getClass().getSimpleName() + (code.isEmpty() ? "" : " — " + code);
    }
}
