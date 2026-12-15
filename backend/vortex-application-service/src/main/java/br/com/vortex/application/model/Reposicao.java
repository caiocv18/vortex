package br.com.vortex.application.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Uma reposição pedida por um agente, com a chave que a torna repetível (ADR 0016).
 *
 * <p>Fica fora de {@link MovimentoEstoque} e guarda ids sem chave estrangeira: a chave de idempotência tem de
 * sobreviver à exclusão do movimento, ou uma repetição recriaria a entrada que uma pessoa desfez.
 */
@Entity
@Table(name = "reposicao")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Reposicao {

    public static final int TAMANHO_DA_CHAVE = 100;
    public static final int TAMANHO_DA_JUSTIFICATIVA = 500;

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "reposicao_seq")
    @SequenceGenerator(name = "reposicao_seq", sequenceName = "reposicao_seq", allocationSize = 1)
    private Long id;

    @Column(nullable = false, unique = true, length = TAMANHO_DA_CHAVE)
    private String chaveIdempotencia;

    @Column(nullable = false)
    private Long produtoId;

    @Column(nullable = false)
    private Integer quantidade;

    @Column(nullable = false, length = TAMANHO_DA_JUSTIFICATIVA)
    private String justificativa;

    @Column(nullable = false)
    private String usuario;

    @Column(nullable = false)
    private LocalDateTime criadaEm;

    /** Nulo só dentro da transação que grava a reposição, entre o INSERT dela e o do movimento. */
    @Setter
    private Long movimentoId;

    public Reposicao(String chaveIdempotencia, Long produtoId, Integer quantidade, String justificativa, String usuario,
                     LocalDateTime criadaEm) {
        this.chaveIdempotencia = chaveIdempotencia;
        this.produtoId = produtoId;
        this.quantidade = quantidade;
        this.justificativa = justificativa;
        this.usuario = usuario;
        this.criadaEm = criadaEm;
    }
}
