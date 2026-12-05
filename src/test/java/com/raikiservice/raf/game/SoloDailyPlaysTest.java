package com.raikiservice.raf.game;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.raikiservice.raf.auth.domain.User;
import com.raikiservice.raf.auth.service.DeviceLinkService;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.common.settings.PlayerAppService;
import com.raikiservice.raf.common.settings.PlayerAppService.PlayerAppConfig;
import com.raikiservice.raf.fraud.service.FraudProfileService;
import com.raikiservice.raf.fraud.service.FraudProfileService.ProfileRequest;
import com.raikiservice.raf.fraud.service.SoloAdjustment;
import com.raikiservice.raf.game.repository.GameSessionQuestionRepository;
import com.raikiservice.raf.game.service.GameService;
import com.raikiservice.raf.game.service.GameService.SubjectPlays;
import com.raikiservice.raf.game.web.dto.AnswerQuestionDto;
import com.raikiservice.raf.game.web.dto.GameResultResponse;
import com.raikiservice.raf.game.web.dto.GameStartResponse;
import com.raikiservice.raf.game.web.dto.GameTurnResponse;
import com.raikiservice.raf.quiz.service.QuizService;
import com.raikiservice.raf.support.IntegrationTest;
import com.raikiservice.raf.support.TestData;
import com.raikiservice.raf.wallet.domain.BalanceType;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Nombre de parties solo par sujet et par jour : valeur globale, limite propre au quiz,
 * illimite, partage entre comptes lies et appareil, plafond des profils fraudeurs.
 */
class SoloDailyPlaysTest extends IntegrationTest {

    private static final String IP = "127.0.0.1";
    private static final String UA = "junit";

    @Autowired private GameService gameService;
    @Autowired private QuizService quizService;
    @Autowired private PlayerAppService playerAppService;
    @Autowired private DeviceLinkService deviceLinkService;
    @Autowired private FraudProfileService fraud;
    @Autowired private GameSessionQuestionRepository sessionQuestions;

    @Test
    void aQuizLimitAllowsThatManyGamesPerSubjectAndDay() {
        Long subject = data.categoryWithQuestions(30);
        Long quizId = data.soloQuiz(subject, 3);
        Long sameSubject = data.soloQuiz(subject, 3);
        quizService.setSoloDailyPlays(null, quizId, 2);
        User player = funded(3);

        assertThat(quizService.view(quizId).soloDailyPlays()).isEqualTo(2);
        assertThat(quizService.view(quizId).soloDailyPlaysSetting()).isEqualTo(2);
        assertThat(quizService.view(quizId).forPlayers().soloDailyPlaysSetting()).isNull();

        play(player, gameService.start(player.getId(), quizId, IP, UA), 1);
        play(player, gameService.start(player.getId(), quizId, IP, UA), 1);

        assertApiError(ErrorCode.SOLO_ALREADY_PLAYED_TODAY,
                () -> gameService.start(player.getId(), quizId, IP, UA));
        // L'autre quiz du sujet garde la limite globale (1) : deja depassee.
        assertApiError(ErrorCode.SOLO_ALREADY_PLAYED_TODAY,
                () -> gameService.start(player.getId(), sameSubject, IP, UA));
        // Deux parties payees, la troisieme refusee avant le debit.
        assertThat(data.balance(player.getId(), BalanceType.CREDIT)).isEqualTo(TestData.SOLO_ENTRY);
        assertThat(gameService.soloPlaysToday(player.getId(), null)).containsExactly(new SubjectPlays(subject, 2));
    }

    @Test
    void anUnlimitedQuizNeverRefusesButResumesTheGameInProgress() {
        Long subject = data.categoryWithQuestions(30);
        Long quizId = data.soloQuiz(subject, 3);
        quizService.setSoloDailyPlays(null, quizId, 0);
        User player = funded(4);

        for (int i = 0; i < 3; i++) {
            play(player, gameService.start(player.getId(), quizId, IP, UA), 1);
        }
        GameStartResponse fourth = gameService.start(player.getId(), quizId, IP, UA);
        GameStartResponse again = gameService.start(player.getId(), quizId, IP, UA);

        assertThat(again.resumed()).isTrue();
        assertThat(again.sessionId()).isEqualTo(fourth.sessionId());
        assertThat(data.balance(player.getId(), BalanceType.CREDIT)).isZero();
        assertThat(quizService.view(quizId).soloDailyPlays()).isZero();
    }

