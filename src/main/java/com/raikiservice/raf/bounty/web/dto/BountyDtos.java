package com.raikiservice.raf.bounty.web.dto;

import java.time.Instant;
import java.util.List;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Chasse aux cles : echanges avec l'app joueur et le back-office. */
public final class BountyDtos {

    public static final int MAX_KEYS = 20;

    // --- App joueur -----------------------------------------------------------------

    /**
     * Ecran de la chasse : la prime affichee (en cours, ou la derniere terminee tant
     * qu'aucune autre n'a commence ; null s'il n'y en a jamais eu), son classement et le
     * tableau d'honneur.
     */
    public record HuntResponse(
            String name,
            String subtitle,
            PlayerBounty bounty,
            List<LeaderboardEntry> leaderboard,
            LeaderboardEntry me,
            List<HallOfFameEntry> hallOfFame) {
    }

    /** Jamais le quiz d'une cle : rien ne doit indiquer ou elle se cache. */
    public record PlayerBounty(
            Long id,
            long amountHtg,
            String status,
            boolean inOrder,
            Instant startedAt,
            Instant finishedAt,
            String winnerName,
            int players,
            int myKeys,
            List<PlayerKey> keys) {
    }

    /**
     * {@code foundCount} : joueurs qui l'ont trouvee. Mode abonnement : {@code hint2} (abonnes)
     * et {@code hint3} (plan le plus haut), null si le plan du joueur ne les montre pas ;
     * {@code lockedHints} : indices qui existent mais restent caches pour lui.
     */
    public record PlayerKey(int position, String name, String color, String hint, boolean foundByMe,
            int foundCount, String hint2, String hint3, int lockedHints) {
    }

    /** {@code positions} : cles obtenues, par leur numero ; {@code plan} : badge du plan payant (mode abonnement). */
    public record LeaderboardEntry(int rank, String displayName, int keys, List<Integer> positions,
            Instant lastFoundAt, boolean me, String plan) {
    }

    public record HallOfFameEntry(Long id, String winnerName, long amountHtg, int keys, Instant wonAt) {
    }

    /** Cle trouvee pendant une partie, montree a la fin de celle-ci. */
    public record KeyFound(int position, String name, String color, int myKeys, int totalKeys,
            boolean wonBounty, long amountHtg) {
    }

    // --- Back-office ----------------------------------------------------------------

    public record Config(String name, String subtitle, boolean autoPayout) {
    }

    public record ConfigRequest(
            @NotBlank @Size(max = 60) String name,
            @NotBlank @Size(max = 140) String subtitle,
            @NotNull Boolean autoPayout) {
    }

    public record CreateRequest(
            @NotBlank @Size(max = 120) String title,
            @NotNull @Min(1) @Max(100_000_000) Long amountHtg,
            @NotNull Boolean inOrder,
            @NotNull @Min(1) @Max(MAX_KEYS) Integer keyCount) {
    }

    public record UpdateRequest(
            @NotBlank @Size(max = 120) String title,
            @NotNull @Min(1) @Max(100_000_000) Long amountHtg,
            @NotNull Boolean inOrder) {
    }

    public record KeyCountRequest(@NotNull @Min(1) @Max(MAX_KEYS) Integer keyCount) {
    }

    public record KeyRequest(
            @NotBlank @Size(max = 60) String name,
            @NotBlank @Pattern(regexp = "^#[0-9A-Fa-f]{6}$") String color,
            @Size(max = 500) String hint,
            Long quizId,
            /** Mode abonnement : 2e indice, pour les abonnes (Chasseur et plus). */
            @Size(max = 500) String hint2,
            /** Mode abonnement : 3e indice, pour le plan le plus haut (Legende). */
            @Size(max = 500) String hint3) {

        public KeyRequest(String name, String color, String hint, Long quizId) {
            this(name, color, hint, quizId, null, null);
        }
    }

    public record CancelRequest(@Size(max = 255) String reason) {
    }

    public record AdminSummary(
            Long id,
            String title,
            long amountHtg,
            String status,
            int keys,
            int players,
            String winnerName,
            String payoutStatus,
            Instant startedAt,
            Instant finishedAt,
            Instant createdAt) {
    }

    public record AdminDetail(
            Long id,
            String title,
            long amountHtg,
            boolean inOrder,
            String status,
            Instant startedAt,
            Instant finishedAt,
            Long winnerUserId,
            String winnerName,
            String payoutStatus,
            Instant paidAt,
            String cancelReason,
            Instant createdAt,
            List<AdminKey> keys,
            List<AdminLeaderboardEntry> leaderboard,
            List<Refusal> refusals) {
    }

    /** Gagnant refuse : ses cles retirees, plus de collecte dans cette prime. */
    public record Refusal(Long userId, String name, String reason, int keysRemoved, String byName, Instant at) {
    }

    public record RefuseRequest(@NotBlank @Size(max = 255) String reason) {
    }

    /**
     * {@code warnings} : raisons pour lesquelles la cle pourrait etre introuvable (quiz
     * masque, ferme, gratuit...). {@code firstFinderName} : premier joueur a l'avoir trouvee.
     */
    public record AdminKey(
            Long id,
            int position,
            String name,
            String color,
            String hint,
            String hint2,
            String hint3,
            Long quizId,
            String quizTitle,
            Instant placedAt,
            int foundCount,
            String firstFinderName,
            Instant firstFoundAt,
            List<String> warnings) {
    }

    public record AdminLeaderboardEntry(int rank, Long userId, String name, int keys, List<Integer> positions,
            Instant lastFoundAt) {
    }

    /** Quiz solo proposes pour cacher une cle ; {@code eligible} faux : refuse, voir {@code reason}. */
    public record QuizOption(Long id, String title, String status, boolean hidden, boolean eligible, String reason) {
    }

    private BountyDtos() {
    }
}
