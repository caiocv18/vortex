package br.com.vortex.authorization.entity;

import br.com.vortex.authorization.config.BusinessTime;
import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import io.quarkus.runtime.util.HashUtil;
import jakarta.persistence.*;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * Um refresh token emitido. Cada login ou cadastro abre uma família, e cada uso troca o token por outro da
 * mesma família (ver docs/adr/0022). A família é a sessão: ela cai inteira, e basta uma linha revogada para
 * nenhum token dela valer.
 */
@Entity
@Table(name = "refresh_tokens", schema = "auth")
public class RefreshToken extends PanacheEntityBase {

    @Id
    @GeneratedValue
    @Column(name = "id")
    public UUID id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    public User user;

    // Só o hash: quem ler o banco não renova sessão nenhuma. SHA-256 sem sal basta, porque o token é
    // assinado e aleatório, e não uma senha que se adivinhe.
    @Column(name = "token_hash", nullable = false, unique = true, length = 64)
    public String tokenHash;

    @Column(name = "family_id", nullable = false)
    public UUID familyId;

    @Column(name = "rotated_at")
    public OffsetDateTime rotatedAt;

    @Column(name = "expires_at", nullable = false)
    public OffsetDateTime expiresAt;

    @Column(name = "revoked")
    public Boolean revoked = false;

    @Column(name = "created_at")
    public OffsetDateTime createdAt;

    @PrePersist
    public void prePersist() {
        if (createdAt == null) {
            createdAt = OffsetDateTime.now(BusinessTime.ZONE);
        }
        if (revoked == null) {
            revoked = false;
        }
    }

    public static String hash(String token) {
        return HashUtil.sha256(token);
    }

    public static RefreshToken findByToken(String token) {
        return find("tokenHash", hash(token)).firstResult();
    }

    /**
     * Token dentro da validade e de uma família viva, já trocado ou não: quem trata a troca é o {@link #rotate()}.
     * A condição olha a família, e não a linha, porque uma renovação simultânea à revogação grava o token novo
     * depois do UPDATE que revogou os outros, e esse token nasceria valendo.
     */
    public static RefreshToken findValidToken(String token) {
        return find("""
                FROM RefreshToken t WHERE t.tokenHash = ?1 AND t.expiresAt > ?2
                AND NOT EXISTS (SELECT 1 FROM RefreshToken f WHERE f.familyId = t.familyId AND f.revoked = true)
                """, hash(token), OffsetDateTime.now(BusinessTime.ZONE)).firstResult();
    }

    public static void revokeFamily(UUID familyId) {
        update("revoked = true WHERE familyId = ?1 AND revoked = false", familyId);
    }

    public static void revokeAllUserTokens(UUID userId) {
        update("revoked = true WHERE user.id = ?1 AND revoked = false", userId);
    }

    /**
     * Marca o token como trocado só se ninguém o trocou antes, numa única instrução UPDATE, como o
     * {@link PasswordResetToken#consume}: de duas renovações simultâneas, só uma recebe true. Quem recebe false
     * passa a ter em rotatedAt a data gravada pela outra transação, que a entidade já carregada não veria.
     */
    public boolean rotate() {
        boolean first = update("rotatedAt = ?1 WHERE id = ?2 AND rotatedAt IS NULL",
                               OffsetDateTime.now(BusinessTime.ZONE), id) == 1;
        if (!first) {
            getEntityManager().refresh(this);
        }
        return first;
    }

    public boolean rotatedWithin(Duration tolerance) {
        return rotatedAt.plus(tolerance).isAfter(OffsetDateTime.now(BusinessTime.ZONE));
    }
}
