package br.com.vortex.application.controller;

import br.com.vortex.application.config.security.CanRead;
import br.com.vortex.application.config.security.CanWrite;
import br.com.vortex.application.dto.PrevisaoLoteDTO;
import br.com.vortex.application.dto.PrevisaoSemanalDTO;
import br.com.vortex.application.service.PrevisaoSemanalService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.InitBinder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Controller para as previsões semanais de demanda.
 */
@RestController
@RequestMapping("/api/previsoes")
@Tag(name = "Previsões", description = "API para as previsões semanais de demanda, geradas por um modelo de fora")
@CanWrite
public class PrevisaoController {

    private final PrevisaoSemanalService previsaoSemanalService;

    public PrevisaoController(PrevisaoSemanalService previsaoSemanalService) {
        this.previsaoSemanalService = previsaoSemanalService;
    }

    /**
     * Troca o validador do lote pelo que para nos primeiros erros. Como os outros métodos, passa pelo {@code @CanWrite} da
     * classe, e o Spring MVC o chama entre a leitura e a validação do corpo: quem não pode gravar para aqui, com o 403.
     *
     * @param binder o que valida o corpo de {@link #gravar}
     */
    @InitBinder("previsaoLoteDTO")
    public void validarOLotePorPartes(WebDataBinder binder) {
        binder.replaceValidators(new ValidadorDoLote(binder.getValidator()));
    }

    /**
     * Grava um lote de previsões, todas ou nenhuma. Repetir o lote não duplica nada.
     *
     * @param lote as previsões
     * @return Resposta sem conteúdo
     */
    @PostMapping("/lote")
    @Operation(operationId = "savePrevisoes", summary = "Grava um lote de previsões semanais",
            description = "Grava até 1.000 previsões numa transação só. A que já existe para o mesmo produto, semana e "
                    + "modelo é atualizada, então o mesmo lote pode ser reenviado.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "204", description = "Previsões gravadas",
                    content = @Content),
            @ApiResponse(responseCode = "400", description = "Lote vazio, grande demais ou com previsão repetida, semana que "
                    + "não é uma segunda-feira, data fora do período, quantidade negativa ou fora dos limites. Os erros dos "
                    + "itens param no item em que chegam a 20",
                    content = @Content),
            @ApiResponse(responseCode = "404", description = "Um dos produtos não existe; nada foi gravado",
                    content = @Content),
            @ApiResponse(responseCode = "413", description = "Corpo com mais de 1 MB",
                    content = @Content)
    })
    public ResponseEntity<Void> gravar(@Valid @RequestBody PrevisaoLoteDTO lote) {
        previsaoSemanalService.gravar(lote.previsoes());
        return ResponseEntity.noContent().build();
    }

    /**
     * Busca as previsões de um produto, da semana atual em diante.
     *
     * @param produtoId ID do produto
     * @param semanas quantas semanas, contando a atual, de 1 a 52
     * @param pageable página (a partir de 0), tamanho (padrão 20, teto 100) e ordenação (padrão semana)
     * @return Página de previsões, no formato do {@link PagedModel}
     */
    @CanRead
    @GetMapping
    @Operation(operationId = "findPrevisoes", summary = "Busca as previsões semanais de um produto",
            description = "Retorna uma página de previsões, da semana atual (a que começou na última segunda-feira, no fuso "
                    + "America/Sao_Paulo) em diante. Com mais de um modelo, há uma linha por modelo em cada semana. Sem "
                    + "parâmetros de página: page=0, size=20, sort=semana.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Operação bem-sucedida"),
            @ApiResponse(responseCode = "400", description = "Parâmetro ausente, semanas fora de 1 a 52 ou ordenação por propriedade inexistente",
                    content = @Content),
            @ApiResponse(responseCode = "404", description = "Produto não encontrado",
                    content = @Content)
    })
    public ResponseEntity<PagedModel<PrevisaoSemanalDTO>> buscar(
            @Parameter(description = "ID do produto", example = "1")
            @RequestParam Long produtoId,
            @Parameter(description = "Quantas semanas, contando a atual, de 1 a 52", example = "8")
            @RequestParam Integer semanas,
            @ParameterObject @PageableDefault(size = 20, sort = "semana") Pageable pageable) {

        return ResponseEntity.ok(new PagedModel<>(previsaoSemanalService.buscar(produtoId, semanas, pageable)));
    }
}
