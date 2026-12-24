package br.com.vortex.application.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * DTO para transferência de dados de Produto.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "DTO para transferência de dados de Produto")
public class ProdutoDTO {

    @Schema(description = "ID do produto", example = "1")
    private Long id;

    @NotBlank(message = "A descrição do produto é obrigatória")
    @Size(min = 1, max = 255, message = "A descrição do produto deve ter de 1 a 255 caracteres")
    @Pattern(regexp = SemCaractereNulo.REGEX, message = "A descrição do produto não pode ter o caractere nulo")
    @Schema(description = "Descrição do produto", example = "Smartphone Samsung Galaxy S21", required = true)
    private String descricao;

    @NotNull(message = "O valor do fornecedor é obrigatório")
    @Positive(message = "O valor do fornecedor deve ser positivo")
    @Digits(integer = 36, fraction = 2, message = "O valor do fornecedor deve ter até 36 dígitos inteiros e 2 casas decimais")
    @Schema(description = "Valor do fornecedor, com até 2 casas decimais", example = "1500.00", required = true)
    private BigDecimal valorFornecedor;

    @PositiveOrZero(message = "A quantidade em estoque não pode ser negativa")
    @Schema(description = "Quantidade em estoque. Sem ela, a criação começa em 0 e a atualização mantém o saldo",
            example = "10")
    private Integer quantidadeEmEstoque;

    @NotNull(message = "O tipo de produto é obrigatório")
    @Schema(description = "ID do tipo de produto", example = "1", required = true)
    private Long tipoProdutoId;
}