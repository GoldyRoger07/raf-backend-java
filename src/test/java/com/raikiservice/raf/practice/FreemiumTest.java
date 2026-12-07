package com.raikiservice.raf.practice;

import com.raikiservice.raf.auth.domain.User;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.common.settings.SettingKeys;
import com.raikiservice.raf.common.settings.SettingsService;
import com.raikiservice.raf.game.service.GameService;
import com.raikiservice.raf.game.web.dto.AnswerQuestionDto;
import com.raikiservice.raf.game.web.dto.GameStartResponse;
import com.raikiservice.raf.practice.service.FreemiumService;
import com.raikiservice.raf.practice.service.FreemiumService.Config;
import com.raikiservice.raf.practice.service.FreemiumService.Stats;
import com.raikiservice.raf.practice.service.PracticeService;
import com.raikiservice.raf.practice.service.PracticeService.Overview;
import com.raikiservice.raf.practice.service.PracticeService.SessionView;
import com.raikiservice.raf.practice.service.PracticeService.Subject;
import com.raikiservice.raf.question.service.CategoryService;
import com.raikiservice.raf.support.IntegrationTest;
import com.raikiservice.raf.support.TestData;
import com.raikiservice.raf.wallet.domain.BalanceType;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/** Freemium : limites par sujet, quiz solo propose, rappel unique, statistiques. */
class FreemiumTest extends IntegrationTest {

    @Autowired private PracticeService practice;
    @Autowired private FreemiumService freemium;
    @Autowired private CategoryService categoryService;
    @Autowired private SettingsService settingsService;
    @Autowired private GameService gameService;
    @Autowired private JdbcTemplate jdbc;

    @AfterEach
    void reset() {
        settingsService.update(null, SettingKeys.APP_FREEMIUM_ENABLED, "false");
        settingsService.update(null, SettingKeys.APP_FREEMIUM_REMINDER_AFTER,
                String.valueOf(FreemiumService.DEFAULT_REMINDER_AFTER));
        settingsService.update(null, SettingKeys.APP_PRACTICE_DAILY_LIMIT,
                String.valueOf(PracticeService.DEFAULT_DAILY_LIMIT));
        // Les sujets des autres tests ne doivent pas garder de limite propre.
        settingsService.update(null, SettingKeys.APP_PRACTICE_QUESTIONS,
                String.valueOf(PracticeService.DEFAULT_QUESTIONS));
        jdbc.update("UPDATE categories SET practice_daily_limit = NULL, practice_questions = NULL, "
                + "practice_quiz_id = NULL");
    }

    private Long practiceSubject() {
        Long categoryId = data.categoryWithQuestions(4, 4, 4);
        categoryService.configureModes(null, categoryId, null, null, true);
        return categoryId;
    }

    private SessionView playPractice(User player, Long categoryId) {
        SessionView session = practice.start(player.getId(), categoryId);
        for (PracticeService.QuestionView question : session.questions()) {
            session = practice.answer(player.getId(), session.sessionId(), question.id(),
                    data.correctChoice(question.id())).session();
        }
        return session;
    }

    private Subject subject(Overview overview, Long categoryId) {
        return overview.subjects().stream().filter(s -> s.id().equals(categoryId)).findFirst().orElseThrow();
    }

    private void playPaidSolo(User player, Long quizId) {
        data.credit(player.getId(), BalanceType.CREDIT, TestData.SOLO_ENTRY);
        GameStartResponse game = gameService.start(player.getId(), quizId, "127.0.0.1", "junit", null);
        GameStartResponse.CurrentQuestion current = game.current();
        while (current != null) {
            Long id = current.question().id();
            current = gameService.answer(player.getId(), game.sessionId(),
                    new AnswerQuestionDto(id, data.wrongChoice(id))).next();
        }
    }

    @Test
    void aSubjectWithItsOwnLimitIsCountedApart() {
        freemium.setConfig(null, new Config(false, 5, 2, PracticeService.DEFAULT_QUESTIONS));
        User player = data.player();
        Long own = practiceSubject();
        Long shared = practiceSubject();
        freemium.setSubject(null, own, 1, null, null);

        playPractice(player, own);
        assertApiError(ErrorCode.PRACTICE_DAILY_LIMIT, () -> practice.start(player.getId(), own));

        Overview overview = practice.overview(player.getId());
        assertThat(subject(overview, own).remainingToday()).isZero();
        assertThat(subject(overview, own).ownLimit()).isTrue();
        // Le sujet sans limite propre garde toute la limite globale.
        assertThat(subject(overview, shared).remainingToday()).isEqualTo(2);
        assertThat(overview.remainingToday()).isEqualTo(2);
    }

    @Test
    void theLinkedSoloQuizIsOfferedOnlyWhenFreemiumIsOn() {
        User player = data.player();
        Long subjectId = practiceSubject();
        Long quizId = data.soloQuiz(data.categoryWithQuestions(60), 5);
        freemium.setSubject(null, subjectId, null, null, quizId);

        assertThat(subject(practice.overview(player.getId()), subjectId).offer()).isNull();

        freemium.setConfig(null, new Config(true, 5, 1, PracticeService.DEFAULT_QUESTIONS));
        Overview overview = practice.overview(player.getId());
        assertThat(overview.freemiumEnabled()).isTrue();
        assertThat(subject(overview, subjectId).offer().quizId()).isEqualTo(quizId);
        assertThat(subject(overview, subjectId).offer().soloPrizeHtg()).isEqualTo(TestData.SOLO_PRIZE);

        // Fin de la derniere partie du jour : plus rien a jouer, le quiz solo est propose.
        SessionView done = playPractice(player, subjectId);
        assertThat(done.remainingToday()).isZero();
        assertThat(done.offer().quizId()).isEqualTo(quizId);
    }

