package com.raikiservice.raf.correction;

import java.time.Duration;
import java.time.Instant;

import com.raikiservice.raf.auth.domain.User;
import com.raikiservice.raf.correction.service.CorrectionService;
import com.raikiservice.raf.correction.service.CorrectionService.Config;
import com.raikiservice.raf.fraud.service.AntiFraudService;
import com.raikiservice.raf.game.service.GameService;
import com.raikiservice.raf.game.web.dto.AnswerQuestionDto;
import com.raikiservice.raf.game.web.dto.GameStartResponse;
import com.raikiservice.raf.game.web.dto.GameTurnResponse;
import com.raikiservice.raf.practice.service.PracticeService;
import com.raikiservice.raf.practice.service.PracticeService.AnswerResult;
import com.raikiservice.raf.practice.service.PracticeService.SessionView;
import com.raikiservice.raf.question.service.CategoryService;
import com.raikiservice.raf.quiz.service.QuizService;
import com.raikiservice.raf.support.IntegrationTest;
import com.raikiservice.raf.support.TestData;
import com.raikiservice.raf.wallet.domain.BalanceType;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** Corrections montrees au joueur : entrainement (bonne reponse, explication) et solo (juste / faux). */
class CorrectionTest extends IntegrationTest {

    private static final String IP = "127.0.0.1";
    private static final String UA = "junit";

    @Autowired private CorrectionService corrections;
    @Autowired private PracticeService practice;
    @Autowired private CategoryService categoryService;
    @Autowired private GameService gameService;
    @Autowired private AntiFraudService antiFraud;
    @Autowired private QuizService quizService;
    @Autowired private JdbcTemplate jdbc;

    @AfterEach
    void reset() {
        corrections.update(null, new Config(true, true, false));
    }

    private Long practiceSubject() {
        Long categoryId = data.categoryWithQuestions(4, 4, 4);
        categoryService.configureModes(null, categoryId, null, null, true);
        jdbc.update("UPDATE questions SET explanation = 'Parce que.' WHERE category_id = ?", categoryId);
        return categoryId;
    }

    private AnswerResult answerFirst(User player, Long categoryId, boolean right) {
        SessionView session = practice.start(player.getId(), categoryId);
        Long questionId = session.questions().get(0).id();
        Long choice = right ? data.correctChoice(questionId) : data.wrongChoice(questionId);
        return practice.answer(player.getId(), session.sessionId(), questionId, choice);
    }

    @Test
    void practiceShowsEverythingByDefault() {
        AnswerResult result = answerFirst(data.player(), practiceSubject(), false);
        assertThat(result.correct()).isFalse();
        assertThat(result.correctChoiceId()).isNotNull();
        assertThat(result.explanation()).isEqualTo("Parce que.");
    }

    @Test
    void practiceHidesWhatIsSwitchedOffGloballyAndPerSubject() {
        Long categoryId = practiceSubject();
        corrections.update(null, new Config(false, true, false));
        AnswerResult result = answerFirst(data.player(), categoryId, false);
        assertThat(result.correct()).isFalse();
        assertThat(result.correctChoiceId()).isNull();
        assertThat(result.explanation()).isEqualTo("Parce que.");
        // La partie relue ne la devoile pas non plus.
        assertThat(result.session().questions().get(0).correctChoiceId()).isNull();
        assertThat(result.session().questions().get(0).correct()).isFalse();

        // Le sujet a ses propres valeurs : bonne reponse montree, explication cachee.
        corrections.setSubject(null, categoryId, true, false);
        AnswerResult own = answerFirst(data.player(), categoryId, true);
        assertThat(own.correctChoiceId()).isNotNull();
        assertThat(own.explanation()).isNull();
        assertThat(corrections.subjects()).filteredOn(s -> s.categoryId().equals(categoryId))
                .singleElement().satisfies(s -> {
                    assertThat(s.showAnswer()).isTrue();
                    assertThat(s.showExplanation()).isFalse();
                });
    }

    private User fundedPlayer() {
        User player = data.player();
        data.credit(player.getId(), BalanceType.CREDIT, TestData.SOLO_ENTRY);
        return player;
    }

    @Test
    void soloSaysRightOrWrongOnlyWhenSwitchedOn() {
        Long quizId = data.soloQuiz(data.categoryWithQuestions(60), 5);

        // Coupe par defaut : rien.
        User player = fundedPlayer();
        GameStartResponse game = gameService.start(player.getId(), quizId, IP, UA, null);
        Long questionId = game.current().question().id();
        GameTurnResponse turn = gameService.answer(player.getId(), game.sessionId(),
                new AnswerQuestionDto(questionId, data.wrongChoice(questionId)));
        assertThat(turn.correct()).isNull();

        corrections.update(null, new Config(true, true, true));
        User other = fundedPlayer();
        game = gameService.start(other.getId(), quizId, IP, UA, null);
        questionId = game.current().question().id();
        Instant before = Instant.now();
        turn = gameService.answer(other.getId(), game.sessionId(),
                new AnswerQuestionDto(questionId, data.wrongChoice(questionId)));
        assertThat(turn.correct()).isFalse();
        // La question suivante part apres la pause : son chrono reste entier.
        long full = turn.next().endsAt().toEpochMilli() - before.toEpochMilli();
        assertThat(full).isGreaterThanOrEqualTo(Duration.ofSeconds(TestData.QUESTION_SECONDS).toMillis()
                + CorrectionService.FEEDBACK_PAUSE_MS - 500);

        questionId = turn.next().question().id();
        turn = gameService.answer(other.getId(), game.sessionId(),
                new AnswerQuestionDto(questionId, data.correctChoice(questionId)));
        assertThat(turn.correct()).isTrue();

        // Le quiz peut le couper pour lui seul.
        corrections.setQuiz(null, quizId, false);
        User third = fundedPlayer();
        game = gameService.start(third.getId(), quizId, IP, UA, null);
        questionId = game.current().question().id();
        assertThat(gameService.answer(third.getId(), game.sessionId(),
                new AnswerQuestionDto(questionId, data.correctChoice(questionId))).correct()).isNull();
    }

    @Test
    void neverForAGameTargetedByTheAntiFraud() {
        Long quizId = data.soloQuiz(data.categoryWithQuestions(60), 5);
        corrections.setQuiz(null, quizId, true);

        User listed = fundedPlayer();
        antiFraud.addTarget(null, listed.getId(), "Suspect");
        GameStartResponse game = gameService.start(listed.getId(), quizId, IP, UA, null);
        Long questionId = game.current().question().id();
        assertThat(gameService.answer(listed.getId(), game.sessionId(),
                new AnswerQuestionDto(questionId, data.correctChoice(questionId))).correct()).isNull();

        quizService.setAntiFraud(null, quizId, true);
        User other = fundedPlayer();
        game = gameService.start(other.getId(), quizId, IP, UA, null);
        questionId = game.current().question().id();
        assertThat(gameService.answer(other.getId(), game.sessionId(),
                new AnswerQuestionDto(questionId, data.correctChoice(questionId))).correct()).isNull();
    }
}
