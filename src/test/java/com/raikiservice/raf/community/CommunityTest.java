package com.raikiservice.raf.community;

import java.util.List;
import java.util.Map;

import com.raikiservice.raf.auth.domain.User;
import com.raikiservice.raf.auth.repository.UserRepository;
import com.raikiservice.raf.auth.security.JwtService;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.community.service.BannedWordsService;
import com.raikiservice.raf.community.service.CommentStatus;
import com.raikiservice.raf.community.service.CommentsState;
import com.raikiservice.raf.community.service.CommunityModerationService;
import com.raikiservice.raf.community.service.CommunityService;
import com.raikiservice.raf.community.service.CommunitySettingsService;
import com.raikiservice.raf.community.service.CommunitySettingsService.Settings;
import com.raikiservice.raf.community.service.CommunitySettingsService.TypeSettings;
import com.raikiservice.raf.community.service.ReportReason;
import com.raikiservice.raf.community.service.TargetType;
import com.raikiservice.raf.community.web.dto.CommunityDtos.BanRequest;
import com.raikiservice.raf.community.web.dto.CommunityDtos.Comment;
import com.raikiservice.raf.community.web.dto.CommunityDtos.CommentBlock;
import com.raikiservice.raf.community.web.dto.CommunityDtos.Summary;
import com.raikiservice.raf.community.web.dto.CommunityDtos.TargetStateRequest;
import com.raikiservice.raf.news.service.NewsService;
import com.raikiservice.raf.news.web.dto.NewsDtos.NewsRequest;
import com.raikiservice.raf.support.IntegrationTest;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Likes et commentaires : controles a quatre niveaux, moderation, regles d'ecriture. */
class CommunityTest extends IntegrationTest {

    private static final PageRequest PAGE = PageRequest.of(0, 20);

    @Autowired private CommunityService community;
    @Autowired private CommunityModerationService moderation;
    @Autowired private CommunitySettingsService settings;
    @Autowired private BannedWordsService bannedWords;
    @Autowired private NewsService newsService;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtService jwtService;
    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;

    private User admin;

    /** Reglages partages par tous les tests : chacun repart d'un etat connu, sans limite de debit. */
    @BeforeEach
    void openEverything() {
        admin = data.admin();
        settings.update(admin.getId(), new Settings(true,
                Map.of(TargetType.NEWS, new TypeSettings(true, true), TargetType.QUIZ, new TypeSettings(true, true)),
                500, 0, 1000, 0));
    }

    private Long news(boolean published) {
        return newsService.create(admin.getId(), new NewsRequest("Titre", "Texte", null, false, published)).id();
    }

    private Comment post(User user, Long newsId, String body) {
        return community.post(user.getId(), TargetType.NEWS, newsId, body, null);
    }

    private List<Comment> thread(User viewer, Long newsId) {
        return community.comments(viewer.getId(), TargetType.NEWS, newsId, PAGE).getContent();
    }

    @Test
    void theGeneralSwitchIsOffByDefaultAndClosesEverything() {
        settings.update(admin.getId(), new Settings(false, null, null, null, null, null));
        Long newsId = news(true);
        User player = data.player();

        Summary summary = community.summary(player.getId(), TargetType.NEWS, newsId);
        assertThat(summary.likesEnabled()).isFalse();
        assertThat(summary.commentsState()).isEqualTo(CommentsState.CLOSED);
        assertThat(summary.commentBlock()).isEqualTo(CommentBlock.CLOSED);
        assertApiError(ErrorCode.COMMUNITY_LIKES_CLOSED, () -> community.like(player.getId(), TargetType.NEWS, newsId, true));
        assertApiError(ErrorCode.COMMUNITY_COMMENTS_CLOSED, () -> post(player, newsId, "Bonjour"));
    }

    @Test
    void likesAreCountedOncePerPlayer() {
        Long newsId = news(true);
        User a = data.player();
        User b = data.player();

        community.like(a.getId(), TargetType.NEWS, newsId, true);
        community.like(a.getId(), TargetType.NEWS, newsId, true);
        Summary summary = community.like(b.getId(), TargetType.NEWS, newsId, true);
        assertThat(summary.likeCount()).isEqualTo(2);
        assertThat(summary.liked()).isTrue();

        summary = community.like(a.getId(), TargetType.NEWS, newsId, false);
        assertThat(summary.likeCount()).isEqualTo(1);
        assertThat(summary.liked()).isFalse();
    }

