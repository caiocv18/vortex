package br.com.vortex.application.repository;

import br.com.vortex.application.model.PrevisaoSemanal;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

/**
 * Repository para a entidade PrevisaoSemanal.
 */
@Repository
public interface PrevisaoSemanalRepository extends JpaRepository<PrevisaoSemanal, Long> {

    /** Na ordem em que vêm, que é também a dos UPDATEs do Hibernate. */
    List<PrevisaoSemanal> findBySemanaAndModeloAndProdutoIdInOrderByProdutoId(LocalDate semana, String modelo,
                                                                              Set<Long> produtos);

    Page<PrevisaoSemanal> findByProdutoIdAndSemanaBetween(Long produtoId, LocalDate primeira, LocalDate ultima,
                                                          Pageable pageable);
}
