package com.softix.app_back.user;

import com.softix.app_back.client.ClientRepository;
import com.softix.app_back.person.PersonService;
import com.softix.app_back.professional.ProfessionalRepository;
import com.softix.app_back.config.JWTUserData;
import com.softix.app_back.shared.exception.BusinessException;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Covers UserService's CRUD logic: duplicate-email guards on create/update,
 * that update() leaves the password untouched when none is supplied, and
 * that findById/update throw a clear 404 for an unknown id or one
 * from another company (TenantAspect does not cover findById), and that nobody
 * can grant, edit or remove a role above their own.
 */
@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private ClientRepository clientRepository;

    @Mock
    private ProfessionalRepository professionalRepository;

    @Mock
    private PersonService personService;

    @Mock
    private PasswordEncoder passwordEncoder;

    @InjectMocks
    private UserService userService;

    private static final String USER_ID = "user-1";
    private static final String COMPANY_ID = "company-1";

    @BeforeEach
    void authenticate() {
        authenticateAs("COMPANY_ADMIN", COMPANY_ID);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private void authenticateAs(String role, String companyId) {
        JWTUserData user = JWTUserData.builder().userId("caller-1").companyId(companyId).role(role).email("caller@softix.com").build();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(user, null));
    }

    private User buildUser() {
        User user = new User();
        user.setId(USER_ID);
        user.setCompanyId(COMPANY_ID);
        user.setName("Ana Souza");
        user.setEmail("ana@softix.com");
        user.setPassword("hashed-old-password");
        user.setRole(UserRole.PROFESSIONAL);
        return user;
    }

    @Test
    void createUser_throwsBadRequest_whenEmailAlreadyExists() {
        CreateUserRequest request = new CreateUserRequest("Ana", "ana@softix.com", "123456", UserRole.PROFESSIONAL, null, null, null, null);

        when(userRepository.existsByEmailIgnoreCase("ana@softix.com")).thenReturn(true);

        assertThatThrownBy(() -> userService.createUser(request))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getStatus())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        verify(userRepository, never()).save(any());
    }

    @Test
    void createUser_encodesPasswordAndSavesTheNewUser() {
        CreateUserRequest request = new CreateUserRequest("Ana", "ana@softix.com", "123456", UserRole.PROFESSIONAL, null, null, null, null);

        when(userRepository.existsByEmailIgnoreCase("ana@softix.com")).thenReturn(false);
        when(passwordEncoder.encode("123456")).thenReturn("hashed-password");

        userService.createUser(request);

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());

        assertThat(captor.getValue().getEmail()).isEqualTo("ana@softix.com");
        assertThat(captor.getValue().getPassword()).isEqualTo("hashed-password");
        assertThat(captor.getValue().getRole()).isEqualTo(UserRole.PROFESSIONAL);
    }

    @Test
    void findById_throwsNotFound_whenUserDoesNotExist() {
        when(userRepository.findById(USER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> userService.findById(USER_ID))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getStatus())
                .isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void findAll_mapsThePageOfEntitiesToResponses() {
        User user = buildUser();

        when(userRepository.findAdvanced(any(), any(), any()))
                .thenReturn(new PageImpl<>(List.of(user)));

        var result = userService.findAll("ana", null, PageRequest.of(0, 10));

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).id()).isEqualTo(USER_ID);
    }

    @Test
    void update_throwsBadRequest_whenNewEmailBelongsToAnotherUser() {
        UpdateUserRequest request = new UpdateUserRequest("Ana Souza", "outra@softix.com", UserRole.PROFESSIONAL, null, null, null, null);

        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(buildUser()));
        when(userRepository.existsByEmailIgnoreCase("outra@softix.com")).thenReturn(true);

        assertThatThrownBy(() -> userService.update(USER_ID, request))
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getStatus())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        verify(userRepository, never()).save(any());
    }

    @Test
    void update_keepsThePreviousPassword_whenNoneIsProvided() {
        UpdateUserRequest request = new UpdateUserRequest("Ana Souza", "ana@softix.com", UserRole.COMPANY_ADMIN, "  ", null, null, null);

        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(buildUser()));

        userService.update(USER_ID, request);

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());

        assertThat(captor.getValue().getPassword()).isEqualTo("hashed-old-password");
        assertThat(captor.getValue().getRole()).isEqualTo(UserRole.COMPANY_ADMIN);

        verify(passwordEncoder, never()).encode(any());
    }

    @Test
    void update_encodesAndReplacesThePassword_whenOneIsProvided() {
        UpdateUserRequest request = new UpdateUserRequest("Ana Souza", "ana@softix.com", UserRole.PROFESSIONAL, "novaSenha123", null, null, null);

        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(buildUser()));
        when(passwordEncoder.encode("novaSenha123")).thenReturn("hashed-new-password");

        userService.update(USER_ID, request);

        ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(captor.capture());

        assertThat(captor.getValue().getPassword()).isEqualTo("hashed-new-password");
    }

    @Test
    void deleteMany_ignoresUsersFromOtherCompanies() {
        User own = buildUser();
        User other = buildUser();
        other.setId("user-2");
        other.setCompanyId("company-2");
        when(userRepository.findAllById(List.of(USER_ID, "user-2"))).thenReturn(List.of(own, other));

        userService.deleteMany(List.of(USER_ID, "user-2"));

        verify(userRepository).deleteAll(List.of(own));
    }

    @Test
    void findByIdAndUpdate_returnNotFoundForAnotherCompanysUser() {
        authenticateAs("COMPANY_ADMIN", "company-2");
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(buildUser()));

        assertFailsWith(() -> userService.findById(USER_ID), HttpStatus.NOT_FOUND);
        assertFailsWith(() -> userService.update(USER_ID, updateTo(UserRole.PROFESSIONAL)), HttpStatus.NOT_FOUND);
        verify(userRepository, never()).save(any());
    }

    @Test
    void onlyMasterAdminGrantsMasterAdmin() {
        lenient().when(userRepository.findById(USER_ID)).thenReturn(Optional.of(buildUser()));

        assertFailsWith(() -> userService.createUser(createWith(UserRole.MASTER_ADMIN, null)), HttpStatus.FORBIDDEN);
        assertFailsWith(() -> userService.update(USER_ID, updateTo(UserRole.MASTER_ADMIN)), HttpStatus.FORBIDDEN);

        authenticateAs("MASTER_ADMIN", null);
        userService.createUser(createWith(UserRole.MASTER_ADMIN, null));
        verify(userRepository).save(any());
    }

    @Test
    void aProfessionalCannotPromoteThemselvesNorTouchACompanyAdmin() {
        authenticateAs("PROFESSIONAL", COMPANY_ID);
        User admin = buildUser();
        admin.setRole(UserRole.COMPANY_ADMIN);
        when(userRepository.findById(USER_ID)).thenReturn(Optional.of(buildUser()), Optional.of(admin));
        when(userRepository.findAllById(List.of(USER_ID))).thenReturn(List.of(admin));

        assertFailsWith(() -> userService.update(USER_ID, updateTo(UserRole.COMPANY_ADMIN)), HttpStatus.FORBIDDEN);
        assertFailsWith(() -> userService.update(USER_ID, updateTo(UserRole.PROFESSIONAL)), HttpStatus.FORBIDDEN);
        assertFailsWith(() -> userService.deleteMany(List.of(USER_ID)), HttpStatus.FORBIDDEN);
        verify(userRepository, never()).deleteAll(any());
    }

    @Test
    void createUser_requiresACompanyForStaffRoles() {
        authenticateAs("MASTER_ADMIN", null);

        assertFailsWith(() -> userService.createUser(createWith(UserRole.COMPANY_ADMIN, null)), HttpStatus.BAD_REQUEST);
    }

    private CreateUserRequest createWith(UserRole role, String companyId) {
        return new CreateUserRequest("Ana", "nova@softix.com", "123456", role, companyId, null, null, null);
    }

    private UpdateUserRequest updateTo(UserRole role) {
        return new UpdateUserRequest("Ana Souza", "ana@softix.com", role, null, null, null, null);
    }

    private void assertFailsWith(ThrowingCallable call, HttpStatus expected) {
        assertThatThrownBy(call)
                .isInstanceOf(BusinessException.class)
                .extracting(ex -> ((BusinessException) ex).getStatus())
                .isEqualTo(expected);
    }
}
