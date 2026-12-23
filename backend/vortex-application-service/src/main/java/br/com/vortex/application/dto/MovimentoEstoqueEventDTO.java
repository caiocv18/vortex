package br.com.vortex.application.dto;

import br.com.vortex.application.model.enums.TipoMovimentacao;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * DTO para eventos de movimentação de estoque no Kafka.
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class MovimentoEstoqueEventDTO extends KafkaEventDTO {
    
    /**
     * ID do movimento de estoque
     */
    private Long movimentoId;
    
    /**
     * ID do produto
     */
    private Long produtoId;
    
    /**
     * Descrição do produto
     */
    private String produtoDescricao;
    
    /**
     * Tipo de movimentação (ENTRADA/SAIDA)
     */
    private TipoMovimentacao tipoMovimentacao;
    
    /**
     * Quantidade movimentada
     */
    private Integer quantidadeMovimentada;
    
    /**
     * Valor de venda de uma unidade (para saídas)
     */
    private BigDecimal valorVenda;
    
    /**
     * Valor do fornecedor de uma unidade: o do cadastro do produto na hora do movimento
     */
    private BigDecimal valorFornecedor;
    
    /**
     * Quantidade em estoque antes da movimentação
     */
    private Integer estoqueAnterior;
    
    /**
     * Quantidade em estoque após a movimentação
     */
    private Integer estoqueAtual;
    
    /**
     * Data da movimentação
     */
    private LocalDateTime dataMovimento;
    
    /**
     * Lucro da saída inteira: (valorVenda - valorFornecedor) * quantidadeMovimentada
     */
    private BigDecimal lucro;
    
    /**
     * Tipo de produto
     */
    private String tipoProduto;

    public MovimentoEstoqueEventDTO() {
        super("MOVIMENTO_ESTOQUE");
    }
} 