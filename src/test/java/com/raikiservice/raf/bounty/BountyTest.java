package com.raikiservice.raf.bounty;

import java.util.List;

import com.raikiservice.raf.auth.domain.User;
import com.raikiservice.raf.auth.repository.UserRepository;
import com.raikiservice.raf.auth.security.JwtService;
import com.raikiservice.raf.bounty.service.BountyService;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.AdminDetail;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.AdminKey;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.Config;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.CreateRequest;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.HuntResponse;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.KeyRequest;
import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.fraud.service.AntiFraudService;
import com.raikiservice.raf.game.service.GameService;
import com.raikiservice.raf.game.web.dto.AnswerQuestionDto;
import com.raikiservice.raf.game.web.dto.GameResultResponse;
import com.raikiservice.raf.game.web.dto.GameStartResponse;
import com.raikiservice.raf.game.web.dto.GameTurnResponse;
import com.raikiservice.raf.reconciliation.domain.ReconciliationTrigger;
import com.raikiservice.raf.reconciliation.service.ReconciliationService;
import com.raikiservice.raf.support.IntegrationTest;
import com.raikiservice.raf.support.TestData;
import com.raikiservice.raf.wallet.domain.BalanceType;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Chasse aux cles : collecte, ordre, victoire, versement, regles de placement. */
class BountyTest extends IntegrationTest {

    private static final long PRIZE = 5_000;

    @Autowired private MockMvc mvc;
    @Autowired private JwtService jwtService;
    @Autowired private UserRepository userRepository;
    @Autowired private BountyService bounties;
    @Autowired private GameService gameService;
    @Autowired private AntiFraudService antiFraud;
    @Autowired private ReconciliationService reconciliation;
    @Autowired private JdbcTemplate jdbc;

    private Long quizA;
    private Long quizB;

    /** Deux sujets : un joueur ne joue qu'une partie par sujet et par jour. */
    @BeforeEach
    void quizzes() {
        quizA = data.soloQuiz(data.categoryWithQuestions(30), 3);
        quizB = data.soloQuiz(data.categoryWithQuestions(30), 3);
    }

    @AfterEach
    void stopRunning() {
        jdbc.update("UPDATE bounties SET status = 'CANCELLED' WHERE status = 'RUNNING'");
        jdbc.update("DELETE FROM app_settings WHERE setting_key LIKE 'app.bounty.%'");
    }

    @Test
    void firstPlayerWithAllKeysWinsAndIsPaidAfterValidation() {
        Long id = running(true);
        User winner = funded();
        User other = funded();

        GameResultResponse first = play(other, quizA, 3);
        assertThat(first.keyFound()).isNotNull();
        assertThat(first.keyFound().myKeys()).isEqualTo(1);
        assertThat(first.keyFound().wonBounty()).isFalse();
        assertThat(play(winner, quizA, 3).keyFound().position()).isEqualTo(1);

        HuntResponse running = bounties.hunt(winner.getId());
        assertThat(running.bounty().myKeys()).isEqualTo(1);
        assertThat(running.leaderboard()).hasSize(2);
        // Egalite : la derniere cle obtenue le plus tot passe devant.
        assertThat(running.me().rank()).isEqualTo(2);

        GameResultResponse last = play(winner, quizB, 3);
        assertThat(last.keyFound().wonBounty()).isTrue();
        assertThat(last.keyFound().amountHtg()).isEqualTo(PRIZE);

        AdminDetail won = bounties.get(id);
        assertThat(won.status()).isEqualTo("WON");
        assertThat(won.winnerUserId()).isEqualTo(winner.getId());
        assertThat(won.payoutStatus()).isEqualTo("PENDING");
        assertThat(data.balance(winner.getId(), BalanceType.WINNINGS)).isEqualTo(2L * TestData.SOLO_PRIZE);

        // Trop tard : la prime est terminee.
        assertThat(play(other, quizB, 3).keyFound()).isNull();

        User boss = data.superAdmin();
        bounties.pay(boss.getId(), id);
        assertThat(data.balance(winner.getId(), BalanceType.WINNINGS)).isEqualTo(2L * TestData.SOLO_PRIZE + PRIZE);
        assertThatThrownBy(() -> bounties.pay(boss.getId(), id)).isInstanceOf(ApiException.class);
        assertThat(reconciliation.run(ReconciliationTrigger.MANUAL, null).findings())
                .noneMatch(finding -> winner.getId().equals(finding.userId()));
        assertThat(bounties.hunt(other.getId()).hallOfFame()).anyMatch(entry -> entry.id().equals(id));

        // Prime suivante : compteurs a 0.
        running(true);
        assertThat(bounties.hunt(winner.getId()).bounty().myKeys()).isZero();
        assertThat(bounties.hunt(winner.getId()).leaderboard()).isEmpty();
    }

