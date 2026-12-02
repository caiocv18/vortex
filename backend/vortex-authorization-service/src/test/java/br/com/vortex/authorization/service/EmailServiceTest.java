package br.com.vortex.authorization.service;

import io.quarkus.mailer.Mail;
import io.quarkus.mailer.reactive.ReactiveMailer;
import io.smallrye.mutiny.Uni;
import io.smallrye.mutiny.groups.UniAwait;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Os dois e-mails levam o link certo no HTML e no texto, com o mesmo rodapé, e uma falha do mailer chega
 * a quem chamou como falha do Uni, nunca como exceção solta.
 */
class EmailServiceTest {

    private static final String FRONTEND = "https://auth.vortex.test";
    private static final String NOTICE = "Esta mensagem foi enviada automaticamente. Não responda a este email.";

    private ReactiveMailer mailer;
    private EmailService service;

    @BeforeEach
    void setUp() {
        mailer = mock(ReactiveMailer.class);
        service = new EmailService(mailer);
        service.authFrontendUrl = FRONTEND;
        service.fromEmail = "no-reply@vortex.test";
    }

    @Test
    void passwordResetEmailCarriesTheResetLink() {
        when(mailer.send(any(Mail[].class))).thenReturn(Uni.createFrom().voidItem());

        service.sendPasswordResetEmail("alice@example.com", "tok-123").await().indefinitely();

        Mail mail = sentMail();
        String link = FRONTEND + "/reset-password?token=tok-123";
        assertEquals("Vortex - Redefinição de Senha", mail.getSubject());
        assertEquals("alice@example.com", mail.getTo().getFirst());
        assertTrue(mail.getHtml().contains("<a href=\"" + link + "\""));
        assertTrue(mail.getHtml().contains("Redefinir Senha"));
        assertTrue(mail.getHtml().contains("<h2 style=\"color: #2c3e50; text-align: center;\">Redefinição de Senha - Vortex</h2>"));
        assertTrue(mail.getHtml().contains(NOTICE));
        assertTrue(mail.getText().contains(link));
        assertTrue(mail.getText().contains(NOTICE));
    }

    @Test
    void welcomeEmailGreetsTheUserAndLinksTheFrontend() {
        when(mailer.send(any(Mail[].class))).thenReturn(Uni.createFrom().voidItem());

        service.sendWelcomeEmail("alice@example.com", "alice").await().indefinitely();

        Mail mail = sentMail();
        assertEquals("Bem-vindo ao Vortex!", mail.getSubject());
        assertTrue(mail.getHtml().contains("<p>Olá alice,</p>"));
        assertTrue(mail.getHtml().contains("<a href=\"" + FRONTEND + "\""));
        assertTrue(mail.getHtml().contains("background-color: #27ae60"));
        assertTrue(mail.getHtml().contains(NOTICE));
        assertTrue(mail.getText().contains("Acesse: " + FRONTEND));
        assertTrue(mail.getText().contains(NOTICE));
    }

    @Test
    void mailerFailureReachesTheCallerAsAFailedUni() {
        IllegalStateException smtpDown = new IllegalStateException("smtp fora");
        when(mailer.send(any(Mail[].class))).thenReturn(Uni.createFrom().failure(smtpDown));

        assertFailsWith(smtpDown, service.sendPasswordResetEmail("alice@example.com", "tok"));
        assertFailsWith(smtpDown, service.sendWelcomeEmail("alice@example.com", "alice"));
    }

    @Test
    void errorWhilePreparingTheEmailBecomesAFailedUni() {
        IllegalStateException broken = new IllegalStateException("mailer quebrado");
        when(mailer.send(any(Mail[].class))).thenThrow(broken);

        // Nem a montagem lança: a falha só aparece ao esperar o Uni
        assertFailsWith(broken, service.sendPasswordResetEmail("alice@example.com", "tok"));
        assertFailsWith(broken, service.sendWelcomeEmail("alice@example.com", "alice"));
    }

    private static void assertFailsWith(IllegalStateException expected, Uni<Void> sending) {
        UniAwait<Void> await = sending.await();
        assertSame(expected, assertThrows(IllegalStateException.class, await::indefinitely));
    }

    private Mail sentMail() {
        ArgumentCaptor<Mail> mail = ArgumentCaptor.forClass(Mail.class);
        verify(mailer).send(mail.capture());
        return mail.getValue();
    }
}
