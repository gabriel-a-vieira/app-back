package com.softix.app_back.auth;

import com.softix.app_back.user.User;
import com.softix.app_back.user.UserRepository;
import com.softix.app_back.user.UserRole;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The public sign-up must only ever create end customers, whatever the request body says. */
class AuthControllerTest {

    @Test
    void register_ignoresRoleAndCompanySentInTheBody() throws Exception {

        UserRepository userRepository = mock(UserRepository.class);
        AuthController controller = new AuthController(userRepository, mock(PasswordEncoder.class), null, null, null);

        MockMvcBuilders.standaloneSetup(controller).build()
                .perform(post("/auth/register").contentType(MediaType.APPLICATION_JSON).content("""
                        {"name": "Ana", "email": "ana@teste.com", "password": "123456",
                         "role": "MASTER_ADMIN", "companyId": "company-1"}
                        """))
                .andExpect(status().isCreated());

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());
        assertThat(captor.getValue().getRole()).isEqualTo(UserRole.CLIENT);
        assertThat(captor.getValue().getCompanyId()).isNull();
    }

}
