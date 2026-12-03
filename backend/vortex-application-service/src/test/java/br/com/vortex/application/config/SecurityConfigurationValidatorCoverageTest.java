package br.com.vortex.application.config;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;

import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Cada regra do {@link SecurityConfigurationValidator}, um caso por condição: segredo JWT ausente, curto ou fraco
 * (cada padrão fraco recusado em produção), expiração longa, senha de banco ausente ou fraca (cada padrão), pool,
 * log em DEBUG/TRACE e as variáveis de ambiente exigidas. Os avisos só aparecem no log, então os casos de aviso
 * conferem a mensagem; os de erro conferem a recusa do boot e a mensagem que a explica.
 */
class SecurityConfigurationValidatorCoverageTest {

    private static final String POSTGRES_URL = "jdbc:postgresql://localhost:5432/vortex";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String PROBE_MARKER = "PROBE-WARNING ";

    private final Logger logger = (Logger) LoggerFactory.getLogger(SecurityConfigurationValidator.class);
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

    @BeforeEach
    void captureLogs() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void releaseLogs() {
        logger.detachAppender(appender);
    }

    @Test
    void refusesAMissingJwtSecret() {
        assertRefused(jwt(null), devEnvironment(), "JWT secret is not configured");
    }

    @Test
    void refusesABlankJwtSecret() {
        assertRefused(jwt("   "), devEnvironment(), "JWT secret is not configured");
    }

    @Test
    void refusesAJwtSecretShorterThan32Characters() {
        assertRefused(jwt("Ab1-" + "x".repeat(20)), devEnvironment(), "JWT secret is too short");
    }

    /**
     * Cada padrão fraco, sozinho, num segredo de 32+ caracteres que não cai nos padrões anteriores. Os de só letras
     * minúsculas e só dígitos têm 50+ caracteres, para que o último padrão (minúsculas com menos de 50) não os pegue.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "Xy9-PASSWORD-Qz7-Lm3-Rt5-Vb8-Nk2-Hj4",
            "Xy9-CHANGE-Qz7-Lm3-Rt5-Vb8-Nk2-Hj4-Wq",
            "Xy9-DEFAULT-Qz7-Lm3-Rt5-Vb8-Nk2-Hj4-W",
            "abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyz",
            "12345678901234567890123456789012345678901234567890",
            "xy9-qz7-lm3-rt5-vb8-nk2-hj4-wq6-tt1"
    })
    void productionRefusesEachWeakJwtSecretPattern(String weakSecret) {
        assertRefused(jwt(weakSecret), productionEnvironment(), "JWT secret is too weak");
    }

    /** Controle do último padrão: só minúsculas e dígitos, mas com 50+ caracteres, já não é "simples demais". */
    @Test
    void productionAcceptsALongLowercaseSecretWithDigits() {
        String longLowercase = "xy9-qz7-lm3-rt5-vb8-nk2-hj4-wq6-tt1-pp2-gg3-ff4-dd5-ss6";

        assertDoesNotThrow(() -> validator(jwt(longLowercase), productionEnvironment()).run(null));
        assertFalse(errorsLogged().stream().anyMatch(message -> message.contains("JWT secret")));
    }

    @Test
    void warnsAboutAJwtExpirationLongerThanOneDay() {
        JwtProperties jwt = jwt(strongSecret());
        jwt.setExpiration(25L * 60 * 60 * 1000);

        validator(jwt, devEnvironment()).run(null);

        assertTrue(warningsLogged().stream().anyMatch(message -> message.contains("longer than 24 hours")));
    }

    @Test
    void doesNotWarnAboutAOneHourExpiration() {
        validator(jwt(strongSecret()), devEnvironment()).run(null);

        assertFalse(warningsLogged().stream().anyMatch(message -> message.contains("longer than 24 hours")));
    }

    @Test
    void productionRefusesAMissingDatabasePassword() {
        MockEnvironment environment = productionEnvironment();
        environment.setProperty("spring.datasource.password", "");

        assertRefused(jwt(strongSecret()), environment, "Database password is not configured");
    }

