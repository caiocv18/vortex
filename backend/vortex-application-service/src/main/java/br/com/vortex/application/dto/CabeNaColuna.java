package br.com.vortex.application.dto;

import br.com.vortex.application.model.PrevisaoSemanal;
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.math.BigDecimal;

/**
 * O número cabe nas colunas de quantidade da {@link PrevisaoSemanal}. O {@code @Digits} não serve: ele conta os dígitos em
 * {@code int}, e com um expoente no limite, como em {@code 1e2147483647}, a conta dá a volta e o número passa.
 */
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = CabeNaColuna.Validador.class)
@interface CabeNaColuna {

    /** O que vem depois do nome do campo na mensagem. */
    String LIMITE = " deve ter até " + PrevisaoSemanal.INTEIROS + " dígitos inteiros e " + PrevisaoSemanal.DECIMAIS
            + " casas decimais";

    String message();

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validador implements ConstraintValidator<CabeNaColuna, BigDecimal> {
        @Override
        public boolean isValid(BigDecimal numero, ConstraintValidatorContext contexto) {
            return numero == null || numero.scale() <= PrevisaoSemanal.DECIMAIS
                    && (long) numero.precision() - numero.scale() <= PrevisaoSemanal.INTEIROS;
        }
    }
}
