package br.com.vortex.authorization.config;

import io.quarkus.runtime.StartupEvent;
import io.smallrye.jwt.algorithm.SignatureAlgorithm;
import io.smallrye.jwt.auth.principal.JWTAuthContextInfo;
import io.smallrye.jwt.auth.principal.KeyLocationResolver;
import io.smallrye.jwt.util.KeyUtils;
import io.smallrye.jwt.util.ResourceUtils;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.eclipse.microprofile.config.Config;
import org.jose4j.jws.JsonWebSignature;
import org.jose4j.lang.UnresolvableKeyException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.Key;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;

/**
 * Recusa subir com o par RSA que esteve no git em julho de 2025: a privada dele é pública, e quem a tem assina um
 * token com os papéis que quiser. O registro está em {@code docs/security/exposed-keys.md}.
 *
 * <p>Vale em todos os perfis, porque o par exposto não serve nem para desenvolver. Confere as duas pontas, já que cada
 * uma vem de uma configuração: a pública que verifica e a pública derivada da privada que assina. A comparação é pelo
 * SHA-256 da chave decodificada, não do arquivo, para o jeito de escrever o PEM não mudar a resposta.
 *
 * <p>Chave ausente ou ilegível não é assunto daqui: o serviço sobe como sempre subiu, e o erro aparece no primeiro uso
 * dela. O que se confere sempre é o PEM no classpath, em arquivo ou na configuração, que é o que este serviço usa. Fica
 * de fora a chave num endereço HTTP, para a partida não depender da rede, e a guardada em keystore. Em JWK a
 * conferência é parcial: escapam o conjunto com mais de uma chave e a privada escrita direto na configuração.
 */
// @Singleton pelo mesmo motivo do DatasourcePasswordValidator: só o observador do StartupEvent usa o bean
@Singleton
public class ExposedSigningKeyValidator {

    /** SHA-256 do SubjectPublicKeyInfo em DER, que é o que {@link java.security.PublicKey#getEncoded()} devolve. */
    private static final String EXPOSED_KEY_SHA256 = "fc40826a697a7b5cb79afb6531da127d5aea60858932a621c166b0d6ddbed364";

    private static final Logger LOGGER = LoggerFactory.getLogger(ExposedSigningKeyValidator.class);

    private final JWTAuthContextInfo verification;
    private final Optional<String> signKeyLocation;
    private final Optional<String> signKey;
    private final String refusedSha256;

    @Inject
    ExposedSigningKeyValidator(JWTAuthContextInfo verification, Config config) {
        this(verification, config, EXPOSED_KEY_SHA256);
    }

    ExposedSigningKeyValidator(JWTAuthContextInfo verification, Config config, String refusedSha256) {
        this.verification = verification;
        this.signKeyLocation = config.getOptionalValue("smallrye.jwt.sign.key.location", String.class);
        this.signKey = config.getOptionalValue("smallrye.jwt.sign.key", String.class);
        this.refusedSha256 = refusedSha256;
    }

    void onStart(@Observes StartupEvent event) {
        validate();
    }

    void validate() {
        refuseIfExposed("verifies", this::verificationKey);
        refuseIfExposed("signs", this::publicKeyOfTheSigner);
    }

    private void refuseIfExposed(String use, Callable<Key> source) {
        if (isExposed(use, source)) {
            throw refusal(use);
        }
    }

    /** O log leva só o tipo do erro: a mensagem repete o valor da configuração, que pode ser a própria chave. */
    private boolean isExposed(String use, Callable<Key> source) {
        try {
            Key key = source.call();
            return key != null && refusedSha256.equals(sha256(key));
        } catch (Exception e) {
            LOGGER.debug("The key that {} the access tokens was not compared with the exposed one: {}", use,
                    e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * O mesmo resolvedor que confere os tokens, com o cabeçalho que o serviço põe neles: sem o {@code alg}, uma chave
     * em JWK não é achada. O conteúdo falta quando a chave está num endereço HTTP ou num keystore.
     */
    private Key verificationKey() throws UnresolvableKeyException {
        if (verification.getPublicKeyContent() == null) {
            return null;
        }
        JsonWebSignature token = new JsonWebSignature();
        token.setAlgorithmHeaderValue(SignatureAlgorithm.RS256.getAlgorithm());
        return new KeyLocationResolver(verification).resolveKey(token, List.of());
    }

    /** A ordem é a do {@code Jwt.sign()}: a chave escrita na configuração só vale sem o caminho. */
    private Key publicKeyOfTheSigner() throws GeneralSecurityException, IOException {
        String location = signKeyLocation.orElse("").trim();
        if (location.startsWith(ResourceUtils.HTTP_BASED_SCHEME)) {
            return null;
        }
        Key key = signKeyLocation.isPresent()
                ? KeyUtils.readSigningKey(location, null)
                : KeyUtils.tryAsPemSigningPrivateKey(signKey.orElse(""), SignatureAlgorithm.RS256);
        if (key instanceof RSAPrivateCrtKey rsa) {
            return KeyFactory.getInstance("RSA")
                    .generatePublic(new RSAPublicKeySpec(rsa.getModulus(), rsa.getPublicExponent()));
        }
        return null;
    }

    private static String sha256(Key key) throws GeneralSecurityException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getEncoded()));
    }

    private static IllegalStateException refusal(String use) {
        return new IllegalStateException("The key that " + use + " the access tokens belongs to the pair exposed in the "
                + "git history, so anyone can forge a token. Replace the pair as described under 'Troca do par' in "
                + "backend/vortex-authorization-service/README.md. Record: docs/security/exposed-keys.md");
    }
}
