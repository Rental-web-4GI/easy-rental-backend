package com.yowyob.easyrental.kernel.domain;

import com.yowyob.easyrental.shared.exception.HttpStatusException;
import org.springframework.http.HttpStatus;

/**
 * La session Kernel d'un propriétaire n'est plus utilisable (refresh token expiré, révoqué ou
 * absent) : la session a été effacée et l'utilisateur doit se reconnecter. Renvoyée en HTTP 401,
 * que le frontend traite comme une fin de session (retour à la connexion).
 */
public class KernelSessionExpiredException extends HttpStatusException {

    public static final String MESSAGE = "SESSION_EXPIRED: Session Yowyob expirée, reconnectez-vous.";

    public KernelSessionExpiredException() {
        super(HttpStatus.UNAUTHORIZED, MESSAGE);
    }
}
