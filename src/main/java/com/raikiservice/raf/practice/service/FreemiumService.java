package com.raikiservice.raf.practice.service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import com.raikiservice.raf.common.audit.AuditService;
import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.common.settings.SettingKeys;
import com.raikiservice.raf.common.settings.SettingsService;
import com.raikiservice.raf.fraud.service.FraudProfileService;
import com.raikiservice.raf.notification.service.NotificationMessages;
import com.raikiservice.raf.notification.service.NotificationService;
import com.raikiservice.raf.quiz.domain.GameMode;
import com.raikiservice.raf.quiz.domain.Quiz;
import com.raikiservice.raf.quiz.domain.QuizStatus;
import com.raikiservice.raf.quiz.repository.QuizRepository;
import com.raikiservice.raf.quiz.service.QuizAccess;
import com.raikiservice.raf.quiz.service.QuizService;
import com.raikiservice.raf.quiz.web.dto.QuizResponse;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Freemium : l'entrainement gratuit sert de porte d'entree aux quiz solo payants.
 *
 * <ul>
 *   <li>Interrupteur {@code app.freemium.enabled}, coupe par defaut. Coupe, l'entrainement
 *       fonctionne comme avant (seules les limites par sujet s'appliquent toujours).</li>
 *   <li>Chaque sujet d'entrainement peut etre relie a la main a un quiz solo payant. Les
 *       questions restent celles du sujet d'entrainement : le quiz payant n'est jamais
 *       devoile. Le quiz est propose au joueur quand ses entrainements du jour sont
 *       epuises, s'il lui est visible (ouvert, non masque, pas de test).</li>
 *   <li>Rappel unique par joueur, dans l'app et par email, apres {@code reminderAfter}
 *       entrainements termines sans aucune partie solo.</li>
 *   <li>Le gratuit ne rapporte que de l'XP : il ne compte ni pour le classement solo, ni
 *       pour la chasse aux cles (qui ne lisent que les parties solo).</li>
 * </ul>
 *
 * <p>Une partie solo « payante » (statistiques) : partie solo hors test avec un prix
 * d'entree ; la premiere partie offerte n'en est pas une.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FreemiumService {

    public static final int DEFAULT_REMINDER_AFTER = 5;
    public static final int MAX_REMINDER_AFTER = 100;
    public static final int MAX_STATS_DAYS = 365;

    private final JdbcTemplate jdbc;
    private final SettingsService settingsService;
    private final QuizRepository quizRepository;
    private final QuizService quizService;
    private final QuizAccess quizAccess;
    private final FraudProfileService fraudProfileService;
    private final NotificationService notificationService;
    private final AuditService auditService;
    private final com.raikiservice.raf.subscription.service.SubscriptionService subscriptionService;

    /**
     * Reglages globaux ; dailyLimit = entrainements par jour des sujets sans limite propre,
     * questions = questions par partie des sujets sans valeur propre.
     */
    public record Config(boolean enabled, int reminderAfter, int dailyLimit, int questions) {
    }

    /** Quiz solo payant propose au joueur, avec les valeurs qu'il paiera et jouera. */
    public record Offer(Long quizId, String title, String bannerUrl, int ticketPriceCredits, Long soloPrizeHtg,
            Integer cashbackPercent) {
    }

    /**
     * Back-office : un sujet d'entrainement, sa limite propre, ses questions par partie
     * (null = valeur globale), ses questions publiees et son quiz relie.
     */
    public record SubjectSetting(Long categoryId, String name, boolean active, Integer dailyLimit,
            Integer questions, long publishedQuestions, Long quizId, String quizTitle, String quizStatus,
            boolean quizOffered) {
    }

    /** Back-office : quiz solo qu'on peut relier a un sujet. */
    public record QuizChoice(Long id, String title, String status) {
    }

    public record DayStat(LocalDate day, long players, long games) {
    }

    public record SubjectStat(Long categoryId, String name, Long quizId, String quizTitle, long players,
            long games, long converted, double conversionPercent) {
    }

    /**
     * Statistiques sur {@code days} jours. Joueurs gratuits : au moins un entrainement sur la
     * periode. Convertis : ont joue une partie solo payante apres leur premier entrainement.
     * Par sujet : convertis vers le quiz relie au sujet. Rappels : envoyes sur la periode,
     * joueurs et parties payantes qui ont suivi.
     */
    public record Stats(int days, long freePlayers, long freeGames, long converted, double conversionPercent,
            List<SubjectStat> subjects, List<DayStat> daily, long remindersSent, long convertedAfterReminder,
            double reminderConversionPercent, long paidGamesAfterReminder) {
    }

    // --- Reglages ----------------------------------------------------------------

    @Transactional(readOnly = true)
    public boolean enabled() {
        return configuredOn() && !subscriptionService.enabled();
    }

    /** Interrupteur du back-office, sans tenir compte du mode abonnement (qui met le freemium en veille). */
    private boolean configuredOn() {
        return Boolean.parseBoolean(settingsService.getString(SettingKeys.APP_FREEMIUM_ENABLED, "false"));
    }

    @Transactional(readOnly = true)
    public Config config() {
        long after = settingsService.getLong(SettingKeys.APP_FREEMIUM_REMINDER_AFTER, DEFAULT_REMINDER_AFTER);
        int reminderAfter = after < 1 || after > MAX_REMINDER_AFTER ? DEFAULT_REMINDER_AFTER : (int) after;
        long limit = settingsService.getLong(SettingKeys.APP_PRACTICE_DAILY_LIMIT, PracticeService.DEFAULT_DAILY_LIMIT);
        int dailyLimit = (int) Math.max(0, Math.min(PracticeService.MAX_DAILY_LIMIT, limit));
        long questions = settingsService.getLong(SettingKeys.APP_PRACTICE_QUESTIONS, PracticeService.DEFAULT_QUESTIONS);
        int perGame = (int) Math.max(PracticeService.MIN_QUESTIONS, Math.min(PracticeService.MAX_QUESTIONS, questions));
        return new Config(configuredOn(), reminderAfter, dailyLimit, perGame);
    }

    /** Chaque valeur changee est tracee par SettingsService. */
    @Transactional
    public Config setConfig(Long adminId, Config config) {
        if (config.reminderAfter() < 1 || config.reminderAfter() > MAX_REMINDER_AFTER) {
            throw new ApiException(ErrorCode.SETTING_INVALID,
                    "Le rappel doit partir apres 1 a " + MAX_REMINDER_AFTER + " entrainements.");
        }
        if (config.dailyLimit() < 1 || config.dailyLimit() > PracticeService.MAX_DAILY_LIMIT) {
            throw new ApiException(ErrorCode.SETTING_INVALID,
                    "Les entrainements par jour doivent etre entre 1 et " + PracticeService.MAX_DAILY_LIMIT + ".");
        }
        checkQuestions(config.questions(), "Les questions par entrainement");
        Config current = config();
        if (current.enabled() != config.enabled()) {
            settingsService.update(adminId, SettingKeys.APP_FREEMIUM_ENABLED, String.valueOf(config.enabled()));
        }
        if (current.reminderAfter() != config.reminderAfter()) {
            settingsService.update(adminId, SettingKeys.APP_FREEMIUM_REMINDER_AFTER,
                    String.valueOf(config.reminderAfter()));
        }
        if (current.dailyLimit() != config.dailyLimit()) {
            settingsService.update(adminId, SettingKeys.APP_PRACTICE_DAILY_LIMIT, String.valueOf(config.dailyLimit()));
        }
        if (current.questions() != config.questions()) {
            settingsService.update(adminId, SettingKeys.APP_PRACTICE_QUESTIONS, String.valueOf(config.questions()));
        }
        return config();
    }

    @Transactional(readOnly = true)
    public List<SubjectSetting> subjects() {
        return jdbc.query("SELECT c.id, c.name, c.active, c.practice_daily_limit, c.practice_questions, "
                + "(SELECT COUNT(*) FROM questions qu WHERE qu.category_id = c.id AND qu.status = 'PUBLISHED'), "
                + "c.practice_quiz_id, q.title, q.status FROM categories c "
                + "LEFT JOIN quizzes q ON q.id = c.practice_quiz_id "
                + "WHERE c.practice_enabled = TRUE ORDER BY c.name",
                (rs, row) -> {
                    Long quizId = rs.getObject(7, Long.class);
                    return new SubjectSetting(rs.getLong(1), rs.getString(2), rs.getBoolean(3),
                            rs.getObject(4, Integer.class), rs.getObject(5, Integer.class), rs.getLong(6),
                            quizId, rs.getString(8), rs.getString(9),
                            quizId != null && offerable(quizRepository.findById(quizId).orElse(null)));
                });
    }

    /** Quiz solo (hors test, ni termines ni annules) qu'on peut relier a un sujet. */
    @Transactional(readOnly = true)
    public List<QuizChoice> quizChoices() {
        return jdbc.query("SELECT id, title, status FROM quizzes WHERE game_mode = 'SOLO' AND is_test = FALSE "
                + "AND status NOT IN ('FINISHED', 'CANCELLED') ORDER BY title",
                (rs, row) -> new QuizChoice(rs.getLong(1), rs.getString(2), rs.getString(3)));
    }

    /**
     * Limite propre, questions par partie (null = valeur globale) et quiz relie (null =
     * aucun) d'un sujet d'entrainement.
     */
    @Transactional
    public SubjectSetting setSubject(Long adminId, Long categoryId, Integer dailyLimit, Integer questions,
            Long quizId) {
        Boolean practice = jdbc.query("SELECT practice_enabled FROM categories WHERE id = ?",
                (rs, row) -> rs.getBoolean(1), categoryId).stream().findFirst().orElse(null);
        if (practice == null) {
            throw ApiException.notFound("Sujet");
        }
        if (!practice) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Ce sujet n'est pas un sujet d'entrainement.");
        }
        if (dailyLimit != null && (dailyLimit < 1 || dailyLimit > PracticeService.MAX_DAILY_LIMIT)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR,
                    "La limite du sujet doit etre entre 1 et " + PracticeService.MAX_DAILY_LIMIT + ".");
        }
        if (questions != null) {
            checkQuestions(questions, "Les questions par entrainement du sujet");
        }
        if (quizId != null) {
            Quiz quiz = quizRepository.findById(quizId).orElseThrow(() -> ApiException.notFound("Quiz"));
            if (!quiz.isSolo() || quiz.isTest() || quiz.getStatus() == QuizStatus.FINISHED
                    || quiz.getStatus() == QuizStatus.CANCELLED) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR,
                        "Seul un quiz solo en cours ou en preparation (hors test) peut etre relie.");
            }
        }
        jdbc.update("UPDATE categories SET practice_daily_limit = ?, practice_questions = ?, practice_quiz_id = ? "
                + "WHERE id = ?", dailyLimit, questions, quizId, categoryId);
        auditService.record(adminId, "PRACTICE_SUBJECT_FREEMIUM_CHANGED", "Category", String.valueOf(categoryId),
                null, "limite=" + (dailyLimit == null ? "globale" : dailyLimit) + ", questions="
                        + (questions == null ? "globale" : questions) + ", quiz="
                        + (quizId == null ? "aucun" : quizId));
        return subjects().stream().filter(s -> s.categoryId().equals(categoryId)).findFirst().orElseThrow();
    }

    private static void checkQuestions(int questions, String label) {
        if (questions < PracticeService.MIN_QUESTIONS || questions > PracticeService.MAX_QUESTIONS) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, label + " doivent etre entre "
                    + PracticeService.MIN_QUESTIONS + " et " + PracticeService.MAX_QUESTIONS + ".");
        }
    }

    // --- Joueur ------------------------------------------------------------------

    /**
     * Quiz solo propose au joueur pour ce quiz relie, ou vide : freemium coupe, aucun quiz
     * relie, ou quiz que le joueur ne peut pas jouer maintenant.
     */
    @Transactional(readOnly = true)
    public Optional<Offer> offerFor(Long userId, Long quizId) {
        if (quizId == null || !enabled()) {
            return Optional.empty();
        }
        Quiz quiz = quizRepository.findById(quizId).orElse(null);
        if (!offerable(quiz) || !quizAccess.cooldownHiddenQuizIds(userId, quizId).isEmpty()) {
            return Optional.empty();
        }
        QuizResponse shown = quizService.view(quizId).forPlayers();
        QuizResponse view = fraudProfileService.adjustmentFor(userId).map(shown::adjustedFor).orElse(shown);
        return Optional.of(new Offer(view.id(), view.title(), view.bannerUrl(), view.ticketPriceCredits(),
                view.soloPrizeHtg(), view.cashbackPercent()));
    }

    /** Ouvert aux joueurs : solo, en cours, hors test, ni masque ni interrupteur solo coupe. */
    private boolean offerable(Quiz quiz) {
        return quiz != null && quiz.isSolo() && !quiz.isTest() && quiz.getStatus() == QuizStatus.RUNNING
                && !quizAccess.hiddenFromPlayers(quiz);
    }

    /**
     * Fin d'un entrainement : envoie le rappel unique si le joueur a fait assez
     * d'entrainements sans jamais jouer en solo. La ligne de freemium_reminders (cle =
     * joueur) garantit un seul envoi meme si deux parties finissent ensemble.
     */
    @Transactional
    public void afterPracticeFinished(Long userId, Long categoryId) {
        if (!enabled()) {
            return;
        }
        Integer already = jdbc.queryForObject("SELECT COUNT(*) FROM freemium_reminders WHERE user_id = ?",
                Integer.class, userId);
        if (already != null && already > 0) {
            return;
        }
        Integer practiced = jdbc.queryForObject("SELECT COUNT(*) FROM practice_sessions "
                + "WHERE user_id = ? AND finished_at IS NOT NULL", Integer.class, userId);
        if (practiced == null || practiced < config().reminderAfter()) {
            return;
        }
        Integer solo = jdbc.queryForObject("SELECT COUNT(*) FROM game_sessions WHERE user_id = ? "
                + "AND game_mode = ?", Integer.class, userId, GameMode.SOLO.name());
        if (solo != null && solo > 0) {
            return;
        }
        Long linked = jdbc.query("SELECT practice_quiz_id FROM categories WHERE id = ?",
                (rs, row) -> rs.getObject(1, Long.class), categoryId).stream().findFirst().orElse(null);
        Optional<Offer> offer = offerFor(userId, linked);
        int inserted = jdbc.update("INSERT IGNORE INTO freemium_reminders (user_id, category_id, quiz_id, sent_at) "
                + "VALUES (?, ?, ?, ?)", userId, categoryId, offer.map(Offer::quizId).orElse(null),
                Timestamp.from(Instant.now()));
        if (inserted == 0) {
            return;
        }
        notificationService.notifyUser(userId, NotificationMessages.freemiumReminder(practiced,
                offer.map(Offer::quizId).orElse(null), offer.map(Offer::title).orElse(null),
                offer.map(Offer::soloPrizeHtg).orElse(null)));
    }

    // --- Statistiques ------------------------------------------------------------

    private static final String PAID_SOLO = "gs.game_mode = 'SOLO' AND gs.is_test = FALSE "
            + "AND gs.entry_price_credits > 0";

    @Transactional(readOnly = true)
    public Stats stats(int days) {
        int span = Math.max(1, Math.min(MAX_STATS_DAYS, days));
        Timestamp since = Timestamp.from(Instant.now().minus(Duration.ofDays(span)));

        // Joueurs gratuits de la periode (hors comptes de test) et leur premier entrainement.
        String players = "SELECT ps.user_id, MIN(ps.started_at) AS first_at FROM practice_sessions ps "
                + "JOIN users u ON u.id = ps.user_id AND u.is_test = FALSE "
                + "WHERE ps.started_at >= ? GROUP BY ps.user_id";
        long freePlayers = count("SELECT COUNT(*) FROM (" + players + ") p", since);
        long freeGames = count("SELECT COUNT(*) FROM practice_sessions ps JOIN users u ON u.id = ps.user_id "
                + "AND u.is_test = FALSE WHERE ps.started_at >= ?", since);
        long converted = count("SELECT COUNT(*) FROM (" + players + ") p WHERE EXISTS (SELECT 1 FROM "
                + "game_sessions gs WHERE gs.user_id = p.user_id AND " + PAID_SOLO
                + " AND gs.started_at >= p.first_at)", since);

        List<SubjectStat> subjects = jdbc.query("SELECT c.id, c.name, c.practice_quiz_id, q.title, "
                + "COUNT(DISTINCT p.user_id), COALESCE(SUM(p.games), 0), "
                + "COUNT(DISTINCT CASE WHEN c.practice_quiz_id IS NOT NULL AND EXISTS (SELECT 1 FROM game_sessions gs "
                + "  WHERE gs.user_id = p.user_id AND gs.quiz_id = c.practice_quiz_id AND " + PAID_SOLO
                + "  AND gs.started_at >= p.first_at) THEN p.user_id END) "
                + "FROM categories c LEFT JOIN quizzes q ON q.id = c.practice_quiz_id "
                + "LEFT JOIN (SELECT ps.category_id, ps.user_id, MIN(ps.started_at) AS first_at, COUNT(*) AS games "
                + "  FROM practice_sessions ps JOIN users u ON u.id = ps.user_id AND u.is_test = FALSE "
                + "  WHERE ps.started_at >= ? GROUP BY ps.category_id, ps.user_id) p ON p.category_id = c.id "
                + "WHERE c.practice_enabled = TRUE OR p.user_id IS NOT NULL "
                + "GROUP BY c.id, c.name, c.practice_quiz_id, q.title ORDER BY COUNT(DISTINCT p.user_id) DESC, c.name",
                (rs, row) -> {
                    long subjectPlayers = rs.getLong(5);
                    long subjectConverted = rs.getLong(7);
                    return new SubjectStat(rs.getLong(1), rs.getString(2), rs.getObject(3, Long.class),
                            rs.getString(4), subjectPlayers, rs.getLong(6), subjectConverted,
                            percent(subjectConverted, subjectPlayers));
                }, since);

        List<DayStat> daily = jdbc.query("SELECT DATE(ps.started_at), COUNT(DISTINCT ps.user_id), COUNT(*) "
                + "FROM practice_sessions ps JOIN users u ON u.id = ps.user_id AND u.is_test = FALSE "
                + "WHERE ps.started_at >= ? GROUP BY DATE(ps.started_at) ORDER BY DATE(ps.started_at)",
                (rs, row) -> new DayStat(rs.getDate(1).toLocalDate(), rs.getLong(2), rs.getLong(3)), since);

        long reminders = count("SELECT COUNT(*) FROM freemium_reminders WHERE sent_at >= ?", since);
        long afterReminder = count("SELECT COUNT(*) FROM freemium_reminders r WHERE r.sent_at >= ? AND EXISTS "
                + "(SELECT 1 FROM game_sessions gs WHERE gs.user_id = r.user_id AND " + PAID_SOLO
                + " AND gs.started_at >= r.sent_at)", since);
        long paidGamesAfter = count("SELECT COUNT(*) FROM freemium_reminders r JOIN game_sessions gs "
                + "ON gs.user_id = r.user_id AND " + PAID_SOLO + " AND gs.started_at >= r.sent_at "
                + "WHERE r.sent_at >= ?", since);

        return new Stats(span, freePlayers, freeGames, converted, percent(converted, freePlayers), subjects, daily,
                reminders, afterReminder, percent(afterReminder, reminders), paidGamesAfter);
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    private static double percent(long part, long total) {
        return total == 0 ? 0 : Math.round(part * 1000.0 / total) / 10.0;
    }
}
