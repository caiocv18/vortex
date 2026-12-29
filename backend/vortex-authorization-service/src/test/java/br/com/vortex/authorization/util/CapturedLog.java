package br.com.vortex.authorization.util;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.regex.Pattern;

/**
 * Guarda, enquanto está aberto, cada linha que chega a um logger, como ela sairia no arquivo: com os parâmetros no lugar e a
 * exceção inteira, causas incluídas.
 */
public final class CapturedLog extends Handler implements AutoCloseable {

    // Qualquer endereço, e não só o da conta do teste
    private static final Pattern ADDRESS = Pattern.compile("\\w@[\\w-]+\\.[a-zA-Z]");

    private final SimpleFormatter formatter = new SimpleFormatter();
    private final List<String> lines = new CopyOnWriteArrayList<>();
    private final Logger logger;

    /** O logger "" é a raiz: recebe as linhas do serviço e as das bibliotecas. */
    public CapturedLog(String loggerName) {
        setLevel(Level.ALL);
        logger = Logger.getLogger(loggerName);
        logger.addHandler(this);
    }

    public List<String> lines() {
        return lines;
    }

    public List<String> linesWithAnAddress() {
        return lines.stream().filter(line -> ADDRESS.matcher(line).find()).toList();
    }

    @Override
    public void publish(LogRecord logRecord) {
        StringWriter line = new StringWriter();
        PrintWriter writer = new PrintWriter(line);
        writer.printf("%s %s %s", logRecord.getLevel(), logRecord.getLoggerName(), formatter.formatMessage(logRecord));
        if (logRecord.getThrown() != null) {
            writer.println();
            logRecord.getThrown().printStackTrace(writer);
        }
        lines.add(line.toString());
    }

    @Override
    public void flush() {
        // Nada a descarregar: publish grava direto na lista em memória
    }

    @Override
    public void close() {
        logger.removeHandler(this);
    }
}
