package com.yowyob.easyrental.modules.onboarding.domain.port.in;

import com.yowyob.easyrental.modules.onboarding.dto.BusinessProfileRequest;
import com.yowyob.easyrental.modules.onboarding.dto.ChallengeResponse;
import com.yowyob.easyrental.modules.onboarding.dto.OnboardingOrganizationRequest;
import com.yowyob.easyrental.modules.onboarding.dto.OnboardingStatusResponse;
import com.yowyob.easyrental.modules.onboarding.dto.OrganizationCreationResponse;
import com.yowyob.easyrental.modules.onboarding.dto.PhoneVerificationRequest;
import com.yowyob.easyrental.modules.onboarding.dto.VerificationCodeRequest;
import reactor.core.publisher.Mono;

/**
 * Assistant d'inscription du propriétaire connecté (rôle ORGANIZATION) :
 * Téléphone → Profil professionnel → Organisation → Double authentification.
 */
public interface OwnerOnboardingUseCase {

    Mono<OnboardingStatusResponse> status();

    Mono<ChallengeResponse> requestPhoneCode(PhoneVerificationRequest request);

    Mono<OnboardingStatusResponse> confirmPhone(VerificationCodeRequest request);

    Mono<OnboardingStatusResponse> saveBusinessProfile(BusinessProfileRequest request);

    Mono<OrganizationCreationResponse> createOrganization(OnboardingOrganizationRequest request);

    Mono<ChallengeResponse> requestMfaCode();

    Mono<OnboardingStatusResponse> confirmMfa(VerificationCodeRequest request);
}