    @Test
    void commentsAndOneLevelOfReplies() {
        Long newsId = news(true);
        User a = data.player();
        User b = data.player();

        Comment first = post(a, newsId, "  Premier commentaire  ");
        assertThat(first.body()).isEqualTo("Premier commentaire");
        assertThat(first.author()).isEqualTo(a.getFirstName() + " T.");
        assertThat(first.mine()).isTrue();
        Comment reply = community.post(b.getId(), TargetType.NEWS, newsId, "Une reponse", first.id());
        assertThat(reply.parentId()).isEqualTo(first.id());
        assertApiError(ErrorCode.COMMUNITY_COMMENT_INVALID,
                () -> community.post(a.getId(), TargetType.NEWS, newsId, "Reponse a la reponse", reply.id()));

        Comment second = post(b, newsId, "Second");
        List<Comment> seen = thread(b, newsId);
        assertThat(seen).extracting(Comment::id).containsExactly(second.id(), first.id());
        assertThat(seen.get(1).replyCount()).isEqualTo(1);
        assertThat(seen.get(1).replies()).extracting(Comment::id).containsExactly(reply.id());
        assertThat(seen.get(1).mine()).isFalse();
        assertThat(community.summary(b.getId(), TargetType.NEWS, newsId).commentCount()).isEqualTo(3);

        // Epingle : en tete du fil.
        moderation.pin(admin.getId(), first.id(), true);
        assertThat(thread(b, newsId)).extracting(Comment::id).containsExactly(first.id(), second.id());
    }

    @Test
    void likingAComment() {
        Long newsId = news(true);
        Comment comment = post(data.player(), newsId, "A aimer");
        User fan = data.player();
        assertThat(community.likeComment(fan.getId(), comment.id(), true).likeCount()).isEqualTo(1);
        Comment seen = thread(fan, newsId).get(0);
        assertThat(seen.likeCount()).isEqualTo(1);
        assertThat(seen.liked()).isTrue();
    }

    @Test
    void anUnverifiedPlayerCanLikeButNotComment() {
        Long newsId = news(true);
        User player = data.player(false);
        player.setEmailVerifiedAt(null);
        userRepository.save(player);

        assertThat(community.summary(player.getId(), TargetType.NEWS, newsId).commentBlock())
                .isEqualTo(CommentBlock.CONTACT_UNVERIFIED);
        assertApiError(ErrorCode.COMMUNITY_CONTACT_UNVERIFIED, () -> post(player, newsId, "Bonjour"));
        community.like(player.getId(), TargetType.NEWS, newsId, true);
    }

    @Test
    void rateLimitsAndLength() {
        Long newsId = news(true);
        User player = data.player();
        settings.update(admin.getId(), new Settings(null, null, 20, 60, null, null));
        assertApiError(ErrorCode.COMMUNITY_COMMENT_INVALID, () -> post(player, newsId, "x".repeat(21)));
        assertApiError(ErrorCode.COMMUNITY_COMMENT_INVALID, () -> post(player, newsId, "   "));
        post(player, newsId, "Court");
        assertApiError(ErrorCode.COMMUNITY_TOO_FAST, () -> post(player, newsId, "Encore"));

        settings.update(admin.getId(), new Settings(null, null, null, 0, 2, null));
        post(player, newsId, "Deux");
        assertApiError(ErrorCode.COMMUNITY_DAILY_LIMIT, () -> post(player, newsId, "Trois"));
    }

    @Test
    void aTypeCanBeClosedOnItsOwn() {
        Long newsId = news(true);
        Long quizId = data.soloQuiz(data.categoryWithQuestions(30), 3);
        User player = data.player();
        settings.update(admin.getId(), new Settings(null,
                Map.of(TargetType.QUIZ, new TypeSettings(false, true)), null, null, null, null));

        assertApiError(ErrorCode.COMMUNITY_COMMENTS_CLOSED,
                () -> community.post(player.getId(), TargetType.QUIZ, quizId, "Bonjour", null));
        community.like(player.getId(), TargetType.QUIZ, quizId, true);
        post(player, newsId, "Les actualites restent ouvertes");
    }

