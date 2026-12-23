package com.yowyob.easyrental.modules.onboarding.infrastructure.adapter.in.web;

import com.yowyob.easyrental.modules.onboarding.domain.port.in.OwnerOnboardingUseCase;
import com.yowyob.easyrental.modules.onboarding.dto.BusinessProfileRequest;
import com.yowyob.easyrental.modules.onboarding.dto.ChallengeResponse;
import com.yowyob.easyrental.modules.onboarding.dto.OnboardingOrganizationRequest;
import com.yowyob.easyrental.modules.onboarding.dto.OnboardingStatusResponse;
import com.yowyob.easyrental.modules.onboarding.dto.OrganizationCreationResponse;
import com.yowyob.easyrental.modules.onboarding.dto.PhoneVerificationRequest;
import com.yowyob.easyrental.modules.onboarding.dto.VerificationCodeRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/** Assistant d'inscription du propriétaire connecté (JWT Rental, rôle ORGANIZATION). */
@RestController
@RequestMapping("/api/owner-onboarding")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ORGANIZATION')")
public class OwnerOnboardingController {

    private final OwnerOnboardingUseCase onboardingUseCase;

    @GetMapping("/status")
    public Mono<OnboardingStatusResponse> status() {
        return onboardingUseCase.status();
    }

    @PostMapping("/phone/request")
    public Mono<ChallengeResponse> requestPhoneCode(@RequestBody PhoneVerificationRequest request) {
        return onboardingUseCase.requestPhoneCode(request);
    }

    @PostMapping("/phone/confirm")
    public Mono<OnboardingStatusResponse> confirmPhone(@RequestBody VerificationCodeRequest request) {
        return onboardingUseCase.confirmPhone(request);
    }

    @PostMapping("/business-profile")
    public Mono<OnboardingStatusResponse> saveBusinessProfile(@RequestBody BusinessProfileRequest request) {
        return onboardingUseCase.saveBusinessProfile(request);
    }

    @PostMapping("/organization")
    public Mono<OrganizationCreationResponse> createOrganization(@RequestBody OnboardingOrganizationRequest request) {
        return onboardingUseCase.createOrganization(request);
    }

    @PostMapping("/mfa/request")
    public Mono<ChallengeResponse> requestMfaCode() {
        return onboardingUseCase.requestMfaCode();
    }

    @PostMapping("/mfa/confirm")
    public Mono<OnboardingStatusResponse> confirmMfa(@RequestBody VerificationCodeRequest request) {
        return onboardingUseCase.confirmMfa(request);
    }
}
