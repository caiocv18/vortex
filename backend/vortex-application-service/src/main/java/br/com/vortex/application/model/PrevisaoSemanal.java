package br.com.vortex.application.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.SequenceGenerator;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.OnDelete;
import org.hibernate.annotations.OnDeleteAction;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * A demanda de um produto numa semana, prevista por um modelo treinado fora daqui. Não é a da tool
 * {@code prever_demanda}, que continua na média móvel.
 *
 * <p>É uma linha por produto, semana e modelo. Ao contrário da chave de {@link Reposicao}, ela sai com o produto: a
 * exclusão em cascata é do banco, e {@code ProdutoService.excluir} não precisa saber que há previsões.
 */
@Entity
@Table(name = "previsao_semanal", uniqueConstraints = @UniqueConstraint(
        name = "uk_previsao_semanal_produto_semana_modelo", columnNames = {"produto_id", "semana", "modelo"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PrevisaoSemanal {

    public static final int TAMANHO_DO_MODELO = 100;
    /** Dígitos antes e depois da vírgula nas três quantidades. */
    public static final int INTEIROS = 10;
    public static final int DECIMAIS = 2;

    /** De 50 em 50, e não de 1 em 1 como nas outras entidades: um lote chega a 1.000 previsões. */
    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "previsao_semanal_seq")
    @SequenceGenerator(name = "previsao_semanal_seq", sequenceName = "previsao_semanal_seq", allocationSize = 50)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "produto_id", nullable = false)
    @OnDelete(action = OnDeleteAction.CASCADE)
    private Produto produto;

    /** A segunda-feira em que a semana começa. */
    @Column(nullable = false)
    private LocalDate semana;

    @Column(nullable = false, length = TAMANHO_DO_MODELO)
    private String modelo;

    @Column(nullable = false, precision = INTEIROS + DECIMAIS, scale = DECIMAIS)
    private BigDecimal quantidadePrevista;

    @Column(nullable = false, precision = INTEIROS + DECIMAIS, scale = DECIMAIS)
    private BigDecimal limiteInferior;

    @Column(nullable = false, precision = INTEIROS + DECIMAIS, scale = DECIMAIS)
    private BigDecimal limiteSuperior;

    @Column(nullable = false)
    private Instant geradoEm;

    public PrevisaoSemanal(Produto produto, LocalDate semana, String modelo) {
        this.produto = produto;
        this.semana = semana;
        this.modelo = modelo;
    }

    public void prever(BigDecimal quantidadePrevista, BigDecimal limiteInferior, BigDecimal limiteSuperior,
                       Instant geradoEm) {
        this.quantidadePrevista = quantidadePrevista;
        this.limiteInferior = limiteInferior;
        this.limiteSuperior = limiteSuperior;
        this.geradoEm = geradoEm;
    }

    public Chave chave() {
        return new Chave(produto.getId(), semana, modelo);
    }

    /** O que identifica uma previsão: outra com a mesma chave é a mesma, com valores novos. */
    public record Chave(Long produtoId, LocalDate semana, String modelo) {
    }
}