    @Test
    void theGlobalValueAppliesToQuizzesWithoutTheirOwn() {
        Long subject = data.categoryWithQuestions(30);
        Long quizId = data.soloQuiz(subject, 3);
        User player = funded(3);
        setGlobal(2);
        try {
            assertThat(playerAppService.get().soloDailyPlays()).isEqualTo(2);
            assertThat(quizService.view(quizId).soloDailyPlays()).isEqualTo(2);
            assertThat(quizService.view(quizId).soloDailyPlaysSetting()).isNull();

            play(player, gameService.start(player.getId(), quizId, IP, UA), 1);
            assertThat(gameService.soloSubjectsPlayedToday(player.getId())).doesNotContain(subject);
            play(player, gameService.start(player.getId(), quizId, IP, UA), 1);

            assertApiError(ErrorCode.SOLO_ALREADY_PLAYED_TODAY,
                    () -> gameService.start(player.getId(), quizId, IP, UA));
            assertThat(gameService.soloSubjectsPlayedToday(player.getId())).containsExactly(subject);
        } finally {
            setGlobal(1);
        }
        assertApiError(ErrorCode.SETTING_INVALID, () -> setGlobal(-1));
    }

    @Test
    void theLimitIsSharedByTheAccountsOfADevice() {
        Long subject = data.categoryWithQuestions(30);
        Long quizId = data.soloQuiz(subject, 3);
        quizService.setSoloDailyPlays(null, quizId, 2);
        User first = funded(2);
        User second = funded(2);
        String device = "android-" + UUID.randomUUID();

        play(first, gameService.start(first.getId(), quizId, IP, UA, device), 1);
        play(second, gameService.start(second.getId(), quizId, IP, UA, device), 1);

        assertApiError(ErrorCode.SOLO_DEVICE_ALREADY_PLAYED_TODAY,
                () -> gameService.start(second.getId(), quizId, IP, UA, device));
        assertApiError(ErrorCode.SOLO_DEVICE_ALREADY_PLAYED_TODAY,
                () -> gameService.start(first.getId(), quizId, IP, UA, device));
        assertThat(gameService.soloPlaysToday(second.getId(), device)).containsExactly(new SubjectPlays(subject, 2));
        // Un joueur sans lien, sur un autre appareil, n'est pas concerne.
        User stranger = funded(1);
        gameService.start(stranger.getId(), quizId, IP, UA, "android-" + UUID.randomUUID());
    }

    @Test
    void theLimitIsSharedByLinkedAccounts() {
        Long subject = data.categoryWithQuestions(30);
        Long quizId = data.soloQuiz(subject, 3);
        quizService.setSoloDailyPlays(null, quizId, 2);
        User first = funded(1);
        User second = funded(2);
        String shared = "web-" + UUID.randomUUID();
        deviceLinkService.record(first.getId(), shared, java.time.Instant.now());
        deviceLinkService.record(second.getId(), shared, java.time.Instant.now());

        play(first, gameService.start(first.getId(), quizId, IP, UA, "web-" + UUID.randomUUID()), 1);
        String own = "web-" + UUID.randomUUID();
        play(second, gameService.start(second.getId(), quizId, IP, UA, own), 1);

        assertApiError(ErrorCode.SOLO_LINKED_ACCOUNT_ALREADY_PLAYED_TODAY,
                () -> gameService.start(second.getId(), quizId, IP, UA, own));
        assertThat(data.balance(second.getId(), BalanceType.CREDIT)).isEqualTo(TestData.SOLO_ENTRY);
    }

    @Test
    void aFraudProfileCapsTheGamesOfTheDay() {
        Long subject = data.categoryWithQuestions(30);
        Long quizId = data.soloQuiz(subject, 3);
        quizService.setSoloDailyPlays(null, quizId, 3);
        User suspect = funded(3);
        String name = "Profil " + UUID.randomUUID();
        fraud.createProfile(null, new ProfileRequest(name, 0, 0, 0, 1));
        Long profileId = fraud.profiles().stream().filter(p -> p.name().equals(name)).findFirst().orElseThrow().id();
        assertThat(fraud.profiles()).filteredOn(p -> p.id().equals(profileId))
                .extracting(FraudProfileService.Profile::dailyPlays).containsExactly(1);
        fraud.addSuspect(null, suspect.getId(), profileId, "Trop de sans-fautes");

        play(suspect, gameService.start(suspect.getId(), quizId, IP, UA), 1);
        assertApiError(ErrorCode.SOLO_ALREADY_PLAYED_TODAY,
                () -> gameService.start(suspect.getId(), quizId, IP, UA));

        // Profil sans plafond propre : la limite du quiz s'applique.
        fraud.updateProfile(null, profileId, new ProfileRequest(name, 0, 0, 0, 0));
        play(suspect, gameService.start(suspect.getId(), quizId, IP, UA), 1);
        fraud.removeSuspect(null, suspect.getId());
    }

    @Test
    void theStricterLimitWins() {
        assertThat(SoloAdjustment.stricterLimit(0, 0)).isZero();
        assertThat(SoloAdjustment.stricterLimit(0, 2)).isEqualTo(2);
        assertThat(SoloAdjustment.stricterLimit(3, 0)).isEqualTo(3);
        assertThat(SoloAdjustment.stricterLimit(3, 2)).isEqualTo(2);
        assertThat(new SoloAdjustment(0, 0, 0, 0).harshest(new SoloAdjustment(0, 0, 0, 4)).dailyPlays())
                .isEqualTo(4);
        assertThat(fraudProfileRejects(101)).isTrue();
    }

