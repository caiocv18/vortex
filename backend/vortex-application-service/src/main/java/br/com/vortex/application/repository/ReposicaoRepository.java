package br.com.vortex.application.repository;

import br.com.vortex.application.model.Reposicao;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * Repository para a entidade Reposicao.
 */
@Repository
public interface ReposicaoRepository extends JpaRepository<Reposicao, Long> {

    Optional<Reposicao> findByChaveIdempotencia(String chaveIdempotencia);
}
