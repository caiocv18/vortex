package br.com.vortex.application.repository;

import br.com.vortex.application.model.MovimentoIdempotente;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

/**
 * Repository para a entidade MovimentoIdempotente.
 */
@Repository
public interface MovimentoIdempotenteRepository extends JpaRepository<MovimentoIdempotente, Long> {

    Optional<MovimentoIdempotente> findByUsuarioAndChaveIdempotencia(String usuario, UUID chaveIdempotencia);
}
