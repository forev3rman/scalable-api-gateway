package dev.kev.gateway.support;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

public final class TestJwtSupport {

    private static final RSAKey RSA_KEY;
    private static final RSASSASigner SIGNER;

    static {
        try {
            KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
            gen.initialize(2048);
            KeyPair kp = gen.generateKeyPair();
            RSA_KEY = new RSAKey.Builder((RSAPublicKey) kp.getPublic())
                    .privateKey((RSAPrivateKey) kp.getPrivate())
                    .keyID("test-key")
                    .build();
            SIGNER = new RSASSASigner(RSA_KEY);
        } catch (NoSuchAlgorithmException | JOSEException ex) {
            throw new IllegalStateException("Failed to initialize test RSA signer", ex);
        }
    }

    private TestJwtSupport() {
    }

    public static RSAPublicKey publicKey() {
        try {
            return RSA_KEY.toRSAPublicKey();
        } catch (JOSEException ex) {
            throw new IllegalStateException("Failed to extract RSA public key", ex);
        }
    }

    public static String validToken() {
        return token(Instant.now().plusSeconds(3600));
    }

    public static String expiredToken() {
        return token(Instant.now().minusSeconds(3600));
    }

    private static String token(Instant expiry) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .issuer("http://localhost:8180/realms/gateway-dev")
                    .subject("test-user")
                    .audience("gateway-client")
                    .expirationTime(Date.from(expiry))
                    .issueTime(Date.from(Instant.now()))
                    .jwtID(UUID.randomUUID().toString())
                    .build();

            SignedJWT jwt = new SignedJWT(
                    new JWSHeader.Builder(JWSAlgorithm.RS256)
                            .keyID(RSA_KEY.getKeyID())
                            .build(),
                    claims
            );
            jwt.sign(SIGNER);
            return jwt.serialize();
        } catch (JOSEException ex) {
            throw new IllegalStateException("Failed to sign test JWT", ex);
        }
    }
}