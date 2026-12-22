package br.com.vortex.application.service;

import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.exception.ConstraintViolationException.ConstraintKind;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * Qual restrição do banco uma gravação violou. O Spring entrega nome repetido, chave sem dono, texto longo e número
 * grande demais como a mesma {@link DataIntegrityViolationException}: só a causa, do Hibernate, diz qual foi.
 */
final class ConstraintViolations {

    private ConstraintViolations() {
    }

    static boolean isUnique(DataIntegrityViolationException exception) {
        return isOf(ConstraintKind.UNIQUE, exception);
    }

    static boolean isForeignKey(DataIntegrityViolationException exception) {
        return isOf(ConstraintKind.FOREIGN_KEY, exception);
    }

    private static boolean isOf(ConstraintKind kind, DataIntegrityViolationException exception) {
        return exception.getCause() instanceof ConstraintViolationException violation && violation.getKind() == kind;
    }
}
