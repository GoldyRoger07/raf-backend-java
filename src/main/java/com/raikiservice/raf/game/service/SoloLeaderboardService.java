package com.raikiservice.raf.game.service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.game.web.dto.SoloLeaderboardResponse;
import com.raikiservice.raf.game.web.dto.SoloLeaderboardResponse.Entry;
import com.raikiservice.raf.quiz.domain.Quiz;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import com.raikiservice.raf.subscription.service.SubscriptionService;
import java.util.Map;
import org.springframework.transaction.annotation.Transactional;

/**
 * Classement d'un quiz solo, montre aux joueurs comme preuve sociale.
 *
 * <p>Une ligne par joueur : son meilleur nombre de bonnes reponses sur ce quiz et la
 * somme des prix de ses sans-fautes sur ce quiz. Tri : meilleur score, puis plus gros
 * gain, puis le premier a avoir atteint ce score. Les {@value #TOP} premiers, plus la
 * place du joueur qui regarde s'il n'y est pas.
 *
 * <p>Comptent les parties soumises ; jamais les parties invalidees ou expirees, les
 * comptes ou parties de test, ni le personnel. Les noms sont masques (« Je*** Do*** »).
 */
@Service
@RequiredArgsConstructor
public class SoloLeaderboardService {

    static final int TOP = 50;

    /** Meilleur score et gains par joueur, puis rang ; partage par la liste et le resume. */
    private static final String RANKED = """
            WITH per_player AS (
                SELECT gs.user_id,
                       MAX(gs.correct_count) AS best,
                       COALESCE(SUM(CASE WHEN gs.won THEN gs.prize_htg ELSE 0 END), 0) AS won_htg,
                       -- Mode abonnement : pas de prix verse, le sans-faute compte quand meme.
                       SUM(CASE WHEN gs.won OR (gs.subscription_plan IS NOT NULL AND gs.perfect) THEN 1 ELSE 0 END)
                           AS perfects
                FROM game_sessions gs
                JOIN users u ON u.id = gs.user_id
                WHERE gs.quiz_id = ? AND gs.game_mode = 'SOLO' AND gs.status = 'SUBMITTED'
                  AND gs.started_at >= ?
                  AND gs.is_test = FALSE AND u.is_test = FALSE
                  AND NOT EXISTS (SELECT 1 FROM user_roles ur JOIN roles r ON r.id = ur.role_id
                                  WHERE ur.user_id = u.id AND r.name IN ('ADMIN', 'SUPER_ADMIN', 'MODERATOR'))
                GROUP BY gs.user_id
            ),
            reached AS (
                SELECT p.*,
                       (SELECT MIN(g2.submitted_at) FROM game_sessions g2
                        WHERE g2.user_id = p.user_id AND g2.quiz_id = ? AND g2.game_mode = 'SOLO'
                          AND g2.status = 'SUBMITTED' AND g2.started_at >= ?
                          AND g2.correct_count = p.best) AS reached_at,
                       (SELECT MIN(TIMESTAMPDIFF(MICROSECOND, g3.started_at, g3.submitted_at)) DIV 1000
                        FROM game_sessions g3
                        WHERE g3.user_id = p.user_id AND g3.quiz_id = ? AND g3.game_mode = 'SOLO'
                          AND g3.status = 'SUBMITTED' AND g3.started_at >= ?
                          AND g3.correct_count = p.best) AS best_ms
                FROM per_player p
            ),
            ranked AS (
                SELECT r.*, ROW_NUMBER() OVER (ORDER BY %s) AS rk
                FROM reached r
            )
            """;

    /** Classement historique : score, gains, premier arrive. */
    private static final String ORDER_PRIZE = "r.best DESC, r.won_htg DESC, r.reached_at ASC, r.user_id ASC";
    /** Mode abonnement (pas de gains en solo) : score, puis la partie la plus rapide a ce score. */
    private static final String ORDER_TIME = "r.best DESC, r.best_ms ASC, r.reached_at ASC, r.user_id ASC";

