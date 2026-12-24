package com.yowyob.easyrental.shared.exception;

import org.springframework.http.HttpStatus;

/**
 * Erreur métier qui porte son propre code HTTP (409, 428, 429, 503…) et un message lisible
 * par l'utilisateur, renvoyée telle quelle dans {@code ErrorResponse}.
 */
public class HttpStatusException extends BusinessException {

    private final HttpStatus status;

    public HttpStatusException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus getStatus() {
        return status;
    }
}
