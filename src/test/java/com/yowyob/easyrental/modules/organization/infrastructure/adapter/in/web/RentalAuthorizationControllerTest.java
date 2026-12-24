package com.yowyob.easyrental.modules.organization.infrastructure.adapter.in.web;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yowyob.easyrental.modules.organization.domain.port.in.RentalAuthorizationUseCase;
import com.yowyob.easyrental.modules.organization.dto.RentalAuthorizationDTO;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

@ExtendWith(MockitoExtension.class)
class RentalAuthorizationControllerTest {

    @Mock
    private RentalAuthorizationUseCase useCase;

    private WebTestClient client;
    private final UUID orgId = UUID.randomUUID();
    private final RentalAuthorizationDTO granted = new RentalAuthorizationDTO(
            "GRANTED", null, List.of("resources:write"), List.of("resources:write"), true);

    @BeforeEach
    void setUp() {
        client = WebTestClient.bindToController(new RentalAuthorizationController(useCase)).build();
    }

    @Test
    void get_renvoieLEtat() {
        when(useCase.getAuthorization(orgId)).thenReturn(Mono.just(granted));

        client.get().uri("/api/organizations/{id}/rental-authorization", orgId).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("GRANTED");
    }

    @Test
    void put_sansCorps_permissionsParDefaut() {
        when(useCase.grant(eq(orgId), isNull())).thenReturn(Mono.just(granted));

        client.put().uri("/api/organizations/{id}/rental-authorization", orgId).exchange()
                .expectStatus().isOk();

        verify(useCase).grant(eq(orgId), isNull());
    }

    @Test
    void put_avecPermissions() {
        when(useCase.grant(orgId, List.of("resources:write"))).thenReturn(Mono.just(granted));

        client.put().uri("/api/organizations/{id}/rental-authorization", orgId)
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"permissions\":[\"resources:write\"]}")
                .exchange()
                .expectStatus().isOk();

        verify(useCase).grant(orgId, List.of("resources:write"));
    }

    @Test
    void delete_retireLAcces() {
        when(useCase.revoke(orgId)).thenReturn(Mono.just(new RentalAuthorizationDTO(
                "REVOKED", null, List.of(), List.of("resources:write"), true)));

        client.delete().uri("/api/organizations/{id}/rental-authorization", orgId).exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.status").isEqualTo("REVOKED");
    }
}