    /** Cada padrão de senha fraca com 12+ caracteres (a curta já está no SecurityConfigurationValidatorTest). */
    @ParameterizedTest
    @ValueSource(strings = {"pg-PassWord-1234", "pg-Admin-123456", "abcdefghijklmn", "123456789012345"})
    void productionRefusesEachWeakDatabasePasswordPattern(String weakPassword) {
        MockEnvironment environment = productionEnvironment();
        environment.setProperty("spring.datasource.password", weakPassword);

        assertRefused(jwt(strongSecret()), environment, "Database password is too weak");
    }

    @Test
    void productionWarnsWhenThePoolSizeIsNotSet() {
        MockEnvironment withoutPool = new MockEnvironment()
                .withProperty("spring.datasource.url", POSTGRES_URL)
                .withProperty("spring.datasource.password", StrongTestPasswords.generate());
        withoutPool.setActiveProfiles("cloud");

        validator(jwt(strongSecret()), withoutPool).run(null);

        assertTrue(warningsLogged().contains("Database connection pool size should be tuned for production workload"));
    }

    @Test
    void productionWarnsAboutAPoolLargerThan50() {
        MockEnvironment environment = productionEnvironment();
        environment.setProperty("spring.datasource.hikari.maximum-pool-size", "51");

        validator(jwt(strongSecret()), environment).run(null);

        assertTrue(warningsLogged().contains("Database connection pool size should be tuned for production workload"));
    }

    @Test
    void productionDoesNotWarnAboutAPoolOf50() {
        MockEnvironment environment = productionEnvironment();
        environment.setProperty("spring.datasource.hikari.maximum-pool-size", "50");

        validator(jwt(strongSecret()), environment).run(null);

        assertFalse(warningsLogged().contains("Database connection pool size should be tuned for production workload"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"debug", "TRACE"})
    void productionWarnsAboutVerboseRootLogging(String level) {
        MockEnvironment environment = productionEnvironment();
        environment.setProperty("logging.level.root", level);

        validator(jwt(strongSecret()), environment).run(null);

        assertTrue(warningsLogged().stream().anyMatch(message -> message.startsWith("Debug logging is enabled")));
    }

    @Test
    void productionDoesNotWarnAboutWarnRootLogging() {
        MockEnvironment environment = productionEnvironment();
        environment.setProperty("logging.level.root", "WARN");

        validator(jwt(strongSecret()), environment).run(null);

        assertFalse(warningsLogged().stream().anyMatch(message -> message.startsWith("Debug logging is enabled")));
    }

    @Test
    void productionWithRedisAlsoRequiresRedisPassword() {
        assumeTrue(System.getenv("REDIS_PASSWORD") == null, "REDIS_PASSWORD is set in this test JVM");
        MockEnvironment environment = productionEnvironment();
        environment.setProperty("spring.cache.type", "redis");

        validator(jwt(strongSecret()), environment).run(null);

        // Sem a variável no ambiente do teste, o aviso nomeia a senha do Redis; sem Redis ela nem é pedida
        assertTrue(warningsLogged().stream().anyMatch(message -> message.contains("REDIS_PASSWORD")),
                () -> String.valueOf(warningsLogged()));
    }

    @Test
    void productionWithoutRedisDoesNotRequireRedisPassword() {
        validator(jwt(strongSecret()), productionEnvironment()).run(null);

        assertFalse(warningsLogged().stream().anyMatch(message -> message.contains("REDIS_PASSWORD")));
    }

    /**
     * {@code System.getenv} não muda dentro da JVM, então o caso da variável definida roda numa JVM filha (com o
     * agente do JaCoCo do pai, quando há): JWT_SECRET preenchida não gera aviso, REDIS_PASSWORD só com espaços gera.
     */
    @Test
    void environmentVariablesSetInTheProcessAreJudgedByTheirContent() throws IOException, InterruptedException {
        List<String> command = new ArrayList<>();
        command.add(System.getProperty("java.home") + File.separator + "bin" + File.separator + "java");
        command.add("-Xmx128m");
        command.add("-XX:+UseSerialGC");
        command.add("-XX:TieredStopAtLevel=1");
        ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                .filter(argument -> argument.startsWith("-javaagent:") && argument.contains("jacoco"))
                .forEach(command::add);
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(EnvProbe.class.getName());
        ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true);
        Map<String, String> env = builder.environment();
        env.put("JWT_SECRET", strongSecret());
        env.put("REDIS_PASSWORD", "   ");

        Process process = builder.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(60, TimeUnit.SECONDS), output);

