package com.authority.cc.authenticity.infrastructure.http;

import com.authority.cc.authenticity.application.AuthenticityService;
import com.authority.cc.authenticity.application.AuthenticityService.Verification;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Vérification publique d'un document signé AUTHORITY et émission d'une attestation de cache hors ligne. */
@RestController
@RequestMapping("/control/v1/public/authenticity")
public class AuthenticityController {

    private final AuthenticityService authenticity;

    public AuthenticityController(AuthenticityService authenticity) {
        this.authenticity = authenticity;
    }

    @PostMapping("/verify")
    public Verification verify(@Valid @RequestBody VerifyRequest request) {
        return authenticity.verify(request.envelope());
    }

    public record VerifyRequest(@NotNull Map<String, Object> envelope) {}
}
