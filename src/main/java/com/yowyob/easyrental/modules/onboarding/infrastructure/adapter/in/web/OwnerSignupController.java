package com.yowyob.easyrental.modules.onboarding.infrastructure.adapter.in.web;

import com.yowyob.easyrental.modules.onboarding.domain.port.in.OwnerSignupUseCase;
import com.yowyob.easyrental.modules.onboarding.dto.OwnerSignupRequest;
import com.yowyob.easyrental.modules.onboarding.dto.OwnerSignupResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** Inscription publique d'un propriétaire (route sous {@code /auth/**}, donc sans authentification). */
@RestController
@RequestMapping("/auth/owner")
@RequiredArgsConstructor
public class OwnerSignupController {

    private final OwnerSignupUseCase ownerSignupUseCase;

    @PostMapping("/signup")
    public Mono<ResponseEntity<OwnerSignupResponse>> signup(@RequestBody OwnerSignupRequest request) {
        return ownerSignupUseCase.signup(request)
                .map(body -> ResponseEntity.status(HttpStatus.CREATED).body(body));
    }
}
