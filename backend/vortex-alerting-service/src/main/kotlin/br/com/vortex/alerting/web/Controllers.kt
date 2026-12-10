package br.com.vortex.alerting.web

import br.com.vortex.alerting.domain.StatusAlerta
import br.com.vortex.alerting.seguranca.PodeEscrever
import br.com.vortex.alerting.seguranca.PodeLer
import br.com.vortex.alerting.servico.AlertaNaoEncontradoException
import br.com.vortex.alerting.servico.AlertaService
import br.com.vortex.alerting.servico.RegraNaoEncontradaException
import br.com.vortex.alerting.servico.RegraService
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.RestControllerAdvice

@RestController
@RequestMapping("/api/regras")
@PodeEscrever
class RegraController(
    private val regraService: RegraService,
) {
    @GetMapping
    @PodeLer
    fun listar(): List<RegraResponse> = regraService.listar().map { it.paraResponse() }

    @GetMapping("/{produtoId}")
    @PodeLer
    fun buscar(
        @PathVariable produtoId: Long,
    ): RegraResponse = regraService.buscar(produtoId).paraResponse()

    @PutMapping("/{produtoId}")
    fun definir(
        @PathVariable produtoId: Long,
        @Valid @RequestBody request: DefinirRegraRequest,
    ): RegraResponse = regraService.definir(produtoId, request.quantidadeMinima).paraResponse()

    @DeleteMapping("/{produtoId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun remover(
        @PathVariable produtoId: Long,
    ) = regraService.remover(produtoId)
}

@RestController
@RequestMapping("/api/alertas")
@PodeEscrever
class AlertaController(
    private val alertaService: AlertaService,
) {
    @GetMapping
    @PodeLer
    fun listar(
        @RequestParam(required = false) status: StatusAlerta?,
    ): List<AlertaResponse> = alertaService.listar(status).map { it.paraResponse() }

    @PatchMapping("/{id}/reconhecimento")
    fun reconhecer(
        @PathVariable id: Long,
    ): AlertaResponse = alertaService.reconhecer(id).paraResponse()
}

@RestControllerAdvice
class ErrosHandler {
    @ExceptionHandler(AlertaNaoEncontradoException::class, RegraNaoEncontradaException::class)
    fun naoEncontrado(e: RuntimeException): ProblemDetail = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.message)
}