    @Test
    void anElementCanBeLockedOrClosed() {
        Long newsId = news(true);
        User player = data.player();
        Comment comment = post(player, newsId, "Avant");

        moderation.updateTarget(admin.getId(), TargetType.NEWS, newsId,
                new TargetStateRequest(CommentsState.LOCKED, true));
        assertThat(thread(player, newsId)).hasSize(1);
        assertApiError(ErrorCode.COMMUNITY_COMMENTS_LOCKED, () -> post(player, newsId, "Apres"));
        assertApiError(ErrorCode.COMMUNITY_COMMENTS_LOCKED, () -> community.edit(player.getId(), comment.id(), "Change"));
        // Le staff repond quand meme.
        assertThat(moderation.postOfficial(admin.getId(), TargetType.NEWS, newsId, "Reponse RAF", comment.id(), false)
                .official()).isTrue();

        moderation.updateTarget(admin.getId(), TargetType.NEWS, newsId,
                new TargetStateRequest(CommentsState.CLOSED, false));
        assertThat(thread(player, newsId)).isEmpty();
        Summary summary = community.summary(player.getId(), TargetType.NEWS, newsId);
        assertThat(summary.commentsState()).isEqualTo(CommentsState.CLOSED);
        assertThat(summary.commentCount()).isZero();
        assertApiError(ErrorCode.COMMUNITY_LIKES_CLOSED, () -> community.like(player.getId(), TargetType.NEWS, newsId, true));
    }

    @Test
    void aBannedPlayerCanNoLongerCommentUntilUnbanned() {
        Long newsId = news(true);
        User player = data.player();
        moderation.ban(admin.getId(), player.getId(), new BanRequest(3, "Insultes"));

        Summary summary = community.summary(player.getId(), TargetType.NEWS, newsId);
        assertThat(summary.commentBlock()).isEqualTo(CommentBlock.BANNED);
        assertThat(summary.bannedUntil()).isNotNull();
        assertApiError(ErrorCode.COMMUNITY_BANNED, () -> post(player, newsId, "Bonjour"));
        community.like(player.getId(), TargetType.NEWS, newsId, true);
        assertThat(moderation.bans()).extracting(b -> b.userId()).contains(player.getId());

        moderation.unban(admin.getId(), player.getId());
        post(player, newsId, "De retour");
    }

    @Test
    void aHiddenCommentStaysVisibleToItsAuthorOnly() {
        Long newsId = news(true);
        User author = data.player();
        User other = data.player();
        Comment comment = post(author, newsId, "Pas sympa");

        moderation.hide(admin.getId(), comment.id(), "Hors sujet");
        assertThat(thread(other, newsId)).isEmpty();
        assertThat(thread(author, newsId)).extracting(Comment::status).containsExactly(CommentStatus.HIDDEN);
        assertThat(community.summary(other.getId(), TargetType.NEWS, newsId).commentCount()).isZero();
        assertThat(moderation.get(comment.id()).moderationNote()).isEqualTo("Hors sujet");

        moderation.show(admin.getId(), comment.id(), null);
        assertThat(thread(other, newsId)).hasSize(1);
    }

    @Test
    void editingAndDeletingOnesOwnComment() {
        Long newsId = news(true);
        User author = data.player();
        User other = data.player();
        Comment comment = post(author, newsId, "Avec une faute");
        community.post(other.getId(), TargetType.NEWS, newsId, "Reponse", comment.id());

        assertApiError(ErrorCode.ACCESS_DENIED, () -> community.edit(other.getId(), comment.id(), "Pirate"));
        Comment edited = community.edit(author.getId(), comment.id(), "Sans faute");
        assertThat(edited.edited()).isTrue();
        assertThat(edited.body()).isEqualTo("Sans faute");

        community.delete(author.getId(), comment.id());
        assertThat(thread(other, newsId)).isEmpty();
        assertThat(community.summary(other.getId(), TargetType.NEWS, newsId).commentCount()).isZero();
    }

    @Test
    void anOfficialReplyIsSignedRaf() {
        Long newsId = news(true);
        moderation.postOfficial(admin.getId(), TargetType.NEWS, newsId, "Bienvenue !", null, true);
        Comment seen = thread(data.player(), newsId).get(0);
        assertThat(seen.author()).isEqualTo(CommunityService.OFFICIAL_NAME);
        assertThat(seen.official()).isTrue();
        assertThat(seen.pinned()).isTrue();
        assertThat(seen.mine()).isFalse();
    }

    @Test
    void invisibleContentDoesNotExist() {
        Long draft = news(false);
        User player = data.player();
        assertApiError(ErrorCode.RESOURCE_NOT_FOUND, () -> community.summary(player.getId(), TargetType.NEWS, draft));
        assertApiError(ErrorCode.RESOURCE_NOT_FOUND, () -> post(player, draft, "Bonjour"));
        assertThat(community.summaries(player.getId(), TargetType.NEWS, List.of(draft, news(true)))).hasSize(1);
    }