    @Test
    void aReplayAvoidsTheQuestionsAlreadySeenThatDay() {
        Long subject = data.categoryWithQuestions(30);
        User player = funded(11);

        // Dix parties abandonnees (jamais inscrites comme jouees), une par quiz du sujet
        // pour ne pas reprendre la precedente : les 30 questions, chacune une fois.
        Set<Long> seen = new HashSet<>();
        for (int i = 0; i < 10; i++) {
            Long quizId = data.soloQuiz(subject, 3);
            quizService.setSoloDailyPlays(null, quizId, 0);
            Set<Long> next = drawn(gameService.start(player.getId(), quizId, IP, UA).sessionId());
            assertThat(next).hasSize(3);
            assertThat(seen).doesNotContainAnyElementsOf(next);
            seen.addAll(next);
        }
        // Vivier epuise : la partie suivante resservit des questions du jour.
        Long last = data.soloQuiz(subject, 3);
        quizService.setSoloDailyPlays(null, last, 0);
        assertThat(drawn(gameService.start(player.getId(), last, IP, UA).sessionId())).hasSize(3);
    }

    @Test
    void simultaneousStartsOfTheSecondGamePayOnce() throws Exception {
        Long subject = data.categoryWithQuestions(30);
        Long quizId = data.soloQuiz(subject, 3);
        quizService.setSoloDailyPlays(null, quizId, 3);
        User player = funded(5);
        play(player, gameService.start(player.getId(), quizId, IP, UA), 1);

        List<GameStartResponse> results = concurrently(4,
                () -> gameService.start(player.getId(), quizId, IP, UA));

        assertThat(results).isNotEmpty();
        assertThat(results).extracting(GameStartResponse::sessionId).containsOnly(results.get(0).sessionId());
        assertThat(data.balance(player.getId(), BalanceType.CREDIT)).isEqualTo(3L * TestData.SOLO_ENTRY);
    }

    @Test
    void simultaneousFreeStartsOpenOneGame() throws Exception {
        Long subject = data.categoryWithQuestions(30);
        Long quizId = data.soloQuiz(subject, 3, 0);
        quizService.setSoloDailyPlays(null, quizId, 2);
        User player = data.player();
        play(player, gameService.start(player.getId(), quizId, IP, UA), 1);

        List<GameStartResponse> results = concurrently(4,
                () -> gameService.start(player.getId(), quizId, IP, UA));

        assertThat(results).isNotEmpty();
        assertThat(results).extracting(GameStartResponse::sessionId).containsOnly(results.get(0).sessionId());
        assertThat(gameService.soloPlaysToday(player.getId(), null)).containsExactly(new SubjectPlays(subject, 2));
    }

    @Test
    void theQuizSettingIsValidated() {
        Long quizId = data.soloQuiz(data.categoryWithQuestions(30), 3);
        assertApiError(ErrorCode.VALIDATION_ERROR, () -> quizService.setSoloDailyPlays(null, quizId, 101));
        assertApiError(ErrorCode.VALIDATION_ERROR, () -> quizService.setSoloDailyPlays(null, quizId, -1));
        Long groupQuiz = data.publishedQuiz(data.categoryWithQuestions(30), 3, 1000, 1, null, null);
        assertApiError(ErrorCode.QUIZ_INVALID_STATE, () -> quizService.setSoloDailyPlays(null, groupQuiz, 2));
    }

    // --- Outils -------------------------------------------------------------------

    private boolean fraudProfileRejects(int plays) {
        try {
            fraud.createProfile(null, new ProfileRequest("Profil " + UUID.randomUUID(), 0, 0, 0, plays));
            return false;
        } catch (com.raikiservice.raf.common.error.ApiException e) {
            return e.getErrorCode() == ErrorCode.VALIDATION_ERROR;
        }
    }

    private void setGlobal(int plays) {
        playerAppService.update(null,
                new PlayerAppConfig(null, null, null, null, null, null, null, null, plays));
    }

    private Set<Long> drawn(Long sessionId) {
        Set<Long> ids = new HashSet<>();
        sessionQuestions.findBySessionIdOrderByPositionAsc(sessionId)
                .forEach(q -> ids.add(q.getQuestion().getId()));
        return ids;
    }

    private User funded(int games) {
        User player = data.player();
        data.credit(player.getId(), BalanceType.CREDIT, (long) TestData.SOLO_ENTRY * games);
        return player;
    }

    private GameResultResponse play(User player, GameStartResponse game, int correct) {
        GameStartResponse.CurrentQuestion current = game.current();
        GameTurnResponse turn = null;
        for (int i = 0; current != null; i++) {
            Long questionId = current.question().id();
            Long choiceId = i < correct ? data.correctChoice(questionId) : data.wrongChoice(questionId);
            turn = gameService.answer(player.getId(), game.sessionId(),
                    new AnswerQuestionDto(questionId, choiceId));
            current = turn.next();
        }
        return turn.result();
    }
}
