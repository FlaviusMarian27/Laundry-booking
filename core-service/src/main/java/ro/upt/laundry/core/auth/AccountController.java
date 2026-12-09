package ro.upt.laundry.core.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.bind.MethodArgumentNotValidException;
import ro.upt.laundry.core.exception.ApiException;
import ro.upt.laundry.core.model.User;

@RestController
@RequestMapping("/auth")
class AccountController {
    private final AccountService accounts;
    private final HttpSessionSecurityContextRepository sessions;
    private final HttpSessionCsrfTokenRepository csrfTokens;

    AccountController(AccountService accounts, HttpSessionSecurityContextRepository sessions,
                      HttpSessionCsrfTokenRepository csrfTokens) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.csrfTokens = csrfTokens;
    }

    @GetMapping("/csrf")
    CsrfResponse csrf(CsrfToken token) {
        return new CsrfResponse(token.getToken());
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    void register(@Valid @RequestBody Registration registration) {
        if (!registration.password().equals(registration.passwordConfirmation())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Parolele introduse nu coincid.");
        }
        accounts.register(registration.firstName(), registration.lastName(), registration.email(), registration.password());
    }

    @PostMapping("/login")
    AccountPrincipal login(@Valid @RequestBody Login login, HttpServletRequest request, HttpServletResponse response) {
        AccountPrincipal account = accounts.authenticate(login.identifier(), login.password(), request.getRemoteAddr());
        request.getSession();
        request.changeSessionId();
        csrfTokens.saveToken(null, request, response);
        saveAuthentication(account, request, response);
        return account;
    }

    private void saveAuthentication(AccountPrincipal account, HttpServletRequest request, HttpServletResponse response) {
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(account, null,
                AuthorityUtils.createAuthorityList("ROLE_" + account.role().name())));
        SecurityContextHolder.setContext(context);
        sessions.saveContext(context, request, response);
    }

    @GetMapping("/session")
    AccountPrincipal session(@AuthenticationPrincipal AccountPrincipal account) {
        return account;
    }

    @GetMapping("/profile")
    ProfileResponse profile(@AuthenticationPrincipal AccountPrincipal account) {
        return ProfileResponse.from(accounts.profile(account.id()));
    }

    @PutMapping("/profile")
    ProfileResponse updateProfile(@AuthenticationPrincipal AccountPrincipal account, @Valid @RequestBody StudentProfileUpdate update,
                                  HttpServletRequest request, HttpServletResponse response) {
        User user = accounts.updateProfile(account.id(), update);
        saveAuthentication(new AccountPrincipal(account.id(), user.getName(), account.role()), request, response);
        return ProfileResponse.from(user);
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail invalidField(MethodArgumentNotValidException error) {
        var field = error.getBindingResult().getFieldError();
        String message = field == null ? "Verifică datele introduse." : switch (field.getField()) {
            case "firstName", "lastName" -> "Prenumele și numele sunt obligatorii și pot avea cel mult 49 de caractere fiecare.";
            case "email" -> "Introdu o adresă de email validă.";
            case "faculty", "specialization", "academicYear", "dorm" -> "Completează fiecare detaliu în cel mult 100 de caractere.";
            case "photo" -> "Alege o imagine JPG, PNG sau WebP de maximum 1,5 MB.";
            case "password", "passwordConfirmation" -> error.getTarget() instanceof Registration
                    ? "Parola trebuie să aibă între 8 și 128 de caractere."
                    : "Introdu parola contului.";
            default -> "Verifică datele de autentificare.";
        };
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, message);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail invalidRequest() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Datele de autentificare sunt incorect formatate.");
    }

    record CsrfResponse(String token) {}
    record Login(@NotBlank @Size(max = 255) String identifier, @NotBlank @Size(max = 128) String password) {}
    record Registration(@NotBlank @Size(max = 49) String firstName, @NotBlank @Size(max = 49) String lastName,
                        @NotBlank @Email @Size(max = 255) String email,
                        @NotBlank @Size(min = 8, max = 128) String password,
                        @NotBlank @Size(min = 8, max = 128) String passwordConfirmation) {}

    record ProfileResponse(String firstName, String lastName, String email, String username, String faculty,
                           String specialization, String academicYear, String dorm, String photo) {
        static ProfileResponse from(User user) {
            return new ProfileResponse(user.getFirstName(), user.getLastName(), user.getEmail(), user.getUsername(),
                    user.getFaculty(), user.getSpecialization(), user.getAcademicYear(), user.getDorm(), user.getPhoto());
        }
    }
}