    private final JdbcTemplate jdbc;
    private final SubscriptionService subscriptionService;

    @Transactional(readOnly = true)
    public SoloLeaderboardResponse leaderboard(Quiz quiz, Long viewerId) {
        if (!quiz.isSolo()) {
            throw ApiException.notFound("Classement solo");
        }
        Long quizId = quiz.getId();
        // Nombre de questions change : seules les parties lancees depuis comptent.
        Timestamp since = Timestamp.from(quiz.getLeaderboardSince() == null ? Instant.EPOCH : quiz.getLeaderboardSince());

        boolean subscriptionMode = subscriptionService.enabled();
        String ranked = RANKED.formatted(subscriptionMode ? ORDER_TIME : ORDER_PRIZE);
        List<Row> rows = jdbc.query(ranked + """
                SELECT ranked.rk, ranked.user_id, ranked.best, ranked.won_htg, ranked.perfects, ranked.best_ms,
                       u.first_name, u.last_name
                FROM ranked JOIN users u ON u.id = ranked.user_id
                WHERE ranked.rk <= ? OR ranked.user_id = ?
                ORDER BY ranked.rk
                """, (rs, row) -> entry(rs, viewerId), quizId, since, quizId, since, quizId, since, TOP, viewerId);

        // Badge du plan payant de chaque joueur (mode abonnement seulement).
        Map<Long, String> plans = subscriptionService.paidPlans(rows.stream().map(Row::userId).toList());
        List<Entry> entries = rows.stream().map(r -> r.entry(plans.get(r.userId()))).toList();
        List<Entry> top = entries.stream().filter(e -> e.rank() <= TOP).toList();
        Entry me = entries.stream().filter(Entry::me).findFirst().orElse(null);

        Totals totals = jdbc.queryForObject(ranked + """
                SELECT COUNT(*) AS players, COALESCE(SUM(perfects), 0) AS perfects,
                       COALESCE(SUM(won_htg), 0) AS won_htg
                FROM ranked
                """, (rs, row) -> new Totals(rs.getLong("players"), rs.getLong("perfects"), rs.getLong("won_htg")),
                quizId, since, quizId, since, quizId, since);

        return new SoloLeaderboardResponse(quizId, quiz.getTitle(), quiz.getQuestionsPerGame(),
                totals.players(), totals.perfects(), totals.wonHtg(), top, me, subscriptionMode);
    }

    private record Totals(long players, long perfects, long wonHtg) {
    }

    /** Ligne lue, avant le badge du plan. */
    private record Row(long userId, int rank, String name, int best, long wonHtg, int perfects, Long bestMs,
            boolean me) {
        Entry entry(String plan) {
            return new Entry(rank, name, best, wonHtg, perfects, me, bestMs, plan);
        }
    }

    private static Row entry(ResultSet rs, Long viewerId) throws SQLException {
        long userId = rs.getLong("user_id");
        return new Row(userId, rs.getInt("rk"), mask(rs.getString("first_name"), rs.getString("last_name")),
                rs.getInt("best"), rs.getLong("won_htg"), rs.getInt("perfects"), rs.getObject("best_ms", Long.class),
                viewerId != null && viewerId == userId);
    }

    /** « Jean-Baptiste Dorvil » donne « Je*** Do*** » : reconnaissable par soi, pas par les autres. */
    public static String mask(String firstName, String lastName) {
        String first = part(firstName);
        String last = part(lastName);
        return last.isEmpty() ? first : first.isEmpty() ? last : first + " " + last;
    }

    private static String part(String name) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        // Par points de code : un prenom accentue ou un emoji ne doit pas etre coupe en deux.
        int end = trimmed.offsetByCodePoints(0, Math.min(2, trimmed.codePointCount(0, trimmed.length())));
        return trimmed.substring(0, end) + "***";
    }
}
