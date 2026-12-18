package com.authority.cc.agent.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.authority.cc.shared.crypto.Hashing;
import org.junit.jupiter.api.Test;

class AgentSignatureTest {

    @Test
    void messageContainsMethodPathTimestampAndBodyHash() {
        byte[] body = "{\"health\":\"OK\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        String message = AgentSignature.canonicalMessage(
                "post", "/control/v1/installations/heartbeat?x=1", 1765965600000L, body);
        assertEquals(
                "POST\n/control/v1/installations/heartbeat?x=1\n1765965600000\n" + Hashing.sha256Hex(body),
                message);
    }

    @Test
    void emptyBodyHashesEmptyArray() {
        assertEquals(
                "GET\n/control/v1/installations/current/license\n42\n" + Hashing.sha256Hex(new byte[0]),
                AgentSignature.canonicalMessage("GET", "/control/v1/installations/current/license", 42L, null));
    }
}