        assertEquals(0, process.exitValue(), output);
        List<String> warnings = output.lines()
                .filter(line -> line.startsWith(PROBE_MARKER))
                .map(line -> line.substring(PROBE_MARKER.length()))
                .toList();
        assertEquals(List.of("Environment variable REDIS_PASSWORD is not set - using default value"), warnings, output);
    }

    /** Roda na JVM filha: produção válida com Redis, imprimindo só os avisos de variável de ambiente. */
    static final class EnvProbe {

        private EnvProbe() {
        }

        // Sem parâmetro: desde o Java 25 o launcher aceita main() sem String[] (JEP 512)
        public static void main() {
            Logger probeLogger = (Logger) LoggerFactory.getLogger(SecurityConfigurationValidator.class);
            ListAppender<ILoggingEvent> probeAppender = new ListAppender<>();
            probeAppender.start();
            probeLogger.addAppender(probeAppender);
            MockEnvironment environment = productionEnvironment();
            environment.setProperty("spring.cache.type", "REDIS");

            new SecurityConfigurationValidator(jwt(strongSecret()), environment).run(null);

            probeAppender.list.stream()
                    .filter(event -> event.getLevel() == Level.WARN)
                    .map(event -> event.getArgumentArray() == null ? event.getFormattedMessage()
                            : String.valueOf(event.getArgumentArray()[0]))
                    .filter(message -> message.startsWith("Environment variable"))
                    .forEach(message -> System.out.println(PROBE_MARKER + message));
        }
    }

    private void assertRefused(JwtProperties jwt, MockEnvironment environment, String expectedError) {
        SecurityConfigurationValidator validator = validator(jwt, environment);

        assertThrows(IllegalStateException.class, () -> validator.run(null));
        assertTrue(errorsLogged().stream().anyMatch(message -> message.startsWith(expectedError)),
                () -> "expected '" + expectedError + "' in " + errorsLogged());
    }

    private List<String> warningsLogged() {
        return argumentsAt(Level.WARN);
    }

    private List<String> errorsLogged() {
        return argumentsAt(Level.ERROR);
    }

    /** O validador loga cada item como "⚠️  {}" ou "❌ {}": o argumento é a mensagem da regra. */
    private List<String> argumentsAt(Level level) {
        return appender.list.stream()
                .filter(event -> event.getLevel() == level)
                .filter(event -> event.getArgumentArray() != null && event.getArgumentArray().length == 1)
                .map(event -> String.valueOf(event.getArgumentArray()[0]))
                .toList();
    }

    private static SecurityConfigurationValidator validator(JwtProperties jwt, MockEnvironment environment) {
        return new SecurityConfigurationValidator(jwt, environment);
    }

    private static JwtProperties jwt(String secret) {
        JwtProperties jwt = new JwtProperties();
        jwt.setSecret(secret);
        return jwt;
    }

    private static MockEnvironment devEnvironment() {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles("dev");
        return environment;
    }

    /** Produção (cloud) que passa no validador; cada caso muda uma propriedade. */
    private static MockEnvironment productionEnvironment() {
        MockEnvironment environment = new MockEnvironment()
                .withProperty("spring.datasource.url", POSTGRES_URL)
                .withProperty("spring.datasource.password", StrongTestPasswords.generate())
                .withProperty("spring.datasource.hikari.maximum-pool-size", "5");
        environment.setActiveProfiles("cloud");
        return environment;
    }

    private static String strongSecret() {
        byte[] bytes = new byte[48];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