    @Test
    void deletingANewsPostRemovesItsComments() {
        Long newsId = news(true);
        Comment comment = post(data.player(), newsId, "Bientot parti");
        newsService.delete(admin.getId(), newsId);
        assertApiError(ErrorCode.RESOURCE_NOT_FOUND, () -> moderation.get(comment.id()));
    }

    private void threshold(int reports) {
        settings.update(admin.getId(), new Settings(null, null, null, null, null, reports));
    }

    private void report(User user, Comment comment) {
        community.report(user.getId(), comment.id(), ReportReason.INSULT, null);
    }

    @Test
    void enoughReportsHideACommentUntilTheStaffDecides() {
        threshold(2);
        Long newsId = news(true);
        User author = data.player();
        User a = data.player();
        User b = data.player();
        Comment comment = post(author, newsId, "Limite");

        report(a, comment);
        report(a, comment);
        assertThat(moderation.get(comment.id()).openReports()).isEqualTo(1);
        assertThat(thread(a, newsId).get(0).reported()).isTrue();
        assertThat(thread(b, newsId).get(0).reported()).isFalse();

        report(b, comment);
        assertThat(thread(a, newsId)).isEmpty();
        assertThat(moderation.get(comment.id()).status()).isEqualTo(CommentStatus.HIDDEN);
        assertThat(moderation.list(null, TargetType.NEWS, newsId, null, null, true, PAGE).getContent()).hasSize(1);

        // Reaffiche : signalements clos, les memes joueurs ne le masquent plus.
        moderation.show(admin.getId(), comment.id(), null);
        assertThat(moderation.get(comment.id()).openReports()).isZero();
        assertThat(moderation.reports(comment.id())).hasSize(2).allMatch(r -> r.resolvedAt() != null);
        report(a, comment);
        report(b, comment);
        assertThat(thread(a, newsId)).hasSize(1);
    }

    @Test
    void reportsCanBeDismissedAndAThresholdOfZeroNeverHides() {
        threshold(0);
        Long newsId = news(true);
        Comment comment = post(data.player(), newsId, "Rien de grave");
        report(data.player(), comment);
        report(data.player(), comment);
        assertThat(moderation.get(comment.id()).status()).isEqualTo(CommentStatus.VISIBLE);
        assertThat(moderation.dismissReports(admin.getId(), comment.id()).openReports()).isZero();

        // Une actualite supprimee emporte aussi les signalements.
        newsService.delete(admin.getId(), newsId);
        assertApiError(ErrorCode.RESOURCE_NOT_FOUND, () -> moderation.get(comment.id()));
    }

    @Test
    void whatCannotBeReported() {
        Long newsId = news(true);
        User author = data.player();
        Comment own = post(author, newsId, "Le mien");
        assertApiError(ErrorCode.COMMUNITY_COMMENT_INVALID, () -> report(author, own));
        moderation.postOfficial(admin.getId(), TargetType.NEWS, newsId, "Officiel", null, true);
        Comment official = thread(author, newsId).get(0);
        assertApiError(ErrorCode.COMMUNITY_COMMENT_INVALID, () -> report(author, official));
    }

    @Test
    void aBannedWordSendsTheCommentToValidation() {
        bannedWords.add(admin.getId(), "Zoukoutapé");
        assertApiError(ErrorCode.SETTING_INVALID, () -> bannedWords.add(admin.getId(), "ZOUKOUTAPE"));
        Long newsId = news(true);
        User author = data.player();
        User other = data.player();

        Comment pending = post(author, newsId, "Espece de ZOUKOUTAPE!");
        assertThat(pending.status()).isEqualTo(CommentStatus.PENDING);
        assertThat(thread(other, newsId)).isEmpty();
        assertThat(moderation.get(pending.id()).moderationNote()).contains("Zoukoutap");
        // Corrige par son auteur : toujours au staff de valider.
        assertThat(community.edit(author.getId(), pending.id(), "Bonjour").status()).isEqualTo(CommentStatus.PENDING);
        moderation.show(admin.getId(), pending.id(), null);
        assertThat(thread(other, newsId)).hasSize(1);

        // Mots entiers seulement ; ajoute en modifiant, le mot renvoie en validation.
        Comment clean = post(author, newsId, "Les zoukoutapettes");
        assertThat(clean.status()).isEqualTo(CommentStatus.VISIBLE);
        assertThat(community.edit(author.getId(), clean.id(), "zoukoutape").status()).isEqualTo(CommentStatus.PENDING);

        bannedWords.list().forEach(w -> bannedWords.remove(admin.getId(), w.id()));
        assertThat(post(author, newsId, "zoukoutape").status()).isEqualTo(CommentStatus.VISIBLE);
    }