    @Test
    void aRefusedWinnerLosesHisKeysAndTheHuntGoesOn() {
        Long id = running(true);
        User cheat = funded();
        User honest = funded();
        play(cheat, quizA, 3);
        play(honest, quizA, 3);
        play(cheat, quizB, 3);
        Long boss = data.superAdmin().getId();

        AdminDetail reopened = bounties.refuseWinner(boss, id, "Comptes lies");
        assertThat(reopened.status()).isEqualTo("RUNNING");
        assertThat(reopened.winnerUserId()).isNull();
        assertThat(reopened.payoutStatus()).isNull();
        assertThat(reopened.refusals()).singleElement().satisfies(r -> {
            assertThat(r.userId()).isEqualTo(cheat.getId());
            assertThat(r.keysRemoved()).isEqualTo(2);
        });
        assertThat(bounties.hunt(cheat.getId()).bounty().myKeys()).isZero();
        assertThat(bounties.hunt(cheat.getId()).hallOfFame()).noneMatch(entry -> entry.id().equals(id));
        assertThatThrownBy(() -> bounties.refuseWinner(boss, id, "encore")).isInstanceOf(ApiException.class);

        // Le refuse ne collecte plus ; l'autre joueur continue et gagne.
        jdbc.update("UPDATE game_sessions SET solo_day = DATE_SUB(solo_day, INTERVAL 1 DAY) WHERE user_id = ?",
                cheat.getId());
        jdbc.update("UPDATE wallet_transactions SET idempotency_key = CONCAT(idempotency_key, ':veille') "
                + "WHERE idempotency_key LIKE CONCAT('solo:', ?, ':%')", cheat.getId());
        assertThat(play(cheat, quizA, 3).keyFound()).isNull();
        assertThat(play(honest, quizB, 3).keyFound().wonBounty()).isTrue();
        assertThat(bounties.get(id).winnerUserId()).isEqualTo(honest.getId());
        long before = data.balance(cheat.getId(), BalanceType.WINNINGS);
        bounties.pay(boss, id);
        assertThat(data.balance(cheat.getId(), BalanceType.WINNINGS)).isEqualTo(before);
    }

    @Test
    void aBountyStartsWithSomeKeysAndTheOthersAreHiddenLater() throws Exception {
        Long boss = data.superAdmin().getId();
        AdminDetail draft = bounties.create(boss, new CreateRequest("Partielle", PRIZE, true, 3));
        List<AdminKey> keys = draft.keys();
        Long quizC = data.soloQuiz(data.categoryWithQuestions(30), 3);

        // Ordre impose : pas de trou (1 et 3 sans la 2).
        place(draft.id(), keys.get(0), quizA);
        place(draft.id(), keys.get(2), quizC);
        assertThatThrownBy(() -> bounties.start(boss, draft.id())).isInstanceOf(ApiException.class);
        place(draft.id(), keys.get(2), null);
        place(draft.id(), keys.get(1), quizB);
        bounties.start(boss, draft.id());

        // Pour le joueur, rien ne distingue la cle pas encore cachee.
        User player = funded();
        String json = mvc.perform(get("/api/bounty").header("Authorization", token(player)))
                .andReturn().getResponse().getContentAsString();
        assertThat(json).doesNotContainIgnoringCase("placed").doesNotContainIgnoringCase("hidden");
        assertThat(bounties.hunt(player.getId()).bounty().keys()).hasSize(3);

        // Les deux cles cachees ne suffisent pas pour gagner.
        play(player, quizA, 3);
        assertThat(play(player, quizB, 3).keyFound().wonBounty()).isFalse();
        assertThat(bounties.get(draft.id()).status()).isEqualTo("RUNNING");

        // Ordre impose en cours de prime : la 2 ne quitte pas son quiz tant que la 3 est cachee.
        // Partie lancee avant que la 3e cle soit cachee : elle ne compte pas.
        GameStartResponse early = gameService.start(player.getId(), quizC, "127.0.0.1", "junit");
        place(draft.id(), keys.get(2), quizC);
        assertThatThrownBy(() -> place(draft.id(), keys.get(1), null)).isInstanceOf(ApiException.class);
        assertThat(finish(player, early, 3).keyFound()).isNull();

        User other = funded();
        play(other, quizA, 3);
        play(other, quizB, 3);
        assertThat(play(other, quizC, 3).keyFound().wonBounty()).isTrue();
    }

