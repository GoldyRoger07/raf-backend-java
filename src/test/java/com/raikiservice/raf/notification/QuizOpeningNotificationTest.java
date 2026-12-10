package com.raikiservice.raf.notification;

import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.raikiservice.raf.auth.domain.User;
import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.notification.domain.NotificationType;
import com.raikiservice.raf.notification.service.NotificationInboxService;
import com.raikiservice.raf.notification.service.QuizOpeningNotifier;
import com.raikiservice.raf.notification.service.QuizOpeningNotifier.Config;
import com.raikiservice.raf.notification.service.QuizOpeningNotifier.Kind;
import com.raikiservice.raf.notification.web.dto.NotificationResponse;
import com.raikiservice.raf.notification.web.dto.PushSubscriptionDto;
import com.raikiservice.raf.quiz.domain.Quiz;
import com.raikiservice.raf.quiz.service.QuizService;
import com.raikiservice.raf.quiz.web.dto.SoloQuizDto;
import com.raikiservice.raf.support.IntegrationTest;
import com.raikiservice.raf.support.TestData;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Annonce d'un nouveau quiz, reglable depuis le back-office : envoi automatique, case
 * « Prevenir les joueurs » a la publication, canaux, textes.
 */
class QuizOpeningNotificationTest extends IntegrationTest {

    private static final Pattern QUIZ_ID = Pattern.compile("\"quizId\"\\s*:\\s*(\\d+)");
    private static final Kind DEFAULT = new Kind(true, true, true, "", "");

    @Autowired private QuizOpeningNotifier notifier;
    @Autowired private QuizService quizService;
    @Autowired private NotificationInboxService inboxService;

    private static Long categoryId;

    @BeforeEach
    void category() {
        if (categoryId == null) {
            categoryId = data.categoryWithQuestions(30);
        }
    }

    @AfterEach
    void restoreDefaults() {
        notifier.update(null, new Config(DEFAULT, DEFAULT));
    }

    @Test
    void theCheckboxAtPublicationOverridesTheAutomaticSwitch() throws Exception {
        User player = data.player();
        notifier.update(null, new Config(new Kind(false, true, true, "", ""), DEFAULT));

        Long silent = publishSolo(null);      // envoi automatique coupe : rien
        Long unchecked = publishSolo(false);  // case decochee : rien
        Long forced = publishSolo(true);      // case cochee : annonce malgre l'interrupteur

        eventually(() -> assertThat(quizIds(player)).contains(forced));
        assertThat(quizIds(player)).doesNotContain(silent, unchecked);
    }

    @Test
    void customTextsAreRenderedAndThePushCanGoWithoutTheInbox() throws Exception {
        User player = subscribed(data.player());
        notifier.update(null, new Config(
                new Kind(true, true, false, "Defi : {titre}", "Un sans-faute rapporte {prix} HTG !"), DEFAULT));

        Long quizId = publishSolo(null);

        eventually(() -> assertThat(pushes.to(player.getId())).anySatisfy(push -> assertThat(push.payload())
                .contains("Defi : Solo annonce").contains("rapporte " + TestData.SOLO_PRIZE + " HTG")
                .contains("/quiz/" + quizId)));
        // Pas de notification dans l'app : rien dans la boite de reception.
        assertThat(quizIds(player)).doesNotContain(quizId);
    }

    @Test
    void theInboxCanBeKeptWithoutPush() throws Exception {
        User player = subscribed(data.player());
        notifier.update(null, new Config(new Kind(true, false, true, "", ""), DEFAULT));

        Long quizId = publishSolo(null);

        eventually(() -> assertThat(quizIds(player)).contains(quizId));
        assertThat(pushes.to(player.getId())).noneSatisfy(push ->
                assertThat(push.payload()).contains("/quiz/" + quizId));
    }

    @Test
    void invalidSettingsAreRefused() {
        assertThatThrownBy(() -> notifier.update(null,
                new Config(new Kind(true, false, false, "", ""), DEFAULT)))
                .isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).getErrorCode()).isEqualTo(ErrorCode.SETTING_INVALID));
        assertThatThrownBy(() -> notifier.update(null,
                new Config(DEFAULT, new Kind(true, true, true, "", "Ticket : {prix}"))))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("{prix}");
        assertThatThrownBy(() -> notifier.update(null,
                new Config(new Kind(true, true, true, "x".repeat(QuizOpeningNotifier.TITLE_MAX + 1), ""), DEFAULT)))
                .isInstanceOf(ApiException.class);

        // Rien n'a ete enregistre.
        assertThat(notifier.view().solo().push()).isTrue();
        assertThat(notifier.view().group().body()).isEmpty();
    }

    // --- Outils -------------------------------------------------------------------

    private Long publishSolo(Boolean notifyPlayers) {
        Quiz quiz = quizService.createSolo(null, new SoloQuizDto("Solo annonce " + UUID.randomUUID(), null,
                categoryId, null, 1, TestData.SOLO_PRIZE, 3, TestData.QUESTION_SECONDS, null, null, null));
        quizService.publish(null, quiz.getId(), null, notifyPlayers);
        return quiz.getId();
    }

    private User subscribed(User player) {
        inboxService.subscribe(player.getId(), new PushSubscriptionDto(
                "https://push.example.test/" + UUID.randomUUID(),
                new PushSubscriptionDto.Keys("cle-p256dh", "cle-auth")), "junit");
        return player;
    }

    private List<Long> quizIds(User user) {
        return inboxService.list(user.getId(), false, PageRequest.of(0, 50)).getContent().stream()
                .filter(n -> n.type() == NotificationType.SOLO_QUIZ_OPENED)
                .map(NotificationResponse::data)
                .map(QUIZ_ID::matcher)
                .filter(Matcher::find)
                .map(m -> Long.valueOf(m.group(1)))
                .toList();
    }
}
