package io.votee.identity.infrastructure.security;

import java.security.KeyFactory;
import java.security.GeneralSecurityException;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.KeyUse;
import com.nimbusds.jose.jwk.RSAKey;

import io.votee.identity.domain.model.SigningKey;

/** Conversions between stored keys and the JOSE types. */
final class Keys {
    private Keys() {}

    static RSAPrivateKey privateKey(SigningKey k) {
        try {
            return (RSAPrivateKey) KeyFactory.getInstance("RSA")
                    .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(k.privateKey())));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("stored private key " + k.kid() + " is unreadable", e);
        }
    }

    static RSAPublicKey publicKey(SigningKey k) {
        try {
            return (RSAPublicKey) KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(k.publicKey())));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("stored public key " + k.kid() + " is unreadable", e);
        }
    }

    /** The public JWK published for verifiers. */
    static RSAKey publicJwk(SigningKey k) {
        return new RSAKey.Builder(publicKey(k)).keyID(k.kid()).keyUse(KeyUse.SIGNATURE).algorithm(JWSAlgorithm.RS256).build();
    }
}
