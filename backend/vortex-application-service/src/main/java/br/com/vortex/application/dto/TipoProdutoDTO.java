package br.com.vortex.application.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * DTO para transferência de dados de TipoProduto.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "DTO para transferência de dados de Tipo de Produto")
public class TipoProdutoDTO {

    @Schema(description = "ID do tipo de produto", example = "1")
    private Long id;

    @NotBlank(message = "O nome do tipo de produto é obrigatório")
    @Size(min = 1, max = 255, message = "O nome do tipo de produto deve ter de 1 a 255 caracteres")
    @Pattern(regexp = SemCaractereNulo.REGEX, message = "O nome do tipo de produto não pode ter o caractere nulo")
    @Schema(description = "Nome do tipo de produto", example = "Eletrônicos", required = true)
    private String nome;
}