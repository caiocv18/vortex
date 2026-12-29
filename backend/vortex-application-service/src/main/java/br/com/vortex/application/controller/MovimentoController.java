package br.com.vortex.application.controller;

import br.com.vortex.application.config.security.CanRead;
import br.com.vortex.application.config.security.CanWrite;
import br.com.vortex.application.dto.MovimentoEstoqueDTO;
import br.com.vortex.application.exception.ParametroInvalidoException;
import br.com.vortex.application.model.enums.TipoMovimentacao;
import br.com.vortex.application.service.MovimentoEstoqueService;
import br.com.vortex.application.service.MovimentoIdempotenteService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Controller para operações relacionadas a MovimentoEstoque.
 */
@RestController
@RequestMapping("/api/movimentos")
@Tag(name = "Movimentos de Estoque", description = "API para gerenciamento de movimentos de estoque (entradas e saídas), com controle automático de estoque e cálculo de valores de venda")
@CanWrite
public class MovimentoController {

    private static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    private static final Pattern UUID_COMPLETO = Pattern.compile("\\p{XDigit}{8}(-\\p{XDigit}{4}){3}-\\p{XDigit}{12}");

    private final MovimentoEstoqueService movimentoEstoqueService;
    private final MovimentoIdempotenteService movimentoIdempotenteService;

    public MovimentoController(MovimentoEstoqueService movimentoEstoqueService,
                               MovimentoIdempotenteService movimentoIdempotenteService) {
        this.movimentoEstoqueService = movimentoEstoqueService;
        this.movimentoIdempotenteService = movimentoIdempotenteService;
    }

