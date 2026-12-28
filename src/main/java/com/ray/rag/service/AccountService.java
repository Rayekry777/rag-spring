package com.ray.rag.service;

import cn.dev33.satoken.stp.StpUtil;
import com.ray.rag.exception.BizException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** 使用数据库账户登录，禁用账户及角色变化在下次请求生效。 */
@Service
@RequiredArgsConstructor
public class AccountService {
    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
    private final String dummy = encoder.encode(java.util.UUID.randomUUID().toString());

    public record Principal(long id, String department, String role) {}
    public record Token(String access_token, String token_type, long expires_in) {}
    private record Account(long id, String hash, boolean enabled) {}

    public Token login(String username, String password) {
        if (username == null || username.isBlank() || username.length() > 100 ||
                password == null || password.isEmpty() || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw BizException.badRequest("请提供有效的用户名和密码");
        }
        var rows = jdbc.query("SELECT id, password_hash, enabled FROM kb_account WHERE username = ?",
                (rs, n) -> new Account(rs.getLong(1), rs.getString(2), rs.getBoolean(3)), username);
        var row = rows.isEmpty() ? new Account(0, dummy, false) : rows.getFirst();
        boolean matches = row.hash().startsWith("{bcrypt}") &&
                encoder.matches(password, row.hash());
        if (!matches || !row.enabled()) throw new BizException(401, "用户名或密码错误");
        StpUtil.login(row.id());
        return new Token(StpUtil.getTokenValue(), "bearer", StpUtil.getTokenTimeout());
    }

    public Principal requireEnabled(long id) {
        return jdbc.query("SELECT id, department_id, role FROM kb_account WHERE id = ? AND enabled",
                (rs, n) -> new Principal(rs.getLong(1), rs.getString(2), rs.getString(3)), id)
                .stream().findFirst().orElseThrow(() -> new BizException(401, "账户已失效"));
    }
}
