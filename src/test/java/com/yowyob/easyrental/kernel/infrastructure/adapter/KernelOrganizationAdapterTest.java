package com.yowyob.easyrental.kernel.infrastructure.adapter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.yowyob.easyrental.kernel.domain.KernelRequestContext;
import com.yowyob.easyrental.kernel.domain.port.out.KernelHttpPort;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

@ExtendWith(MockitoExtension.class)
class KernelOrganizationAdapterTest {

    @Mock
    private KernelHttpPort kernelHttpPort;

    @Test
    void updateAgency_envoieUnPatchSurLAgenceDeLOrganisation() {
        KernelOrganizationAdapter adapter = new KernelOrganizationAdapter(kernelHttpPort);
        UUID orgId = UUID.randomUUID();
        UUID agencyId = UUID.randomUUID();
        Map<String, Object> payload = Map.of("code", "AG-1", "name", "Agence");
        KernelRequestContext ownerCtx = KernelRequestContext.builder()
                .bearerToken(Optional.of("space-token")).tenantId(Optional.of("tenant-espace")).build();
        String path = "/api/organizations/" + orgId + "/agencies/" + agencyId;
        when(kernelHttpPort.patch(eq(path), eq(payload), any()))
                .thenReturn(Mono.just(new ObjectMapper().createObjectNode()));

        StepVerifier.create(adapter.updateAgency(orgId, agencyId, payload, ownerCtx))
                .expectNextCount(1)
                .verifyComplete();

        ArgumentCaptor<KernelRequestContext> ctx = ArgumentCaptor.forClass(KernelRequestContext.class);
        verify(kernelHttpPort).patch(eq(path), eq(payload), ctx.capture());
        assertThat(ctx.getValue().organizationId()).contains(orgId);
        assertThat(ctx.getValue().bearerToken()).contains("space-token");
        assertThat(ctx.getValue().tenantId()).contains("tenant-espace");
    }
}