    /**
     * Cria um novo movimento de estoque.
     *
     * @param movimentoEstoqueDTO DTO com os dados do movimento de estoque
     * @param idempotencyKey UUID que identifica o pedido do usuário; ausente, cada chamada cria um movimento
     * @return DTO do movimento de estoque criado, ou do que a chave já tinha gravado
     */
    @PostMapping
    @Operation(operationId = "createMovimento", summary = "Cria um novo movimento de estoque", description = "Cria um novo movimento de estoque com os dados fornecidos. "
            + "Com o cabeçalho Idempotency-Key, repetir o mesmo pedido devolve o movimento já criado, sem criar outro.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "201", description = "Movimento de estoque criado com sucesso, ou o que a Idempotency-Key já tinha criado",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = MovimentoEstoqueDTO.class))),
            @ApiResponse(responseCode = "400", description = "Dados ou Idempotency-Key inválidos, estoque insuficiente ou saldo acima do máximo",
                    content = @Content),
            @ApiResponse(responseCode = "404", description = "Produto não encontrado",
                    content = @Content),
            @ApiResponse(responseCode = "409", description = "A Idempotency-Key já foi usada com outros dados, ou o movimento dela foi excluído",
                    content = @Content)
    })
    public ResponseEntity<MovimentoEstoqueDTO> criar(
            @Parameter(description = "Dados do movimento de estoque a ser criado", required = true)
            @Valid @RequestBody MovimentoEstoqueDTO movimentoEstoqueDTO,
            @Parameter(in = ParameterIn.HEADER, description = "UUID escolhido por quem chama, um por movimento. Repetido pelo "
                    + "mesmo usuário com os mesmos dados, devolve o movimento já criado; é o que torna segura uma nova "
                    + "tentativa depois de uma chamada sem resposta", schema = @Schema(type = "string", format = "uuid"))
            @RequestHeader(name = IDEMPOTENCY_KEY, required = false) String idempotencyKey,
            @Parameter(hidden = true) Authentication authentication) {

        String usuario = usuarioDe(authentication);
        MovimentoEstoqueDTO createdMovimento = idempotencyKey == null
                ? movimentoEstoqueService.criar(movimentoEstoqueDTO, usuario)
                : movimentoIdempotenteService.criar(movimentoEstoqueDTO, usuario, chaveDe(idempotencyKey));
        return new ResponseEntity<>(createdMovimento, HttpStatus.CREATED);
    }

    /**
     * Lida como texto porque a conversão do Spring trata o cabeçalho vazio como ausente, e o {@code UUID.fromString}
     * aceita grupos curtos ou compridos demais: quem mandou ficaria sem a proteção, ou com a chave de outro pedido.
     */
    private static UUID chaveDe(String idempotencyKey) {
        if (!UUID_COMPLETO.matcher(idempotencyKey).matches()) {
            throw new ParametroInvalidoException("O cabeçalho '" + IDEMPOTENCY_KEY + "' deve ser um UUID");
        }
        return UUID.fromString(idempotencyKey);
    }

    /**
     * Usuário que vai no {@code userId} dos eventos: o principal que o JwtAuthenticationFilter montou, que é o
     * username da validação do token. O pipeline de dados junta movimentos e logins pelo HMAC desse username
     * (normalizado), então ele precisa ser o mesmo texto que o auth publica no {@code username} dos eventos.
     * Sem autenticação (chamada direta, fora da cadeia HTTP) o evento sai sem usuário.
     */
    private static String usuarioDe(Authentication authentication) {
        return authentication == null ? null : authentication.getName();
    }

    /**
     * Busca uma página de movimentos de estoque, com filtros opcionais pela descrição do produto e pelo tipo.
     *
     * @param q trecho da descrição do produto; nulo ou em branco não filtra
     * @param tipo ENTRADA ou SAIDA; ausente traz os dois
     * @param pageable página (a partir de 0), tamanho (padrão 20, teto 100) e ordenação (padrão dataMovimento,desc)
     * @return Página de DTOs dos movimentos de estoque, no formato do {@link PagedModel}
     */
    @CanRead
    @GetMapping
    @Operation(operationId = "findAllMovimentos", summary = "Busca os movimentos de estoque, uma página por vez",
            description = "Retorna uma página de movimentos no formato {\"content\": [...], \"page\": {\"size\", "
                    + "\"number\", \"totalElements\", \"totalPages\"}}. Sem parâmetros: page=0, size=20, "
                    + "sort=dataMovimento,desc. Um size acima de 100 é atendido com 100. O q filtra pela descrição do "
                    + "produto (contém, sem diferenciar maiúsculas) e o tipo pela movimentação; ausentes, não filtram.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Operação bem-sucedida"),
            @ApiResponse(responseCode = "400", description = "Tipo de movimentação inválido, ordenação por propriedade inexistente ou q com caractere nulo",
                    content = @Content)
    })
    public ResponseEntity<PagedModel<MovimentoEstoqueDTO>> buscar(
            @Parameter(description = "Trecho da descrição do produto (contém, sem diferenciar maiúsculas)",
                    example = "notebook")
            @RequestParam(required = false) String q,
            @Parameter(description = "Tipo de movimentação; ausente traz entradas e saídas")
            @RequestParam(required = false) TipoMovimentacao tipo,
            @ParameterObject @PageableDefault(size = 20, sort = "dataMovimento", direction = Sort.Direction.DESC)
            Pageable pageable) {

        return ResponseEntity.ok(new PagedModel<>(movimentoEstoqueService.buscar(q, tipo, pageable)));
    }

    /**
     * Busca um movimento de estoque pelo ID.
     *
     * @param id ID do movimento de estoque
     * @return DTO do movimento de estoque
     */
    @CanRead
    @GetMapping("/{id}")
    @Operation(operationId = "findMovimentoById", summary = "Busca um movimento de estoque pelo ID", description = "Retorna um movimento de estoque específico pelo seu ID")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Operação bem-sucedida",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = MovimentoEstoqueDTO.class))),
            @ApiResponse(responseCode = "404", description = "Movimento de estoque não encontrado",
                    content = @Content)
    })
    public ResponseEntity<MovimentoEstoqueDTO> buscarPorId(
            @Parameter(description = "ID do movimento de estoque a ser buscado", required = true)
            @PathVariable Long id) {

        MovimentoEstoqueDTO movimento = movimentoEstoqueService.buscarPorId(id);
        return ResponseEntity.ok(movimento);
    }

    /**
     * Atualiza um movimento de estoque.
     * Atenção: Esta operação é complexa e deve garantir a consistência do estoque.
     *
     * @param id ID do movimento de estoque
     * @param movimentoEstoqueDTO DTO com os novos dados do movimento de estoque
     * @return DTO do movimento de estoque atualizado
     */
    @PutMapping("/{id}")
    @Operation(operationId = "updateMovimento", summary = "Atualiza um movimento de estoque", description = "Atualiza um movimento de estoque existente com os dados fornecidos")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Movimento de estoque atualizado com sucesso",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = MovimentoEstoqueDTO.class))),
            @ApiResponse(responseCode = "400", description = "Dados inválidos, estoque insuficiente ou saldo acima do máximo",
                    content = @Content),
            @ApiResponse(responseCode = "404", description = "Movimento de estoque ou produto não encontrado",
                    content = @Content)
    })
    public ResponseEntity<MovimentoEstoqueDTO> atualizar(
            @Parameter(description = "ID do movimento de estoque a ser atualizado", required = true)
            @PathVariable Long id,
            @Parameter(description = "Novos dados do movimento de estoque", required = true)
            @Valid @RequestBody MovimentoEstoqueDTO movimentoEstoqueDTO) {

        MovimentoEstoqueDTO updatedMovimento = movimentoEstoqueService.atualizar(id, movimentoEstoqueDTO);
        return ResponseEntity.ok(updatedMovimento);
    }

    /**
     * Exclui um movimento de estoque.
     * Atenção: Esta operação é complexa e deve garantir a consistência do estoque.
     *
     * @param id ID do movimento de estoque
     * @return Resposta sem conteúdo
     */
    @DeleteMapping("/{id}")
    @Operation(operationId = "deleteMovimento", summary = "Exclui um movimento de estoque", description = "Exclui um movimento de estoque existente pelo seu ID")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "204", description = "Movimento de estoque excluído com sucesso",
                    content = @Content),
            @ApiResponse(responseCode = "400", description = "A exclusão deixaria o estoque do produto negativo ou acima do máximo",
                    content = @Content),
            @ApiResponse(responseCode = "404", description = "Movimento de estoque não encontrado",
                    content = @Content)
    })
    public ResponseEntity<Void> excluir(
            @Parameter(description = "ID do movimento de estoque a ser excluído", required = true)
            @PathVariable Long id) {

        movimentoEstoqueService.excluir(id);
        return ResponseEntity.noContent().build();
    }
}
