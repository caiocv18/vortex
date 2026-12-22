package br.com.vortex.application.service;

import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.exception.ConstraintViolationException.ConstraintKind;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Cada recusa só ganha nome quando o Hibernate diz qual restrição falhou; o que o banco devolve de verdade é provado
 * nos cenários com H2 e PostgreSQL.
 */
class ConstraintViolationsTest {

    @Test
    void reconheceSoARestricaoQueFalhou() {
        DataIntegrityViolationException nomeRepetido = violacao(ConstraintKind.UNIQUE);
        DataIntegrityViolationException chaveSemDono = violacao(ConstraintKind.FOREIGN_KEY);

        assertTrue(ConstraintViolations.isUnique(nomeRepetido));
        assertFalse(ConstraintViolations.isForeignKey(nomeRepetido));
        assertTrue(ConstraintViolations.isForeignKey(chaveSemDono));
        assertFalse(ConstraintViolations.isUnique(chaveSemDono));
    }

    @Test
    void semRestricaoNaCausaNaoHaNomeParaDar() {
        DataIntegrityViolationException valorGrandeDemais =
                new DataIntegrityViolationException("numeric field overflow", new SQLException("22003"));

        assertFalse(ConstraintViolations.isUnique(valorGrandeDemais));
        assertFalse(ConstraintViolations.isForeignKey(valorGrandeDemais));
    }

    private static DataIntegrityViolationException violacao(ConstraintKind kind) {
        return new DataIntegrityViolationException("recusado",
                new ConstraintViolationException("recusado", new SQLException(), kind, "restricao"));
    }
}
