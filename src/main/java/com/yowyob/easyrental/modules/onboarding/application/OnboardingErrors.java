package com.yowyob.easyrental.modules.onboarding.application;

import com.yowyob.easyrental.modules.onboarding.domain.KernelCallException;
import com.yowyob.easyrental.shared.exception.HttpStatusException;
import java.util.Map;
import org.springframework.http.HttpStatus;

/** Traduit les refus du Kernel en messages lisibles par le propriétaire (format ErrorResponse). */
final class OnboardingErrors {

    static final String SESSION_EXPIRED = "Votre session Yowyob a expiré. Reconnectez-vous pour continuer.";
    static final String TOO_MANY_REQUESTS = "Trop de demandes : réessayez dans une minute.";
    static final String UNAVAILABLE = "Le service Yowyob ne répond pas. Réessayez dans quelques instants.";
    static final String REFUSED = "Yowyob a refusé la demande. Vérifiez les informations et réessayez.";
    static final String KERNEL_DISABLED =
            "L'inscription Yowyob n'est pas disponible : l'intégration Kernel est désactivée sur ce serveur.";

    private OnboardingErrors() {
    }

    static HttpStatusException sessionExpired() {
        return new HttpStatusException(HttpStatus.UNAUTHORIZED, SESSION_EXPIRED);
    }

    static HttpStatusException of(HttpStatus status, String message) {
        return new HttpStatusException(status, message);
    }

    /**
     * Convertit une {@link KernelCallException} ; les autres erreurs sont renvoyées telles quelles.
     *
     * @param specific messages propres à l'opération, par code HTTP Kernel
     */
    static Throwable map(Throwable error, Map<Integer, String> specific) {
        if (!(error instanceof KernelCallException ex)) {
            return error;
        }
        int status = ex.httpStatus();
        if (specific.containsKey(status)) {
            HttpStatus httpStatus = HttpStatus.resolve(status);
            return new HttpStatusException(httpStatus != null ? httpStatus : HttpStatus.BAD_REQUEST,
                    specific.get(status));
        }
        if (status == 0 || status >= 500) {
            return new HttpStatusException(HttpStatus.SERVICE_UNAVAILABLE, UNAVAILABLE);
        }
        if (status == 401) {
            return sessionExpired();
        }
        if (status == 429) {
            return new HttpStatusException(HttpStatus.TOO_MANY_REQUESTS, TOO_MANY_REQUESTS);
        }
        return new HttpStatusException(HttpStatus.BAD_REQUEST, REFUSED);
    }
}
