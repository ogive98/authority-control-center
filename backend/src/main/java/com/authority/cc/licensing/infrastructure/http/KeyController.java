package com.authority.cc.licensing.infrastructure.http;

import com.authority.cc.licensing.application.SigningKeyService;
import com.authority.cc.licensing.application.SigningKeyService.PublicKeyHistoryItem;
import com.authority.cc.licensing.application.SigningKeyService.PublicKeyInfo;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/control/v1/keys")
public class KeyController {

    private final SigningKeyService signingKeys;

    public KeyController(SigningKeyService signingKeys) {
        this.signingKeys = signingKeys;
    }

    @GetMapping("/license")
    public PublicKeyInfo licenseKey() {
        return signingKeys.publicKeyInfo();
    }

    @GetMapping("/release")
    public PublicKeyInfo releaseKey() {
        return signingKeys.publicKeyInfo();
    }

    @GetMapping("/history")
    public List<PublicKeyHistoryItem> history() {
        return signingKeys.publicKeyHistory();
    }
}
