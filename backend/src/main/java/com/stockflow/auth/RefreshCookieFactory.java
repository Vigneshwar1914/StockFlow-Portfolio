package com.stockflow.auth;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;

@Component
public final class RefreshCookieFactory {
    private final String name;
    private final String sameSite;
    private final String path;
    private final boolean secure;

    public RefreshCookieFactory(@Value("${stockflow.auth.refresh-cookie.name:stockflow_refresh}") String name,
            @Value("${stockflow.auth.refresh-cookie.same-site:Strict}") String sameSite,
            @Value("${stockflow.auth.refresh-cookie.path:/api/auth}") String path,
            @Value("${stockflow.auth.refresh-cookie.secure:true}") boolean secure) {
        if(name==null || name.isBlank() || path==null || !path.startsWith("/") || path.contains("..")
                || !java.util.Set.of("Strict","Lax","None").contains(sameSite) || ("None".equals(sameSite)&&!secure))
            throw new IllegalArgumentException("Refresh cookie settings are invalid.");
        this.name=name; this.sameSite=sameSite; this.path=path; this.secure=secure;
    }

    public ResponseCookie issue(String token, Duration lifetime) {
        return ResponseCookie.from(name,token).httpOnly(true).secure(secure).path(path).sameSite(sameSite)
                .maxAge(lifetime).build();
    }
    public ResponseCookie clear() {
        return ResponseCookie.from(name,"").httpOnly(true).secure(secure).path(path).sameSite(sameSite)
                .maxAge(Duration.ZERO).build();
    }

    public String read(HttpServletRequest request) {
        if (request.getCookies() == null) return null;
        for (var cookie : request.getCookies()) if (name.equals(cookie.getName())) return cookie.getValue();
        return null;
    }

    public String name() { return name; }
}
