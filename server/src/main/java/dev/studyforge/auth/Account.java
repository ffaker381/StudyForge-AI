package dev.studyforge.auth;

import java.util.List;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.User;

public final class Account extends User {
    private final long id;

    Account(AppUser user) {
        super(
                user.getLoginName(),
                user.getPasswordHash(),
                "ACTIVE".equals(user.getStatus()),
                true,
                true,
                true,
                List.of(new SimpleGrantedAuthority("ROLE_USER")));
        this.id = user.getId();
    }

    public long id() {
        return id;
    }
}
