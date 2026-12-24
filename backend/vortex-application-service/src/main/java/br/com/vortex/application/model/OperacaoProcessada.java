package br.com.vortex.application.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/**
 * Uma mensagem da fila que já virou movimento. O SQS pode entregar a mesma mais de uma vez, e é esta linha que mostra à
 * segunda entrega que não há nada a fazer.
 *
 * <p>Fica fora de {@link MovimentoEstoque}, como a chave de {@link Reposicao}: tem de sobreviver à exclusão do movimento,
 * ou a entrega repetida recriaria o que uma pessoa desfez.
 */
@Entity
@Table(name = "operacao_processada")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OperacaoProcessada {

    @Id
    @Column(length = 36)
    private String operationId;

    @Column(nullable = false)
    private LocalDateTime processadaEm;
}
