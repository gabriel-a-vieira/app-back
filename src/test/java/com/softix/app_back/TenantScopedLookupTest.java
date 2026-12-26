package com.softix.app_back;

import com.softix.app_back.client.Client;
import com.softix.app_back.client.ClientRepository;
import com.softix.app_back.client.ClientService;
import com.softix.app_back.config.JWTUserData;
import com.softix.app_back.service_offering.ServiceOffering;
import com.softix.app_back.service_offering.ServiceOfferingRepository;
import com.softix.app_back.service_offering.ServiceOfferingService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Clients and services of another company must look like they don't exist, to read or to update. */
class TenantScopedLookupTest {

    @BeforeEach
    void authenticate() {
        JWTUserData user = JWTUserData.builder().userId("user-1").companyId("own-company").role("COMPANY_ADMIN").build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void client() {

        Client other = new Client();
        other.setCompanyId("other-company");
        ClientRepository repository = mock(ClientRepository.class);
        when(repository.findById("client-1")).thenReturn(Optional.of(other));
        ClientService service = new ClientService(repository, null, null, null, null, null);

        assertThatThrownBy(() -> service.findById("client-1")).hasMessageContaining("nao encontrado");
        assertThatThrownBy(() -> service.update("client-1", null)).hasMessageContaining("nao encontrado");
        verify(repository, never()).save(any());
    }

    @Test
    void serviceOffering() {

        ServiceOffering other = new ServiceOffering();
        other.setCompanyId("other-company");
        ServiceOfferingRepository repository = mock(ServiceOfferingRepository.class);
        when(repository.findById("service-1")).thenReturn(Optional.of(other));
        ServiceOfferingService service = new ServiceOfferingService(repository, null);

        assertThatThrownBy(() -> service.findById("service-1")).hasMessageContaining("nao encontrado");
        assertThatThrownBy(() -> service.update("service-1", null)).hasMessageContaining("nao encontrado");
        verify(repository, never()).save(any());
    }

}