    @Test
    void moderatorsModerateButOnlyAdminsChangeTheSettings() throws Exception {
        User moderator = data.moderator();
        String token = "Bearer " + jwtService.generateAccessToken(userRepository.findById(moderator.getId()).orElseThrow());
        mvc.perform(get("/api/admin/community/comments").header("Authorization", token))
                .andExpect(status().isOk());
        mvc.perform(put("/api/admin/community/settings").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\": false}"))
                .andExpect(status().isForbidden());

        mvc.perform(get("/api/admin/community/banned-words").header("Authorization", token))
                .andExpect(status().isOk());
        mvc.perform(MockMvcRequestBuilders.post("/api/admin/community/banned-words").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"word\": \"test\"}"))
                .andExpect(status().isForbidden());

        String player = "Bearer " + jwtService.generateAccessToken(userRepository.findById(data.player().getId()).orElseThrow());
        mvc.perform(get("/api/admin/community/comments").header("Authorization", player))
                .andExpect(status().isForbidden());
    }

    // --- Etape 3 : notifications --------------------------------------------------

    /** Notifications d'un type (titre, corps), les plus recentes d'abord. */
    private List<Map<String, Object>> notes(User user, String type) {
        return jdbc.queryForList("SELECT id, title, body, read_at FROM notifications WHERE user_id = ? AND type = ? "
                + "ORDER BY id DESC", user.getId(), type);
    }

    @Test
    void aReplyNotifiesTheAuthorButNotHimself() throws Exception {
        Long newsId = news(true);
        User author = data.player();
        User friend = data.player();
        Comment root = post(author, newsId, "Super nouvelle");

        community.post(author.getId(), TargetType.NEWS, newsId, "Je me reponds", root.id());
        community.post(friend.getId(), TargetType.NEWS, newsId, "Tout a fait d'accord", root.id());
        moderation.postOfficial(admin.getId(), TargetType.NEWS, newsId, "Merci !", root.id(), false);

        eventually(() -> assertThat(notes(author, "COMMENT_REPLY")).extracting(n -> (String) n.get("title"))
                .containsExactly("L'equipe RAF vous a repondu", friend.getFirstName() + " "
                        + friend.getLastName().substring(0, 1).toUpperCase() + ". vous a repondu"));
        assertThat(notes(friend, "COMMENT_REPLY")).isEmpty();
    }

    @Test
    void likesAreGroupedInOneUnreadNotification() throws Exception {
        Long newsId = news(true);
        User author = data.player();
        Comment comment = post(author, newsId, "A aimer");
        User first = data.player();
        community.likeComment(author.getId(), comment.id(), true);
        community.likeComment(first.getId(), comment.id(), true);
        eventually(() -> assertThat(notes(author, "COMMENT_LIKES")).hasSize(1));

        community.likeComment(data.player().getId(), comment.id(), true);
        User third = data.player();
        community.likeComment(third.getId(), comment.id(), true);
        eventually(() -> assertThat(notes(author, "COMMENT_LIKES")).singleElement()
                .satisfies(n -> assertThat((String) n.get("title"))
                        .startsWith(third.getFirstName()).endsWith("et 2 autres personnes aiment votre commentaire")));

        // Lue : le like suivant cree une nouvelle notification.
        jdbc.update("UPDATE notifications SET read_at = NOW(6) WHERE user_id = ?", author.getId());
        community.likeComment(data.player().getId(), comment.id(), true);
        eventually(() -> assertThat(notes(author, "COMMENT_LIKES")).hasSize(2));
    }

    @Test
    void hidingAndBanningNotifyThePlayer() throws Exception {
        Long newsId = news(true);
        User author = data.player();
        Comment comment = post(author, newsId, "Un commentaire limite");

        moderation.hide(admin.getId(), comment.id(), "Hors sujet");
        moderation.ban(admin.getId(), author.getId(), new BanRequest(null, "Recidive"));

        eventually(() -> assertThat(notes(author, "COMMENT_MODERATION")).extracting(n -> (String) n.get("body"))
                .anyMatch(body -> body.contains("masque") && body.contains("Hors sujet"))
                .anyMatch(body -> body.contains("definitivement") && body.contains("Recidive")));
    }
}