    @Test
    void theQuestionCountIsSetGloballyOrPerSubject() {
        freemium.setConfig(null, new Config(false, 5, 10, 8));
        User player = data.player();
        Long global = practiceSubject();
        Long own = practiceSubject();
        Long small = data.categoryWithQuestions(2, 2, 0);
        categoryService.configureModes(null, small, null, null, true);
        Long tooSmall = data.categoryWithQuestions(1, 1, 0);
        categoryService.configureModes(null, tooSmall, null, null, true);
        freemium.setSubject(null, own, null, 3, null);

        Overview overview = practice.overview(player.getId());
        assertThat(subject(overview, global).questionsPerGame()).isEqualTo(8);
        assertThat(subject(overview, own).questionsPerGame()).isEqualTo(3);
        // Pas assez de questions : partie plus courte ; sous 3, le sujet est masque.
        assertThat(subject(overview, small).questionsPerGame()).isEqualTo(4);
        assertThat(overview.subjects()).noneMatch(s -> s.id().equals(tooSmall));

        assertThat(playPractice(player, global).total()).isEqualTo(8);
        assertThat(playPractice(player, own).total()).isEqualTo(3);
        assertThat(playPractice(player, small).total()).isEqualTo(4);
        assertApiError(ErrorCode.GAME_NOT_PLAYABLE, () -> practice.start(player.getId(), tooSmall));

        // Une partie deja lancee garde son nombre de questions.
        SessionView started = practice.start(player.getId(), global);
        freemium.setConfig(null, new Config(false, 5, 10, 5));
        assertThat(practice.start(player.getId(), global).total()).isEqualTo(8);
        assertThat(started.total()).isEqualTo(8);

        assertApiError(ErrorCode.VALIDATION_ERROR,
                () -> freemium.setConfig(null, new Config(false, 5, 10, PracticeService.MAX_QUESTIONS + 1)));
        assertApiError(ErrorCode.VALIDATION_ERROR, () -> freemium.setSubject(null, own, null, 2, null));
        assertThat(freemium.subjects()).filteredOn(s -> s.categoryId().equals(own))
                .singleElement().satisfies(s -> {
                    assertThat(s.questions()).isEqualTo(3);
                    assertThat(s.publishedQuestions()).isEqualTo(12);
                });
    }

    @Test
    void onlyASoloQuizCanBeLinked() {
        Long subjectId = practiceSubject();
        Long groupQuiz = data.publishedQuiz(data.categoryWithQuestions(60), 5, 0, 1, null, null);
        assertApiError(ErrorCode.VALIDATION_ERROR, () -> freemium.setSubject(null, subjectId, null, null, groupQuiz));
        Long notPractice = data.categoryWithQuestions(5);
        assertApiError(ErrorCode.VALIDATION_ERROR, () -> freemium.setSubject(null, notPractice, 2, null, null));
    }

    @Test
    void theReminderIsSentOnceAfterNPracticesWithoutSolo() throws InterruptedException {
        freemium.setConfig(null, new Config(true, 2, 10, PracticeService.DEFAULT_QUESTIONS));
        User player = data.player();
        Long subjectId = practiceSubject();
        Long quizId = data.soloQuiz(data.categoryWithQuestions(60), 5);
        freemium.setSubject(null, subjectId, null, null, quizId);

        playPractice(player, subjectId);
        assertThat(reminders(player)).isZero();
        playPractice(player, subjectId);
        assertThat(reminders(player)).isEqualTo(1);
        playPractice(player, subjectId);
        assertThat(reminders(player)).isEqualTo(1);

        eventually(() -> assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE user_id = ? "
                + "AND type = 'FREEMIUM_REMINDER'", Integer.class, player.getId())).isEqualTo(1));
        eventually(() -> assertThat(mails.to(player.getEmail())).anyMatch(m -> m.html().contains("solo")));
    }

    @Test
    void noReminderForAPlayerWhoAlreadyPlayedSolo() {
        freemium.setConfig(null, new Config(true, 1, 10, PracticeService.DEFAULT_QUESTIONS));
        User player = data.player();
        playPaidSolo(player, data.soloQuiz(data.categoryWithQuestions(60), 5));
        playPractice(player, practiceSubject());
        assertThat(reminders(player)).isZero();
    }

    @Test
    void statsCountConversionsPerSubjectAndAfterTheReminder() {
        freemium.setConfig(null, new Config(true, 1, 10, PracticeService.DEFAULT_QUESTIONS));
        Long subjectId = practiceSubject();
        Long quizId = data.soloQuiz(data.categoryWithQuestions(60), 5);
        freemium.setSubject(null, subjectId, null, null, quizId);
        Stats before = freemium.stats(1);

        User converted = data.player();
        playPractice(converted, subjectId);
        playPaidSolo(converted, quizId);
        User stayedFree = data.player();
        playPractice(stayedFree, subjectId);

        Stats after = freemium.stats(1);
        assertThat(after.freePlayers() - before.freePlayers()).isEqualTo(2);
        assertThat(after.converted() - before.converted()).isEqualTo(1);
        assertThat(after.remindersSent() - before.remindersSent()).isEqualTo(2);
        assertThat(after.convertedAfterReminder() - before.convertedAfterReminder()).isEqualTo(1);
        var subject = after.subjects().stream().filter(s -> s.categoryId().equals(subjectId)).findFirst().orElseThrow();
        assertThat(subject.players()).isEqualTo(2);
        assertThat(subject.converted()).isEqualTo(1);
        assertThat(subject.conversionPercent()).isEqualTo(50.0);
        assertThat(subject.quizId()).isEqualTo(quizId);
    }

    private int reminders(User player) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM freemium_reminders WHERE user_id = ?", Integer.class,
                player.getId());
    }
}
