package com.yowyob.easyrental.modules.onboarding.application;

import com.yowyob.easyrental.kernel.config.KernelClientProperties;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import com.yowyob.easyrental.modules.onboarding.domain.KernelCallException;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.SignUpCommand;
import com.yowyob.easyrental.modules.onboarding.domain.port.out.OwnerOnboardingKernelPort.SignUpResult;
import com.yowyob.easyrental.modules.onboarding.dto.OwnerSignupRequest;
import com.yowyob.easyrental.modules.onboarding.dto.OwnerSignupResponse;
import com.yowyob.easyrental.shared.exception.HttpStatusException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OwnerSignupUseCaseImplTest {

    private static final String PASSWORD = "Secret#2026x";

    @Mock
    private OwnerOnboardingKernelPort kernelPort;
    @Mock
    private UserRepositoryPort userRepository;

    private KernelClientProperties properties;
    private OwnerSignupUseCaseImpl useCase;

    @BeforeEach
    void setUp() {
        properties = new KernelClientProperties();
        properties.setIntegrationEnabled(true);
        useCase = new OwnerSignupUseCaseImpl(kernelPort, userRepository, properties);
        lenient().when(userRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
    }

    @Test
    void inscription_creeLeCompteKernelEtLUtilisateurLocal() {
        when(userRepository.findByEmail("jean@gmail.com")).thenReturn(Mono.empty());
        when(kernelPort.signUp(any())).thenReturn(Mono.just(new SignUpResult("jean.dupont", "jean@gmail.com",
                "jean.dupont@yowyob.com", "EMAIL_VERIFICATION_REQUIRED", "2f3c3b0e-8f7d-4b9a-9a55-0e2d7c9b1a11")));

        OwnerSignupResponse response = useCase.signup(new OwnerSignupRequest(" Jean ", "Dupont", "Jean@Gmail.com",
                PASSWORD, "FREELANCE")).block();

        assertThat(response.username()).isEqualTo("jean.dupont");
        assertThat(response.yowyobEmail()).isEqualTo("jean.dupont@yowyob.com");
        assertThat(response.status()).isEqualTo("EMAIL_VERIFICATION_REQUIRED");

        ArgumentCaptor<SignUpCommand> command = ArgumentCaptor.forClass(SignUpCommand.class);
        verify(kernelPort).signUp(command.capture());
        assertThat(command.getValue().username()).isEqualTo("jean.dupont");
        assertThat(command.getValue().email()).isEqualTo("jean@gmail.com");
        assertThat(command.getValue().firstName()).isEqualTo("Jean");

        ArgumentCaptor<UserEntity> saved = ArgumentCaptor.forClass(UserEntity.class);
        verify(userRepository).save(saved.capture());
        UserEntity user = saved.getValue();
        assertThat(user.getRole()).isEqualTo("ORGANIZATION");
        assertThat(user.getEmail()).isEqualTo("jean@gmail.com");
        assertThat(user.getKernelPrincipal()).isEqualTo("jean.dupont");
        assertThat(user.getKernelUserId()).hasToString("2f3c3b0e-8f7d-4b9a-9a55-0e2d7c9b1a11");
        assertThat(user.getAccountType()).isEqualTo("FREELANCE");
        assertThat(user.getFirstname()).isEqualTo("Jean");
        assertThat(user.getPassword()).isNull();
        assertThat(user.isNew()).isTrue();
    }

    @Test
    void typeOrganisation_accountTypeCompany() {
        when(userRepository.findByEmail("org@gmail.com")).thenReturn(Mono.empty());
        when(kernelPort.signUp(any())).thenReturn(Mono.just(new SignUpResult("a.b", "org@gmail.com", null,
                null, null)));

        OwnerSignupResponse response = useCase.signup(new OwnerSignupRequest("A", "B", "org@gmail.com", PASSWORD,
                null)).block();

        assertThat(response.status()).isEqualTo("EMAIL_VERIFICATION_REQUIRED");
        ArgumentCaptor<UserEntity> saved = ArgumentCaptor.forClass(UserEntity.class);
        verify(userRepository).save(saved.capture());
        assertThat(saved.getValue().getAccountType()).isEqualTo("COMPANY");
    }

    @Test
    void motDePasseFaible_refuseSansAppelKernel() {
        StepVerifier.create(useCase.signup(new OwnerSignupRequest("A", "B", "a@gmail.com", "secret123", null)))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h
                        && h.getStatus() == HttpStatus.BAD_REQUEST && h.getMessage().contains("10 caractères"))
                .verify();
        verify(kernelPort, never()).signUp(any());
        assertThat(OwnerSignupUseCaseImpl.isStrongPassword("Abcdefgh1!")).isTrue();
        assertThat(OwnerSignupUseCaseImpl.isStrongPassword("Abcdefgh12")).isFalse();
    }

    @Test
    void typeInvalide_refuse() {
        StepVerifier.create(useCase.signup(new OwnerSignupRequest("A", "B", "a@gmail.com", PASSWORD, "AGENCE")))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h
                        && h.getStatus() == HttpStatus.BAD_REQUEST)
                .verify();
    }

    @Test
    void emailDejaConnuLocalement_409() {
        when(userRepository.findByEmail("a@gmail.com")).thenReturn(Mono.just(UserEntity.builder()
                .id(java.util.UUID.randomUUID()).email("a@gmail.com").build()));

        StepVerifier.create(useCase.signup(new OwnerSignupRequest("A", "B", "a@gmail.com", PASSWORD, null)))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h && h.getStatus() == HttpStatus.CONFLICT)
                .verify();
        verify(kernelPort, never()).signUp(any());
    }

    @Test
    void inscriptionEnAttente_renvoyeeAuKernelEtUtilisateurMisAJour() {
        java.util.UUID pendingId = java.util.UUID.randomUUID();
        UserEntity pending = UserEntity.builder().id(pendingId).email("a@gmail.com").role("ORGANIZATION").build();
        when(userRepository.findByEmail("a@gmail.com")).thenReturn(Mono.just(pending));
        when(kernelPort.signUp(any())).thenReturn(Mono.just(new SignUpResult("ali.ba", "a@gmail.com",
                "ali.ba@yowyob.com", "EMAIL_VERIFICATION_REQUIRED", java.util.UUID.randomUUID().toString())));

        StepVerifier.create(useCase.signup(new OwnerSignupRequest("Ali", "Ba", "a@gmail.com", PASSWORD, null)))
                .expectNextCount(1)
                .verifyComplete();
        ArgumentCaptor<UserEntity> saved = ArgumentCaptor.forClass(UserEntity.class);
        verify(userRepository).save(saved.capture());
        assertThat(saved.getValue().getId()).isEqualTo(pendingId);
        assertThat(saved.getValue().isNew()).isFalse();
        assertThat(saved.getValue().getKernelUserId()).isNotNull();
    }

    @Test
    void inscriptionEnAttente_kernel409_messageVerifierEmail() {
        UserEntity pending = UserEntity.builder().id(java.util.UUID.randomUUID()).email("a@gmail.com")
                .role("ORGANIZATION").build();
        when(userRepository.findByEmail("a@gmail.com")).thenReturn(Mono.just(pending));
        when(kernelPort.signUp(any())).thenReturn(Mono.error(new KernelCallException("SIGN_UP", 409, "USER_EXISTS")));

        StepVerifier.create(useCase.signup(new OwnerSignupRequest("Ali", "Ba", "a@gmail.com", PASSWORD, null)))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h && h.getStatus() == HttpStatus.CONFLICT
                        && ex.getMessage().contains("email de vérification"))
                .verify();
        verify(userRepository, never()).save(any());
    }

    @Test
    void kernel409_409SansUtilisateurLocal() {
        when(userRepository.findByEmail("a@gmail.com")).thenReturn(Mono.empty());
        when(kernelPort.signUp(any())).thenReturn(Mono.error(new KernelCallException("SIGN_UP", 409, "USER_EXISTS")));

        StepVerifier.create(useCase.signup(new OwnerSignupRequest("A", "B", "a@gmail.com", PASSWORD, null)))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h && h.getStatus() == HttpStatus.CONFLICT)
                .verify();
        verify(userRepository, never()).save(any());
        // Identifiant de base puis deux identifiants suffixés : tous refusés → c'est l'email.
        verify(kernelPort, org.mockito.Mockito.times(1 + OwnerSignupUseCaseImpl.MAX_USERNAME_RETRIES)).signUp(any());
    }

    @Test
    void identifiantDejaPris_nouvelEssaiAvecSuffixe() {
        when(userRepository.findByEmail("p@gmail.com")).thenReturn(Mono.empty());
        when(kernelPort.signUp(any()))
                .thenReturn(Mono.error(new KernelCallException("SIGN_UP", 409, "CONFLICT")))
                .thenAnswer(inv -> Mono.just(new SignUpResult(null, "p@gmail.com", null, null,
                        java.util.UUID.randomUUID().toString())));

        StepVerifier.create(useCase.signup(new OwnerSignupRequest("Passo", "Bryan", "p@gmail.com", PASSWORD, null)))
                .assertNext(r -> assertThat(r.username()).matches("passo\\.bryan\\d{3}"))
                .verifyComplete();
        ArgumentCaptor<UserEntity> saved = ArgumentCaptor.forClass(UserEntity.class);
        verify(userRepository).save(saved.capture());
        assertThat(saved.getValue().getKernelPrincipal()).matches("passo\\.bryan\\d{3}");
    }

    @Test
    void suffixe_respecteLaLongueurMaximale() {
        String base = "a".repeat(32);
        assertThat(OwnerSignupUseCaseImpl.withSuffix(base)).hasSize(32).matches("a{29}\\d{3}");
    }

    @Test
    void kernelTropLent_utilisateurLocalCreeEt504() {
        when(userRepository.findByEmail("a@gmail.com")).thenReturn(Mono.empty());
        when(kernelPort.signUp(any())).thenReturn(Mono.error(new KernelCallException("SIGN_UP", 0, "TIMEOUT")));

        StepVerifier.create(useCase.signup(new OwnerSignupRequest("Ali", "Ba", "a@gmail.com", PASSWORD, null)))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h
                        && h.getStatus() == HttpStatus.GATEWAY_TIMEOUT)
                .verify();
        ArgumentCaptor<UserEntity> saved = ArgumentCaptor.forClass(UserEntity.class);
        verify(userRepository).save(saved.capture());
        assertThat(saved.getValue().getKernelPrincipal()).isEqualTo("ali.ba");
    }

    @Test
    void integrationDesactivee_erreurClaire() {
        properties.setIntegrationEnabled(false);

        StepVerifier.create(useCase.signup(new OwnerSignupRequest("A", "B", "a@gmail.com", PASSWORD, null)))
                .expectErrorMatches(ex -> ex instanceof HttpStatusException h && h.getMessage().contains("Kernel"))
                .verify();
    }
}
