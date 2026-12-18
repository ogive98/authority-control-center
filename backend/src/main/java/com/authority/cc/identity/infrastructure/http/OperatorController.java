package com.authority.cc.identity.infrastructure.http;

import com.authority.cc.identity.domain.OperatorPrincipal;
import com.authority.cc.identity.infrastructure.http.AuthController.OperatorView;
import com.authority.cc.shared.error.ApiException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/operator")
public class OperatorController {

    @GetMapping("/me")
    public MeResponse me(@AuthenticationPrincipal OperatorPrincipal principal) {
        if (principal == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "CC.SESSION_REQUIRED", "Authentication required");
        }
        return new MeResponse(OperatorView.from(principal), principal.permissions());
    }

    public record MeResponse(OperatorView operator, List<String> permissions) {}
}
