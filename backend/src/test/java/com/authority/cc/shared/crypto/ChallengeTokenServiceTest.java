package com.authority.cc.shared.crypto;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.authority.cc.shared.crypto.ChallengeTokenService.InvalidChallengeException;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ChallengeTokenServiceTest {

    private static byte[] key(int seed) {
        byte[] key = new byte[32];
        for (int i = 0; i < key.length; i++) {
            key[i] = (byte) (seed + i);
        }
        return key;
    }

    @Test
    void issuesAndVerifiesOperatorId() {
        ChallengeTokenService service = new ChallengeTokenService(key(1), Duration.ofMinutes(5));
        UUID operatorId = UUID.randomUUID();
        String token = service.issue(operatorId);
        assertEquals(operatorId, service.verify(token));
    }

    @Test
    void rejectsTamperedToken() {
        ChallengeTokenService service = new ChallengeTokenService(key(1), Duration.ofMinutes(5));
        String token = service.issue(UUID.randomUUID());
        String tampered = token.substring(0, token.length() - 2) + (token.endsWith("AA") ? "BB" : "AA");
        assertThrows(InvalidChallengeException.class, () -> service.verify(tampered));
    }

    @Test
    void rejectsTokenSignedWithAnotherKey() {
        ChallengeTokenService issuer = new ChallengeTokenService(key(1), Duration.ofMinutes(5));
        ChallengeTokenService verifier = new ChallengeTokenService(key(2), Duration.ofMinutes(5));
        String token = issuer.issue(UUID.randomUUID());
        assertThrows(InvalidChallengeException.class, () -> verifier.verify(token));
    }

    @Test
    void rejectsExpiredToken() {
        ChallengeTokenService service = new ChallengeTokenService(key(1), Duration.ofMillis(1));
        String token = service.issue(UUID.randomUUID());
        try {
            Thread.sleep(1100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        assertThrows(InvalidChallengeException.class, () -> service.verify(token));
    }

    @Test
    void rejectsMalformedInput() {
        ChallengeTokenService service = new ChallengeTokenService(key(1), Duration.ofMinutes(5));
        assertThrows(InvalidChallengeException.class, () -> service.verify(null));
        assertThrows(InvalidChallengeException.class, () -> service.verify("no-dot"));
        assertThrows(InvalidChallengeException.class, () -> service.verify("a.b"));
    }

    @Test
    void rejectsShortKeyAndNonPositiveTtl() {
        assertThrows(IllegalArgumentException.class, () -> new ChallengeTokenService(new byte[16], Duration.ofMinutes(5)));
        assertThrows(IllegalArgumentException.class, () -> new ChallengeTokenService(key(1), Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> new ChallengeTokenService(key(1), Duration.ofMinutes(-1)));
    }

    @Test
    void tokensAreUnique() {
        ChallengeTokenService service = new ChallengeTokenService(key(1), Duration.ofMinutes(5));
        UUID operatorId = UUID.randomUUID();
        assertNotEquals(service.issue(operatorId), service.issue(operatorId));
    }

    @Test
    void rotationInvalidatesPreviousTokensAndAcceptsNewOnes() {
        ChallengeTokenService service = new ChallengeTokenService(key(1), Duration.ofMinutes(5));
        UUID operatorId = UUID.randomUUID();
        String before = service.issue(operatorId);
        service.rotate(key(2));
        assertThrows(InvalidChallengeException.class, () -> service.verify(before));
        String after = service.issue(operatorId);
        assertEquals(operatorId, service.verify(after));
        ChallengeTokenService restarted = new ChallengeTokenService(key(2), Duration.ofMinutes(5));
        assertEquals(operatorId, restarted.verify(after));
        assertThrows(IllegalArgumentException.class, () -> service.rotate(new byte[16]));
    }
}
