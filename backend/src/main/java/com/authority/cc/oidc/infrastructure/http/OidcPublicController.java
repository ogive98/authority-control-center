package com.authority.cc.oidc.infrastructure.http;

import com.authority.cc.oidc.application.OidcException;
import com.authority.cc.oidc.application.OidcService;
import com.authority.cc.oidc.application.OidcService.AuthorizeOutcome;
import com.authority.cc.oidc.application.OidcService.TokenResult;
import com.authority.cc.portal.application.PortalAccountService;
import com.authority.cc.portal.application.PortalAccountService.AuthenticatedPortalSession;
import com.authority.cc.shared.error.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Endpoints OIDC/OAuth2 publics : découverte, JWKS, autorisation, jetons, userinfo et révocation. */
@RestController
@RequestMapping("/control/v1/oidc")
public class OidcPublicController {

    private final OidcService oidc;
    private final PortalAccountService accounts;

    public OidcPublicController(OidcService oidc, PortalAccountService accounts) {
        this.oidc = oidc;
        this.accounts = accounts;
    }

    @GetMapping("/.well-known/openid-configuration")
    public Map<String, Object> discovery() {
        return oidc.discovery();
    }

    @GetMapping("/jwks")
    public Map<String, Object> jwks() {
        return oidc.jwks();
    }

    @GetMapping("/authorize")
    public ResponseEntity<Void> authorize(
            @RequestParam(required = false) String client_id,
            @RequestParam(required = false) String redirect_uri,
            @RequestParam(required = false) String response_type,
            @RequestParam(required = false) String scope,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String nonce,
            @RequestParam(required = false) String code_challenge,
            @RequestParam(required = false) String code_challenge_method,
            HttpServletRequest http) {
        AuthenticatedPortalSession session = null;
        try {
            session = accounts.authenticate(http);
        } catch (ApiException e) {
            if (e.status() != HttpStatus.UNAUTHORIZED && e.status() != HttpStatus.FORBIDDEN) {
                throw e;
            }
        }
        String currentUrl = http.getRequestURL().toString()
                + (http.getQueryString() == null ? "" : "?" + http.getQueryString());
        AuthorizeOutcome outcome = oidc.authorize(
                session,
                client_id,
                redirect_uri,
                response_type,
                scope,
                state,
                nonce,
                code_challenge,
                code_challenge_method,
                currentUrl,
                http.getRemoteAddr(),
                http.getHeader(HttpHeaders.USER_AGENT));
        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(outcome.redirectUrl()))
                .build();
    }

    @PostMapping(value = "/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<Map<String, Object>> token(
            @RequestParam MultiValueMap<String, String> form,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        TokenResult result = oidc.token(
                form.getFirst("grant_type"),
                form.getFirst("code"),
                form.getFirst("redirect_uri"),
                form.getFirst("code_verifier"),
                form.getFirst("refresh_token"),
                form.getFirst("client_id"),
                form.getFirst("client_secret"),
                authorization);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.PRAGMA, "no-cache")
                .body(result.toResponseMap());
    }

    @GetMapping("/userinfo")
    public ResponseEntity<Map<String, Object>> userinfo(
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.PRAGMA, "no-cache")
                .body(oidc.userinfo(authorization));
    }

    @PostMapping(value = "/revoke", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public ResponseEntity<Map<String, Object>> revoke(
            @RequestParam MultiValueMap<String, String> form,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        oidc.revoke(
                form.getFirst("token"),
                form.getFirst("client_id"),
                form.getFirst("client_secret"),
                authorization);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.PRAGMA, "no-cache")
                .body(Map.of());
    }

    @ExceptionHandler(OidcException.class)
    ResponseEntity<Map<String, Object>> handleOidcError(OidcException ex) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", ex.error());
        if (ex.description() != null) {
            body.put("error_description", ex.description());
        }
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(ex.status())
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.PRAGMA, "no-cache");
        if (ex.basicChallenge()) {
            builder.header(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"authority-cc-oidc\"");
        }
        if (ex.bearerChallenge()) {
            builder.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"");
        }
        return builder.body(body);
    }
}
