package com.raikiservice.raf.correction.service;

import java.util.List;
import java.util.Objects;

import com.raikiservice.raf.common.audit.AuditService;
import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.common.settings.SettingKeys;
import com.raikiservice.raf.common.settings.SettingsService;
import com.raikiservice.raf.fraud.service.AntiFraudService;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ce que le joueur voit de la correction, reglable au back-office (ecran Corrections).
 *
 * <ul>
 *   <li>Entrainement : bonne reponse et explication apres chaque question, deux
 *       interrupteurs globaux (actifs par defaut) ; un sujet peut avoir ses valeurs
 *       ({@code categories.practice_show_answer / practice_show_explanation}, NULL = globale).
 *       Le serveur n'envoie pas ce qui est cache.</li>
 *   <li>Solo : « juste / faux » apres chaque question, jamais la bonne reponse. Interrupteur
 *       global (coupe par defaut) et valeur par quiz ({@code quizzes.answer_feedback}). Jamais
 *       pour une partie visee par l'anti-fraude (case du quiz, liste ou « pour tous ») : le
 *       sans-faute casse a la fin se verrait. Seulement en question par question (SEQUENTIAL).</li>
 *   <li>Groupe : inchange (corrige « juste / faux » a la cloture du quiz).</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class CorrectionService {

    /** Pause entre la reponse et la question suivante, le temps de voir « juste / faux ». */
    public static final long FEEDBACK_PAUSE_MS = 1_200;

    private final JdbcTemplate jdbc;
    private final SettingsService settingsService;
    private final AntiFraudService antiFraudService;
    private final AuditService auditService;

    public record Config(boolean practiceShowAnswer, boolean practiceShowExplanation, boolean soloAnswerFeedback) {
    }

    /** Ce que voit le joueur sur un sujet d'entrainement. */
    public record PracticeRules(boolean showAnswer, boolean showExplanation) {
    }

    /** Back-office : un sujet d'entrainement et ses valeurs propres (null = globale). */
    public record SubjectSetting(Long categoryId, String name, boolean active, Boolean showAnswer,
            Boolean showExplanation) {
    }

    /**
     * Back-office : un quiz solo, sa valeur propre (null = globale), et pourquoi le joueur ne
     * verrait rien (anti-fraude du quiz, soumission groupee).
     */
    public record QuizSetting(Long quizId, String title, String status, String playMode, boolean antiFraud,
            Boolean answerFeedback) {
    }

    /** Ecran complet ; antiFraudAllPlayers : l'anti-fraude « pour tous » coupe le juste / faux partout. */
    public record Overview(Config config, boolean antiFraudAllPlayers, long feedbackPauseMs,
            List<SubjectSetting> subjects, List<QuizSetting> quizzes) {
    }

    // --- Reglages ----------------------------------------------------------------

    @Transactional(readOnly = true)
    public Config config() {
        return new Config(flag(SettingKeys.APP_PRACTICE_SHOW_ANSWER, true),
                flag(SettingKeys.APP_PRACTICE_SHOW_EXPLANATION, true),
                flag(SettingKeys.APP_SOLO_ANSWER_FEEDBACK, false));
    }

    @Transactional(readOnly = true)
    public Overview overview() {
        return new Overview(config(), antiFraudService.allPlayers(), FEEDBACK_PAUSE_MS, subjects(), quizzes());
    }

    /** Chaque valeur changee est tracee par SettingsService. */
    @Transactional
    public Config update(Long adminId, Config config) {
        Config current = config();
        if (current.practiceShowAnswer() != config.practiceShowAnswer()) {
            settingsService.update(adminId, SettingKeys.APP_PRACTICE_SHOW_ANSWER,
                    String.valueOf(config.practiceShowAnswer()));
        }
        if (current.practiceShowExplanation() != config.practiceShowExplanation()) {
            settingsService.update(adminId, SettingKeys.APP_PRACTICE_SHOW_EXPLANATION,
                    String.valueOf(config.practiceShowExplanation()));
        }
        if (current.soloAnswerFeedback() != config.soloAnswerFeedback()) {
            settingsService.update(adminId, SettingKeys.APP_SOLO_ANSWER_FEEDBACK,
                    String.valueOf(config.soloAnswerFeedback()));
        }
        return config();
    }

    @Transactional(readOnly = true)
    public List<SubjectSetting> subjects() {
        return jdbc.query("SELECT id, name, active, practice_show_answer, practice_show_explanation "
                + "FROM categories WHERE practice_enabled = TRUE ORDER BY name",
                (rs, row) -> new SubjectSetting(rs.getLong(1), rs.getString(2), rs.getBoolean(3),
                        rs.getObject(4, Boolean.class), rs.getObject(5, Boolean.class)));
    }

    /** Quiz solo hors test, ni termines ni annules. */
    @Transactional(readOnly = true)
    public List<QuizSetting> quizzes() {
        return jdbc.query("SELECT id, title, status, play_mode, anti_fraud, answer_feedback FROM quizzes "
                + "WHERE game_mode = 'SOLO' AND is_test = FALSE AND status NOT IN ('FINISHED', 'CANCELLED') "
                + "ORDER BY title",
                (rs, row) -> new QuizSetting(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getBoolean(5), rs.getObject(6, Boolean.class)));
    }

    /** Valeurs propres d'un sujet d'entrainement (null = valeur globale). */
    @Transactional
    public SubjectSetting setSubject(Long adminId, Long categoryId, Boolean showAnswer, Boolean showExplanation) {
        Boolean practice = jdbc.query("SELECT practice_enabled FROM categories WHERE id = ?",
                (rs, row) -> rs.getBoolean(1), categoryId).stream().findFirst().orElse(null);
        if (practice == null) {
            throw ApiException.notFound("Sujet");
        }
        if (!practice) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Ce sujet n'est pas un sujet d'entrainement.");
        }
        jdbc.update("UPDATE categories SET practice_show_answer = ?, practice_show_explanation = ? WHERE id = ?",
                showAnswer, showExplanation, categoryId);
        auditService.record(adminId, "PRACTICE_SUBJECT_CORRECTION_CHANGED", "Category", String.valueOf(categoryId),
                null, "bonne reponse=" + label(showAnswer) + ", explication=" + label(showExplanation));
        return subjects().stream().filter(s -> s.categoryId().equals(categoryId)).findFirst().orElseThrow();
    }

    /** Valeur propre d'un quiz solo (null = valeur globale). Les parties deja lancees la gardent. */
    @Transactional
    public QuizSetting setQuiz(Long adminId, Long quizId, Boolean answerFeedback) {
        String mode = jdbc.query("SELECT game_mode FROM quizzes WHERE id = ?", (rs, row) -> rs.getString(1), quizId)
                .stream().findFirst().orElse(null);
        if (mode == null) {
            throw ApiException.notFound("Quiz");
        }
        if (!"SOLO".equals(mode)) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Seul un quiz solo montre juste / faux en cours de partie.");
        }
        jdbc.update("UPDATE quizzes SET answer_feedback = ? WHERE id = ?", answerFeedback, quizId);
        auditService.record(adminId, "QUIZ_ANSWER_FEEDBACK_CHANGED", "Quiz", String.valueOf(quizId), null,
                "juste/faux=" + label(answerFeedback));
        return jdbc.query("SELECT id, title, status, play_mode, anti_fraud, answer_feedback FROM quizzes WHERE id = ?",
                (rs, row) -> new QuizSetting(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getBoolean(5), rs.getObject(6, Boolean.class)), quizId).get(0);
    }

    // --- En jeu ------------------------------------------------------------------

    /** Ce que voit le joueur apres chaque question sur ce sujet d'entrainement. */
    @Transactional(readOnly = true)
    public PracticeRules practice(Long categoryId) {
        Config config = config();
        List<PracticeRules> own = jdbc.query("SELECT practice_show_answer, practice_show_explanation "
                + "FROM categories WHERE id = ?",
                (rs, row) -> new PracticeRules(
                        Objects.requireNonNullElse(rs.getObject(1, Boolean.class), config.practiceShowAnswer()),
                        Objects.requireNonNullElse(rs.getObject(2, Boolean.class), config.practiceShowExplanation())),
                categoryId);
        return own.isEmpty() ? new PracticeRules(config.practiceShowAnswer(), config.practiceShowExplanation())
                : own.get(0);
    }

    /**
     * Juste / faux apres chaque question pour ce quiz solo, avant l'anti-fraude : l'appelant
     * l'ecarte pour une partie visee.
     */
    @Transactional(readOnly = true)
    public boolean soloFeedback(Long quizId) {
        List<Boolean> rows = jdbc.query("SELECT answer_feedback FROM quizzes WHERE id = ?",
                (rs, row) -> rs.getObject(1, Boolean.class), quizId);
        Boolean own = rows.isEmpty() ? null : rows.get(0);
        return own != null ? own : config().soloAnswerFeedback();
    }

    private boolean flag(String key, boolean defaultValue) {
        return Boolean.parseBoolean(settingsService.getString(key, String.valueOf(defaultValue)));
    }

    private static String label(Boolean value) {
        return value == null ? "globale" : value ? "oui" : "non";
    }
}
