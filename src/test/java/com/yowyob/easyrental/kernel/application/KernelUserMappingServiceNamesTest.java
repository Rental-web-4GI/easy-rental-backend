package com.yowyob.easyrental.kernel.application;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.yowyob.easyrental.kernel.domain.KernelAuthClaims;
import com.yowyob.easyrental.kernel.infrastructure.adapter.KernelAuthAdapter;
import com.yowyob.easyrental.kernel.security.KernelJwtValidator;
import com.yowyob.easyrental.modules.auth.domain.UserEntity;
import com.yowyob.easyrental.modules.auth.domain.port.out.UserRepositoryPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Complétion du prénom / nom depuis le profil Yowyob quand le compte local n'a que l'email. */
@ExtendWith(MockitoExtension.class)
class KernelUserMappingServiceNamesTest {

    private static final String SUBJECT = "c61b6c00-78d7-45f0-bd05-95908e0c31f4";
    private static final ObjectMapper JSON = new ObjectMapper();

    @Mock
    private UserRepositoryPort userRepository;
    @Mock
    private KernelJwtValidator kernelJwtValidator;
    @Mock
    private KernelAuthAdapter kernelAuthAdapter;

    private KernelUserMappingService service;
    private KernelAuthClaims claims;

    @BeforeEach
    void setUp() {
        service = new KernelUserMappingService(userRepository, kernelJwtValidator, kernelAuthAdapter);
        claims = new KernelAuthClaims(SUBJECT, "fleetmanreseau.k2", Optional.of(UUID.randomUUID()),
                Optional.empty(), Optional.empty(), Optional.empty(), List.of(), List.of());
        lenient().when(userRepository.save(any())).thenAnswer(inv -> Mono.just(inv.getArgument(0)));
    }

    private static UserEntity userNamed(String first) {
        return UserEntity.builder().id(UUID.randomUUID()).email("fleetmanreseau.k2@yowyob.com")
                .firstname(first).lastname("").fullname(first).build();
    }

    private static JsonNode profile(String id) throws Exception {
        return JSON.readTree("{\"id\":\"" + id + "\",\"firstName\":\"Fleet\",\"lastName\":\"Test K2\"}");
    }

    @Test
    void prenomEgalEmail_completeDepuisLeProfilYowyob() throws Exception {
        when(kernelAuthAdapter.getCurrentUser(any())).thenReturn(Mono.just(profile(SUBJECT)));
        StepVerifier.create(service.completeNamesIfMissing(userNamed("fleetmanreseau.k2@yowyob.com"), claims, "jwt"))
                .assertNext(user -> {
                    assertThat(user.getFirstname()).isEqualTo("Fleet");
                    assertThat(user.getLastname()).isEqualTo("Test K2");
                    assertThat(user.getFullname()).isEqualTo("Fleet Test K2");
                })
                .verifyComplete();
    }

    @Test
    void nomDejaSaisiDansRental_jamaisEcrase() {
        StepVerifier.create(service.completeNamesIfMissing(userNamed("Paul"), claims, "jwt"))
                .assertNext(user -> assertThat(user.getFirstname()).isEqualTo("Paul"))
                .verifyComplete();
        verify(kernelAuthAdapter, never()).getCurrentUser(any());
    }

    @Test
    void profilDUnAutreCompte_ignore() throws Exception {
        when(kernelAuthAdapter.getCurrentUser(any())).thenReturn(Mono.just(profile(UUID.randomUUID().toString())));
        StepVerifier.create(service.completeNamesIfMissing(userNamed(""), claims, "jwt"))
                .assertNext(user -> assertThat(user.getFirstname()).isEmpty())
                .verifyComplete();
        verify(userRepository, never()).save(any());
    }

    @Test
    void erreurKernel_connexionNonBloquee() {
        when(kernelAuthAdapter.getCurrentUser(any())).thenReturn(Mono.error(new RuntimeException("503")));
        StepVerifier.create(service.completeNamesIfMissing(userNamed(null), claims, "jwt"))
                .assertNext(user -> assertThat(user.getFirstname()).isNull())
                .verifyComplete();
    }
}
