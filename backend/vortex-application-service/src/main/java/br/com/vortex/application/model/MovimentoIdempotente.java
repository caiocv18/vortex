package br.com.vortex.application.model;

import br.com.vortex.application.model.enums.TipoMovimentacao;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * Um movimento pedido com {@code Idempotency-Key}: o pedido, para reconhecer a repetição, e o movimento que ele gravou.
 *
 * <p>Fica fora de {@link MovimentoEstoque} e sem chave estrangeira, como a chave de {@link Reposicao}: tem de sobreviver à
 * exclusão do movimento, ou a repetição recriaria o que uma pessoa desfez.
 */
@Entity
@Table(name = "movimento_idempotente", uniqueConstraints = @UniqueConstraint(
        name = "uk_movimento_idempotente_usuario_chave", columnNames = {"usuario", "chave_idempotencia"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MovimentoIdempotente {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "movimento_idempotente_seq")
    @SequenceGenerator(name = "movimento_idempotente_seq", sequenceName = "movimento_idempotente_seq", allocationSize = 1)
    private Long id;

    @Column(nullable = false)
    private String usuario;

    @Column(nullable = false)
    private UUID chaveIdempotencia;

    @Column(nullable = false)
    private Long produtoId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TipoMovimentacao tipoMovimentacao;

    @Column(nullable = false)
    private Integer quantidade;

    @Column(nullable = false)
    private LocalDateTime criadoEm;

    /** Continua nulo no modo assíncrono: quem grava o movimento é o consumidor da fila, depois da resposta. */
    private Long movimentoId;

    public MovimentoIdempotente(String usuario, UUID chaveIdempotencia, Long produtoId, TipoMovimentacao tipoMovimentacao,
                                Integer quantidade, LocalDateTime criadoEm) {
        this.usuario = usuario;
        this.chaveIdempotencia = chaveIdempotencia;
        this.produtoId = produtoId;
        this.tipoMovimentacao = tipoMovimentacao;
        this.quantidade = quantidade;
        this.criadoEm = criadoEm;
    }

    /** Guarda o id e a data que foram na resposta, para a repetição devolver os mesmos. */
    public void responder(Long movimentoId, LocalDateTime dataMovimento) {
        this.movimentoId = movimentoId;
        this.criadoEm = dataMovimento;
    }

    public boolean pediu(Long produtoId, TipoMovimentacao tipoMovimentacao, Integer quantidade) {
        return this.produtoId.equals(produtoId) && this.tipoMovimentacao == tipoMovimentacao
                && this.quantidade.equals(quantidade);
    }
}
