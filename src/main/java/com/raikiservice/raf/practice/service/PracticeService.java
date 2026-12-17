package com.raikiservice.raf.practice.service;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.common.settings.SettingKeys;
import com.raikiservice.raf.common.settings.SettingsService;
import com.raikiservice.raf.correction.service.CorrectionService;
import com.raikiservice.raf.question.domain.Category;
import com.raikiservice.raf.question.domain.Difficulty;
import com.raikiservice.raf.question.domain.Question;
import com.raikiservice.raf.question.domain.QuestionChoice;
import com.raikiservice.raf.question.domain.QuestionStatus;
import com.raikiservice.raf.question.domain.QuestionType;
import com.raikiservice.raf.question.repository.CategoryRepository;
import com.raikiservice.raf.question.repository.QuestionRepository;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Entrainement : parties courtes et gratuites, sans gain, pour apprendre a jouer.
 *
 * <ul>
 *   <li>Sujets reserves ({@link Category#isPracticeEnabled()}) : jamais proposes en solo ni
 *       en groupe. La bonne reponse et l'explication sont montrees juste apres chaque
 *       reponse, ce qui ne doit jamais toucher une partie payante.</li>
 *   <li>Questions par partie reglables ({@code app.practice.questions}, 5 par defaut, de
 *       {@link #MIN_QUESTIONS} a {@link #MAX_QUESTIONS}) ; un sujet peut avoir sa propre valeur
 *       ({@code categories.practice_questions}). Un sujet qui a moins de questions publiees
 *       donne une partie plus courte ; sous {@link #MIN_QUESTIONS}, il est masque. Des plus
 *       faciles aux plus difficiles, d'abord celles que le joueur n'a jamais vues.</li>
 *   <li>Pas de chrono impose par le serveur : rien a gagner, rien a proteger.</li>
 *   <li>Limite de parties par jour (heure d'Haiti), {@code app.practice.daily_limit}, pour
 *       que l'XP ne se cultive pas a l'infini. Une partie non terminee se reprend sans
 *       compter de nouveau. Les sujets sans limite propre partagent cette limite ; un sujet
 *       avec sa propre limite ({@code categories.practice_daily_limit}) se compte a part.</li>
 *   <li>Freemium (FreemiumService) : chaque sujet propose le quiz solo payant qui lui est
 *       relie, et un rappel unique part apres quelques entrainements.</li>
 * </ul>
 *
 * <p>Ni credit, ni gourde : seule l'XP de la progression (ProgressService) en profite.
 */
@Service
@RequiredArgsConstructor
public class PracticeService {

    public static final int DEFAULT_QUESTIONS = 5;
    public static final int MIN_QUESTIONS = 3;
    public static final int MAX_QUESTIONS = 30;
    public static final int DEFAULT_DAILY_LIMIT = 3;
    public static final int MAX_DAILY_LIMIT = 50;

    private static final ZoneId HAITI = ZoneId.of("America/Port-au-Prince");

    private final JdbcTemplate jdbc;
    private final CategoryRepository categoryRepository;
    private final QuestionRepository questionRepository;
    private final SettingsService settingsService;
    private final FreemiumService freemiumService;
    private final CorrectionService correctionService;
    private final Random random = new Random();

    /**
     * Un sujet propose. dailyLimit / remainingToday : limite qui s'applique a ce sujet (la
     * sienne, ou la limite globale partagee) et parties restantes aujourd'hui.
     * offer : quiz solo payant relie (freemium), null sans freemium ou sans quiz jouable.
     * questionsPerGame : questions d'une partie sur ce sujet (le reglage, ou moins si le sujet
     * n'en a pas assez).
     */
    public record Subject(Long id, String name, String imageUrl, long questionCount, long practicedCount,
            boolean ownLimit, int dailyLimit, int remainingToday, FreemiumService.Offer offer,
            int questionsPerGame) {
    }

    /**
     * Ecran Entrainement : sujets proposes et parties restantes aujourd'hui. dailyLimit,
     * playedToday et remainingToday portent sur la limite globale, partagee par les sujets
     * sans limite propre.
     */
    public record Overview(int dailyLimit, int playedToday, int remainingToday, Long ongoingSessionId,
            boolean freemiumEnabled, List<Subject> subjects) {
    }

    public record ChoiceView(Long id, String text, String imageUrl) {
    }

    /** Une question ; une fois repondue, la correction l'accompagne. */
    public record QuestionView(int position, Long id, String text, String imageUrl, QuestionType type,
            Difficulty difficulty, List<ChoiceView> choices, Long chosenChoiceId, Boolean correct,
            Long correctChoiceId, String explanation) {
    }

    /**
     * remainingToday et offer ne sont remplis qu'une fois la partie finie : entrainements
     * restants sur ce sujet aujourd'hui, et quiz solo payant relie (freemium) s'il y en a un.
     */
    public record SessionView(Long sessionId, Long categoryId, String categoryName, int total,
            int answered, int correct, boolean finished, List<QuestionView> questions,
            Integer remainingToday, FreemiumService.Offer offer) {
    }

    /** Correction d'une reponse, et la partie a jour. */
    public record AnswerResult(boolean correct, Long correctChoiceId, String explanation, SessionView session) {
    }

    public int dailyLimit() {
        long value = settingsService.getLong(SettingKeys.APP_PRACTICE_DAILY_LIMIT, DEFAULT_DAILY_LIMIT);
        return (int) Math.max(0, Math.min(MAX_DAILY_LIMIT, value));
    }

    /** Questions par partie, valeur globale (sujets sans valeur propre). */
    public int questions() {
        long value = settingsService.getLong(SettingKeys.APP_PRACTICE_QUESTIONS, DEFAULT_QUESTIONS);
        return clampQuestions(value);
    }

    private static int clampQuestions(long value) {
        return (int) Math.max(MIN_QUESTIONS, Math.min(MAX_QUESTIONS, value));
    }

    /** Questions par partie sur un sujet : sa valeur propre, sinon la valeur globale. */
    private int questionsFor(SubjectRules rule, int global) {
        return rule.ownQuestions() != null ? rule.ownQuestions() : global;
    }

    @Transactional(readOnly = true)
    public Overview overview(Long userId) {
        int limit = dailyLimit();
        int globalQuestions = questions();
        int today = startedToday(userId, null);
        boolean freemium = freemiumService.enabled();
        Map<Long, SubjectRules> rules = rules();
        List<Category> categories = categoryRepository.findByActiveTrueAndPracticeEnabledTrueOrderByNameAsc();
        List<Subject> subjects = new ArrayList<>();
        for (Category category : categories) {
            long published = questionRepository.findByCategoryIdAndStatus(category.getId(),
                    QuestionStatus.PUBLISHED, Pageable.ofSize(1)).getTotalElements();
            if (published < MIN_QUESTIONS) {
                continue;
            }
            Long practiced = jdbc.queryForObject("SELECT COUNT(*) FROM practice_sessions "
                    + "WHERE user_id = ? AND category_id = ? AND finished_at IS NOT NULL",
                    Long.class, userId, category.getId());
            SubjectRules rule = rules.getOrDefault(category.getId(), SubjectRules.NONE);
            int subjectLimit = rule.ownLimit() != null ? rule.ownLimit() : limit;
            int subjectToday = rule.ownLimit() != null ? startedToday(userId, category.getId()) : today;
            FreemiumService.Offer offer = freemium
                    ? freemiumService.offerFor(userId, rule.quizId()).orElse(null) : null;
            subjects.add(new Subject(category.getId(), category.getName(),
                    category.getMedia() == null ? null : category.getMedia().getUrl(), published,
                    practiced == null ? 0 : practiced, rule.ownLimit() != null, subjectLimit,
                    Math.max(0, subjectLimit - subjectToday), offer,
                    (int) Math.min(published, questionsFor(rule, globalQuestions))));
        }
        return new Overview(limit, today, Math.max(0, limit - today), ongoing(userId), freemium, subjects);
    }

    /**
     * Lance une partie sur ce sujet, ou reprend celle qui n'est pas finie (aucune partie de
     * plus decomptee). Une partie entamee sur un autre sujet est abandonnee : elle reste
     * decomptee.
     */
    @Transactional
    public SessionView start(Long userId, Long categoryId) {
        Category category = categoryRepository.findById(categoryId)
                .filter(Category::isActive)
                .filter(Category::isPracticeEnabled)
                .orElseThrow(() -> ApiException.notFound("Sujet"));

        Long ongoing = ongoing(userId);
        if (ongoing != null) {
            Long ongoingCategory = jdbc.queryForObject(
                    "SELECT category_id FROM practice_sessions WHERE id = ?", Long.class, ongoing);
            if (categoryId.equals(ongoingCategory)) {
                return view(userId, ongoing);
            }
            jdbc.update("UPDATE practice_sessions SET finished_at = ? WHERE id = ?",
                    Timestamp.from(Instant.now()), ongoing);
        }

        SubjectRules rule = rules().getOrDefault(category.getId(), SubjectRules.NONE);
        Integer own = rule.ownLimit();
        int limit = own != null ? own : dailyLimit();
        if (startedToday(userId, own != null ? category.getId() : null) >= limit) {
            throw new ApiException(ErrorCode.PRACTICE_DAILY_LIMIT, own != null
                    ? "Tu as fait tes " + limit + " entrainements du jour sur ce sujet. Reviens demain !"
                    : "Tu as fait tes " + limit + " entrainements du jour. Reviens demain !");
        }

        List<Long> picked = draw(userId, category.getId(), questionsFor(rule, questions()));
        if (picked.size() < MIN_QUESTIONS) {
            throw new ApiException(ErrorCode.GAME_NOT_PLAYABLE,
                    "Ce sujet n'a pas encore assez de questions pour s'entrainer.");
        }

        Instant now = Instant.now();
        KeyHolder keys = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(
                    "INSERT INTO practice_sessions (user_id, category_id, question_count, started_at) "
                            + "VALUES (?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, userId);
            ps.setLong(2, category.getId());
            ps.setInt(3, picked.size());
            ps.setTimestamp(4, Timestamp.from(now));
            return ps;
        }, keys);
        long sessionId = keys.getKey().longValue();

        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < picked.size(); i++) {
            rows.add(new Object[] {sessionId, i + 1, picked.get(i)});
        }
        jdbc.batchUpdate("INSERT INTO practice_questions (session_id, position, question_id) VALUES (?, ?, ?)",
                rows);
        return view(userId, sessionId);
    }

    @Transactional(readOnly = true)
    public SessionView get(Long userId, Long sessionId) {
        return view(userId, sessionId);
    }

    /**
     * Enregistre la reponse a une question (une seule fois) et renvoie la correction.
     * {@code choiceId} null : temps ecoule, la question compte comme fausse.
     */
    @Transactional
    public AnswerResult answer(Long userId, Long sessionId, Long questionId, Long choiceId) {
        requireOwned(userId, sessionId, true);
        Question question = questionRepository.findWithChoicesByIdIn(List.of(questionId)).stream()
                .findFirst().orElseThrow(() -> ApiException.notFound("Question"));
        Integer position = jdbc.query("SELECT position FROM practice_questions "
                        + "WHERE session_id = ? AND question_id = ? AND answered_at IS NULL",
                (rs, row) -> rs.getInt(1), sessionId, questionId).stream().findFirst().orElse(null);
        if (position == null) {
            throw new ApiException(ErrorCode.GAME_INVALID_ANSWER, "Question deja repondue ou hors de cette partie.");
        }
        if (choiceId != null && question.getChoices().stream().noneMatch(c -> c.getId().equals(choiceId))) {
            throw new ApiException(ErrorCode.GAME_INVALID_ANSWER, "Cette reponse n'appartient pas a la question.");
        }
        Long correctId = question.correctChoice().getId();
        boolean correct = correctId.equals(choiceId);
        jdbc.update("UPDATE practice_questions SET choice_id = ?, correct = ?, answered_at = ? "
                + "WHERE session_id = ? AND question_id = ?",
                choiceId, correct, Timestamp.from(Instant.now()), sessionId, questionId);
        jdbc.update("UPDATE practice_sessions SET answered_count = answered_count + 1, "
                + "correct_count = correct_count + ?, "
                + "finished_at = CASE WHEN answered_count >= question_count THEN ? ELSE finished_at END "
                + "WHERE id = ?", correct ? 1 : 0, Timestamp.from(Instant.now()), sessionId);
        SessionView view = view(userId, sessionId);
        if (view.finished()) {
            freemiumService.afterPracticeFinished(userId, view.categoryId());
        }
        // Correction montree selon les reglages du sujet (ecran Corrections) : ce qui est cache
        // ne sort pas du serveur.
        var shown = correctionService.practice(view.categoryId());
        return new AnswerResult(correct, shown.showAnswer() ? correctId : null,
                shown.showExplanation() ? question.getExplanation() : null, view);
    }

    // --- Interne ----------------------------------------------------------------

    /** Partie d'entrainement non finie du joueur, la plus recente. */
    private Long ongoing(Long userId) {
        return jdbc.query("SELECT id FROM practice_sessions WHERE user_id = ? AND finished_at IS NULL "
                + "ORDER BY started_at DESC, id DESC LIMIT 1", (rs, row) -> rs.getLong(1), userId)
                .stream().findFirst().orElse(null);
    }

    /**
     * Limite propre, questions par partie (null = valeur globale) et quiz solo relie de chaque
     * sujet d'entrainement.
     */
    private record SubjectRules(Integer ownLimit, Integer ownQuestions, Long quizId) {
        static final SubjectRules NONE = new SubjectRules(null, null, null);
    }

    private Map<Long, SubjectRules> rules() {
        Map<Long, SubjectRules> rules = new HashMap<>();
        jdbc.query("SELECT id, practice_daily_limit, practice_questions, practice_quiz_id FROM categories "
                + "WHERE practice_enabled = TRUE",
                rs -> {
                    Integer own = rs.getObject(2, Integer.class);
                    Integer ownQuestions = rs.getObject(3, Integer.class);
                    rules.put(rs.getLong(1), new SubjectRules(
                            own == null ? null : Math.max(0, Math.min(MAX_DAILY_LIMIT, own)),
                            ownQuestions == null ? null : clampQuestions(ownQuestions),
                            rs.getObject(4, Long.class)));
                });
        return rules;
    }

    /**
     * Parties lancees aujourd'hui, heure d'Haiti : sur ce sujet (limite propre), ou, si
     * categoryId est null, sur les sujets sans limite propre (limite globale partagee).
     */
    private int startedToday(Long userId, Long categoryId) {
        Instant since = LocalDate.now(HAITI).atStartOfDay(HAITI).toInstant();
        Integer count = categoryId != null
                ? jdbc.queryForObject("SELECT COUNT(*) FROM practice_sessions WHERE user_id = ? "
                        + "AND category_id = ? AND started_at >= ?", Integer.class, userId, categoryId,
                        Timestamp.from(since))
                : jdbc.queryForObject("SELECT COUNT(*) FROM practice_sessions ps JOIN categories c "
                        + "ON c.id = ps.category_id WHERE ps.user_id = ? AND c.practice_daily_limit IS NULL "
                        + "AND ps.started_at >= ?", Integer.class, userId, Timestamp.from(since));
        return count == null ? 0 : count;
    }

    /** Entrainements restants aujourd'hui sur ce sujet. */
    private int remainingToday(Long userId, Long categoryId, SubjectRules rule) {
        int limit = rule.ownLimit() != null ? rule.ownLimit() : dailyLimit();
        return Math.max(0, limit - startedToday(userId, rule.ownLimit() != null ? categoryId : null));
    }

    /**
     * {@code count} questions publiees du sujet (moins s'il n'en a pas assez) : jamais vues en entrainement d'abord,
     * puis les plus anciennement vues. Ordre de la partie : facile, moyen, difficile.
     */
    private List<Long> draw(Long userId, Long categoryId, int count) {
        List<Question> published = questionRepository
                .findByCategoryIdAndStatus(categoryId, QuestionStatus.PUBLISHED, Pageable.unpaged())
                .getContent();
        Map<Long, Instant> seen = new HashMap<>();
        jdbc.query("SELECT pq.question_id, MAX(ps.started_at) FROM practice_questions pq "
                + "JOIN practice_sessions ps ON ps.id = pq.session_id "
                + "WHERE ps.user_id = ? AND ps.category_id = ? GROUP BY pq.question_id",
                rs -> {
                    seen.put(rs.getLong(1), rs.getTimestamp(2).toInstant());
                }, userId, categoryId);

        List<Question> fresh = new ArrayList<>();
        List<Question> old = new ArrayList<>();
        for (Question question : published) {
            (seen.containsKey(question.getId()) ? old : fresh).add(question);
        }
        Collections.shuffle(fresh, random);
        old.sort(Comparator.comparing(q -> seen.get(q.getId())));

        List<Question> picked = new ArrayList<>(fresh.subList(0, Math.min(count, fresh.size())));
        for (int i = 0; picked.size() < count && i < old.size(); i++) {
            picked.add(old.get(i));
        }
        picked.sort(Comparator.comparing(q -> level(q.getDifficulty())));
        return picked.stream().map(Question::getId).toList();
    }

    private static int level(Difficulty difficulty) {
        return difficulty == null ? 1 : difficulty.ordinal();
    }

    private void requireOwned(Long userId, Long sessionId, boolean mustBeOpen) {
        List<Boolean> open = jdbc.query("SELECT finished_at IS NULL FROM practice_sessions "
                + "WHERE id = ? AND user_id = ?", (rs, row) -> rs.getBoolean(1), sessionId, userId);
        if (open.isEmpty()) {
            throw ApiException.notFound("Entrainement");
        }
        if (mustBeOpen && !open.get(0)) {
            throw new ApiException(ErrorCode.GAME_INVALID_ANSWER, "Cet entrainement est termine.");
        }
    }

    private record Row(int position, Long questionId, Long choiceId, Boolean correct, boolean answered) {
    }

    private SessionView view(Long userId, Long sessionId) {
        requireOwned(userId, sessionId, false);
        Map<String, Object> session = jdbc.queryForMap("SELECT ps.category_id, c.name, ps.question_count, "
                + "ps.answered_count, ps.correct_count, ps.finished_at FROM practice_sessions ps "
                + "JOIN categories c ON c.id = ps.category_id WHERE ps.id = ?", sessionId);
        List<Row> rows = jdbc.query("SELECT position, question_id, choice_id, correct, answered_at IS NOT NULL "
                + "FROM practice_questions WHERE session_id = ? ORDER BY position",
                (rs, row) -> new Row(rs.getInt(1), rs.getLong(2), rs.getObject(3, Long.class),
                        rs.getObject(4, Boolean.class), rs.getBoolean(5)), sessionId);
        Map<Long, Question> questions = questionRepository
                .findWithChoicesByIdIn(rows.stream().map(Row::questionId).toList()).stream()
                .collect(Collectors.toMap(Question::getId, Function.identity()));

        var shown = correctionService.practice(((Number) session.get("category_id")).longValue());
        List<QuestionView> views = new ArrayList<>();
        for (Row row : rows) {
            Question question = questions.get(row.questionId());
            List<QuestionChoice> choices = new ArrayList<>(question.getChoices());
            if (question.getType() != QuestionType.TRUE_FALSE) {
                Collections.shuffle(choices, new Random(sessionId * 1_000_003L + question.getId()));
            }
            views.add(new QuestionView(row.position(), question.getId(), question.getText(),
                    question.getMedia() == null ? null : question.getMedia().getUrl(), question.getType(),
                    question.getDifficulty(),
                    choices.stream().map(c -> new ChoiceView(c.getId(), c.getText(),
                            c.getMedia() == null ? null : c.getMedia().getUrl())).toList(),
                    row.choiceId(), row.answered() ? Boolean.TRUE.equals(row.correct()) : null,
                    row.answered() && shown.showAnswer() ? question.correctChoice().getId() : null,
                    row.answered() && shown.showExplanation() ? question.getExplanation() : null));
        }
        int total = ((Number) session.get("question_count")).intValue();
        int answered = ((Number) session.get("answered_count")).intValue();
        long categoryId = ((Number) session.get("category_id")).longValue();
        boolean finished = session.get("finished_at") != null;
        Integer remaining = null;
        FreemiumService.Offer offer = null;
        if (finished) {
            SubjectRules rule = rules().getOrDefault(categoryId, SubjectRules.NONE);
            remaining = remainingToday(userId, categoryId, rule);
            offer = freemiumService.offerFor(userId, rule.quizId()).orElse(null);
        }
        return new SessionView(sessionId, categoryId, (String) session.get("name"), total, answered,
                ((Number) session.get("correct_count")).intValue(), finished, views, remaining, offer);
    }
}
