package com.authority.cc.identity.application;

import com.authority.cc.identity.domain.Operator;
import com.authority.cc.identity.infrastructure.persistence.OperatorStore;
import com.authority.cc.shared.crypto.MfaCrypto;
import com.authority.cc.shared.crypto.Totp;
import com.authority.cc.shared.error.ApiException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
public class StepUpService {

    private static final int TOTP_WINDOW = 1;

    private final OperatorStore store;
    private final MfaCrypto mfaCrypto;

    public StepUpService(OperatorStore store, MfaCrypto mfaCrypto) {
        this.store = store;
        this.mfaCrypto = mfaCrypto;
    }

    public void requireValid(UUID operatorId, String code) {
        if (code == null || !code.trim().matches("\\d{6}")) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "CC.STEP_UP_REQUIRED", "A valid step-up TOTP code is required");
        }
        Operator operator = store.findById(operatorId)
                .orElseThrow(() -> new ApiException(
                        HttpStatus.FORBIDDEN, "CC.STEP_UP_REQUIRED", "A valid step-up TOTP code is required"));
        String secret = mfaCrypto.decrypt(operator.totpSecretEnc());
        if (!Totp.verify(secret, code.trim(), Instant.now(), TOTP_WINDOW)) {
            throw new ApiException(
                    HttpStatus.FORBIDDEN, "CC.STEP_UP_REQUIRED", "A valid step-up TOTP code is required");
        }
    }
}
