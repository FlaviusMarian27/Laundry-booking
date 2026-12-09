package ro.upt.laundry.core.auth;

import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ro.upt.laundry.core.exception.ApiException;
import ro.upt.laundry.core.model.User;
import ro.upt.laundry.core.repository.UserRepository;

import java.util.Base64;
import java.util.Locale;
import java.util.Set;

@Service
class AccountService {
    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "::1", "0:0:0:0:0:0:0:1");
    private final UserRepository users;
    private final PasswordEncoder passwords;
    private final String dummyHash;
    private final boolean local;

    AccountService(UserRepository users, PasswordEncoder passwords, Environment environment) {
        this.users = users;
        this.passwords = passwords;
        this.dummyHash = passwords.encode(java.util.UUID.randomUUID().toString());
        this.local = environment.acceptsProfiles(Profiles.of("local"));
    }

    void register(String firstName, String lastName, String email, String password) {
        String normalizedEmail = email.strip().toLowerCase(Locale.ROOT);
        if (users.existsByEmailIgnoreCase(normalizedEmail)) throw duplicateEmail();
        try {
            users.saveAndFlush(User.student(firstName.strip(), lastName.strip(),
                    normalizedEmail, passwords.encode(password)));
        } catch (DataIntegrityViolationException error) {
            if (users.existsByEmailIgnoreCase(normalizedEmail)) throw duplicateEmail();
            throw error;
        }
    }

    AccountPrincipal authenticate(String identifier, String password, String remoteAddress) {
        String login = identifier.strip();
        User user = (login.contains("@") ? users.findByEmailIgnoreCase(login) : users.findByUsernameIgnoreCase(login))
                .orElse(null);
        String hash = user == null ? null : user.getPasswordHash();
        boolean matches = passwords.matches(password, hash == null ? dummyHash : hash);
        if (!matches || hash == null
                || (user.isLocalDemo() && (!local || !LOOPBACK.contains(remoteAddress)))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Datele de autentificare sunt incorecte.");
        }
        return new AccountPrincipal(user.getId(), user.getName(), user.getRole());
    }

    @Transactional(readOnly = true)
    User profile(Long id) {
        return users.findById(id).orElseThrow(() ->
                new ApiException(HttpStatus.UNAUTHORIZED, "Sesiunea nu mai este valabilă. Autentifică-te din nou."));
    }

    @Transactional
    User updateProfile(Long id, StudentProfileUpdate profile) {
        User user = profile(id);
        user.editStudentProfile(profile.firstName().strip(), profile.lastName().strip(),
                optionalText(profile.faculty()), optionalText(profile.specialization()),
                optionalText(profile.academicYear()), optionalText(profile.dorm()), validatedPhoto(profile.photo()));
        return user;
    }

    private static String optionalText(String value) {
        return value == null ? "" : value.strip();
    }

    private static String validatedPhoto(String photo) {
        if (photo == null || photo.isEmpty()) return "";
        int separator = photo.indexOf(',');
        String header = separator < 0 ? "" : photo.substring(0, separator);
        if (Set.of("data:image/jpeg;base64", "data:image/png;base64", "data:image/webp;base64").contains(header)) {
            try {
                byte[] bytes = Base64.getDecoder().decode(photo.substring(separator + 1));
                if (bytes.length > 0 && bytes.length <= 1_500_000) return photo;
            } catch (IllegalArgumentException ignored) {
                // Report malformed uploads using the same validation message.
            }
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "Alege o imagine JPG, PNG sau WebP de maximum 1,5 MB.");
    }

    private ApiException duplicateEmail() {
        return new ApiException(HttpStatus.CONFLICT, "Există deja un cont cu această adresă de email.");
    }
}