    @Test
    void inOrderKeysCannotBeHiddenOutOfOrderWhileRunning() {
        Long boss = data.superAdmin().getId();
        AdminDetail draft = bounties.create(boss, new CreateRequest("Ordre", PRIZE, true, 3));
        place(draft.id(), draft.keys().get(0), quizA);
        bounties.start(boss, draft.id());
        Long quizC = data.soloQuiz(data.categoryWithQuestions(30), 3);
        assertThatThrownBy(() -> place(draft.id(), draft.keys().get(2), quizC)).isInstanceOf(ApiException.class);
        place(draft.id(), draft.keys().get(1), quizB);
        place(draft.id(), draft.keys().get(2), quizC);
    }

    @Test
    void autoPayoutCreditsAtOnce() {
        bounties.setConfig(data.superAdmin().getId(), new Config("Chasse", "Sous-titre", true));
        Long id = running(true);
        User winner = funded();
        play(winner, quizA, 3);
        play(winner, quizB, 3);
        assertThat(bounties.get(id).payoutStatus()).isEqualTo("PAID");
        assertThat(data.balance(winner.getId(), BalanceType.WINNINGS)).isEqualTo(2L * TestData.SOLO_PRIZE + PRIZE);
    }

    @Test
    void theOrderIsEnforcedUnlessFree() {
        running(true);
        User player = funded();
        assertThat(play(player, quizB, 3).keyFound()).isNull();
        stopRunning();

        running(false);
        User free = funded();
        assertThat(play(free, quizB, 3).keyFound().position()).isEqualTo(2);
    }

    @Test
    void onlyPaidPerfectGamesStartedAfterPlacementCount() {
        User early = funded();
        GameStartResponse before = gameService.start(early.getId(), quizA, "127.0.0.1", "junit");
        running(true);
        assertThat(finish(early, before, 3).keyFound()).isNull();

        assertThat(play(funded(), quizA, 2).keyFound()).isNull();

        User suspect = funded();
        antiFraud.addTarget(null, suspect.getId(), "Suspect");
        assertThat(play(suspect, quizA, 3).keyFound()).isNull();

        User staff = data.admin();
        data.credit(staff.getId(), BalanceType.CREDIT, TestData.SOLO_ENTRY);
        assertThat(play(staff, quizA, 3).keyFound()).isNull();
    }

