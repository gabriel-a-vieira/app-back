package utils.security;

import com.softix.app_back.config.JWTUserData;
import com.softix.app_back.shared.exception.BusinessException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

public final class SecurityUtils {

    private SecurityUtils() {}

    public static JWTUserData currentUser() {

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();

        if (auth == null || !(auth.getPrincipal() instanceof JWTUserData)) {
            return null;
        }

        return (JWTUserData) auth.getPrincipal();

    }

    public static String userId() {
        return currentUser().userId();
    }

    public static String companyId() {
        return currentUser().companyId();
    }

    public static String role() {
        return currentUser().role();
    }

    public static boolean isMasterAdmin() {
        JWTUserData user = currentUser();
        return user != null && "MASTER_ADMIN".equalsIgnoreCase(user.role());
    }

    /**
     * Whether the logged-in user may touch a record of the given company. Must be
     * checked on every lookup by id: Hibernate's tenant filter only applies to
     * queries, never to findById.
     */
    public static boolean canAccessCompany(String companyId) {

        JWTUserData user = currentUser();

        if (user == null) {
            return false;
        }

        return isMasterAdmin() || (user.companyId() != null && user.companyId().equals(companyId));

    }

    public static void requireMasterAdmin() {

        if (!isMasterAdmin()) {
            throw new BusinessException(HttpStatus.FORBIDDEN, "Apenas o administrador da plataforma pode executar esta ação.");
        }

    }

    public static String resolveCompanyId(String requestedCompanyId) {

        JWTUserData user = currentUser();

        if (user == null) {
            return requestedCompanyId;
        }

        if (isMasterAdmin()) {
            return requestedCompanyId;
        }

        return user.companyId();

    }

}

