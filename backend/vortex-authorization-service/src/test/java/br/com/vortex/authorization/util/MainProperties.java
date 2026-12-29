package br.com.vortex.authorization.util;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Lê uma linha do application.properties principal, o que vai no jar, sem resolver o valor.
 *
 * Na suíte, o de src/test/resources vence nas chaves que repete, até das linhas de perfil do principal. Um perfil de teste
 * que quer provar uma dessas linhas a lê daqui e a repassa por cima: apagada ou desligada no principal, o teste reprova.
 */
public final class MainProperties {

    private static final Path FILE = Path.of("src", "main", "resources", "application.properties");

    private MainProperties() {
    }

    public static String get(String key) {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(FILE, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        String value = properties.getProperty(key);
        if (value == null) {
            throw new IllegalStateException(key + " sumiu de " + FILE);
        }
        return value;
    }
}