    @Test
    void placementRules() {
        Long admin = data.superAdmin().getId();
        AdminDetail draft = draft(true);
        List<AdminKey> keys = draft.keys();
        assertThatThrownBy(() -> bounties.start(admin, draft.id())).isInstanceOf(ApiException.class);

        Long category = data.categoryWithQuestions(30);
        Long closing = data.soloQuiz(category, 3, TestData.SOLO_ENTRY, true);
        Long gratis = data.soloQuiz(category, 3, 0);
        assertThatThrownBy(() -> place(draft.id(), keys.get(0), closing)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> place(draft.id(), keys.get(0), gratis)).isInstanceOf(ApiException.class);
        place(draft.id(), keys.get(0), quizA);
        assertThatThrownBy(() -> place(draft.id(), keys.get(1), quizA)).isInstanceOf(ApiException.class);
        place(draft.id(), keys.get(1), quizB);
        bounties.start(admin, draft.id());

        // Une seule prime en cours.
        AdminDetail second = draft(true);
        place(second.id(), second.keys().get(0), quizA);
        place(second.id(), second.keys().get(1), quizB);
        assertThatThrownBy(() -> bounties.start(admin, second.id())).isInstanceOf(ApiException.class);

        // Cle trouvee : ni deplacee ni retiree. L'autre se deplace.
        play(funded(), quizA, 3);
        Long elsewhere = data.soloQuiz(category, 3);
        assertThatThrownBy(() -> place(draft.id(), keys.get(0), elsewhere)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> bounties.setKeyCount(admin, draft.id(), 0)).isInstanceOf(ApiException.class);
        place(draft.id(), keys.get(1), elsewhere);

        jdbc.update("UPDATE quizzes SET hidden = TRUE WHERE id = ?", elsewhere);
        assertThat(bounties.get(draft.id()).keys().get(1).warnings()).hasSize(1);
    }

    @Test
    void playersNeverSeeTheQuizAndOnlySuperAdminsManage() throws Exception {
        Long id = running(true);
        String json = mvc.perform(get("/api/bounty").header("Authorization", token(funded())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value(BountyService.DEFAULT_NAME))
                .andExpect(jsonPath("$.bounty.keys.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        assertThat(json).doesNotContainIgnoringCase("quizId").doesNotContainIgnoringCase("quizTitle");

        mvc.perform(get("/api/admin/bounties/" + id).header("Authorization", token(data.admin())))
                .andExpect(status().isOk());
        mvc.perform(get("/api/admin/bounties/quiz-options").header("Authorization", token(data.admin())))
                .andExpect(status().isOk());
        mvc.perform(post("/api/admin/bounties/" + id + "/cancel").header("Authorization", token(data.admin()))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
        mvc.perform(post("/api/admin/bounties/" + id + "/cancel").header("Authorization", token(data.superAdmin()))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isNoContent());
        assertThat(bounties.get(id).status()).isEqualTo("CANCELLED");

        // Annonce automatique du lancement, en kreyol pour un joueur en kreyol.
        mvc.perform(get("/api/news?size=1").header("Authorization", token(funded())).header("Accept-Language", "ht"))
                .andExpect(jsonPath("$.content[0].title").value("🗝️ Lachas Kle yo kòmanse !"));
    }

    private AdminDetail draft(boolean inOrder) {
        return bounties.create(data.superAdmin().getId(), new CreateRequest("Prime", PRIZE, inOrder, 2));
    }

    private Long running(boolean inOrder) {
        AdminDetail draft = draft(inOrder);
        place(draft.id(), draft.keys().get(0), quizA);
        place(draft.id(), draft.keys().get(1), quizB);
        bounties.start(data.superAdmin().getId(), draft.id());
        return draft.id();
    }

    private void place(Long bountyId, AdminKey key, Long quizId) {
        bounties.updateKey(null, bountyId, key.id(), new KeyRequest(key.name(), key.color(), null, quizId));
    }

    private User funded() {
        User player = data.player();
        data.credit(player.getId(), BalanceType.CREDIT, TestData.SOLO_ENTRY * 3L);
        return player;
    }

    private GameResultResponse play(User player, Long quizId, int correct) {
        return finish(player, gameService.start(player.getId(), quizId, "127.0.0.1", "junit"), correct);
    }

    private GameResultResponse finish(User player, GameStartResponse game, int correct) {
        GameStartResponse.CurrentQuestion current = game.current();
        GameTurnResponse turn = null;
        for (int i = 0; current != null; i++) {
            Long questionId = current.question().id();
            Long choiceId = i < correct ? data.correctChoice(questionId) : data.wrongChoice(questionId);
            turn = gameService.answer(player.getId(), game.sessionId(), new AnswerQuestionDto(questionId, choiceId));
            current = turn.next();
        }
        return turn.result();
    }

    private String token(User user) {
        return "Bearer " + jwtService.generateAccessToken(userRepository.findById(user.getId()).orElseThrow());
    }
}
