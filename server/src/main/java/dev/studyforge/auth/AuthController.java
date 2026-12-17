package dev.studyforge.auth;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
class AuthController {
    private final UserMapper users;
    private final PasswordEncoder encoder;

    record Registration(
            @NotBlank @Pattern(regexp = "[a-zA-Z0-9_]{3,32}") String username,
            @NotBlank @Size(min = 8, max = 72) String password) {}

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, String> register(@Valid @RequestBody Registration body) {
        if (body.password().getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "密码最多 72 个 UTF-8 字节");
        }
        AppUser user = new AppUser();
        user.setLoginName(body.username().toLowerCase(Locale.ROOT));
        user.setPasswordHash(encoder.encode(body.password()));
        try {
            users.insert(user);
        } catch (org.springframework.dao.DuplicateKeyException duplicate) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "用户名已存在");
        }
        return Map.of("username", user.getLoginName());
    }

    record SessionInfo(String username, String csrf) {}

    @GetMapping("/session")
    SessionInfo session(@AuthenticationPrincipal Account user, CsrfToken token) {
        return new SessionInfo(user == null ? null : user.getUsername(), token.getToken());
    }
}
