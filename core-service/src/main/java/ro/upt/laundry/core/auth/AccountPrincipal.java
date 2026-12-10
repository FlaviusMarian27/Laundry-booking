package ro.upt.laundry.core.auth;

import org.springframework.http.HttpStatus;
import ro.upt.laundry.core.exception.ApiException;
import ro.upt.laundry.core.model.UserRole;

import java.io.Serializable;

public record AccountPrincipal(Long id, String name, UserRole role) implements Serializable {
    public boolean admin() {
        return role == UserRole.ADMIN;
    }

    public void requireSelf(Long suppliedId) {
        if (suppliedId != null && !id.equals(suppliedId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Poți folosi doar contul propriu.");
        }
    }
}
