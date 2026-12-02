package com.raikiservice.raf.community;

import java.util.List;
import java.util.Map;

import com.raikiservice.raf.auth.domain.User;
import com.raikiservice.raf.auth.repository.UserRepository;
import com.raikiservice.raf.auth.security.JwtService;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.community.service.CommentStatus;
import com.raikiservice.raf.community.service.CommentsState;
import com.raikiservice.raf.community.service.CommunityModerationService;
import com.raikiservice.raf.community.service.CommunityService;
import com.raikiservice.raf.community.service.CommunitySettingsService;
import com.raikiservice.raf.community.service.CommunitySettingsService.Settings;
import com.raikiservice.raf.community.service.CommunitySettingsService.TypeSettings;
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
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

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
    @Autowired private NewsService newsService;
    @Autowired private UserRepository userRepository;
    @Autowired private JwtService jwtService;
    @Autowired private MockMvc mvc;

    private User admin;

    /** Reglages partages par tous les tests : chacun repart d'un etat connu, sans limite de debit. */
    @BeforeEach
    void openEverything() {
        admin = data.admin();
        settings.update(admin.getId(), new Settings(true,
                Map.of(TargetType.NEWS, new TypeSettings(true, true), TargetType.QUIZ, new TypeSettings(true, true)),
                500, 0, 1000));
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
        settings.update(admin.getId(), new Settings(false, null, null, null, null));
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
        settings.update(admin.getId(), new Settings(null, null, 20, 60, null));
        assertApiError(ErrorCode.COMMUNITY_COMMENT_INVALID, () -> post(player, newsId, "x".repeat(21)));
        assertApiError(ErrorCode.COMMUNITY_COMMENT_INVALID, () -> post(player, newsId, "   "));
        post(player, newsId, "Court");
        assertApiError(ErrorCode.COMMUNITY_TOO_FAST, () -> post(player, newsId, "Encore"));

        settings.update(admin.getId(), new Settings(null, null, null, 0, 2));
        post(player, newsId, "Deux");
        assertApiError(ErrorCode.COMMUNITY_DAILY_LIMIT, () -> post(player, newsId, "Trois"));
    }

    @Test
    void aTypeCanBeClosedOnItsOwn() {
        Long newsId = news(true);
        Long quizId = data.soloQuiz(data.categoryWithQuestions(30), 3);
        User player = data.player();
        settings.update(admin.getId(), new Settings(null,
                Map.of(TargetType.QUIZ, new TypeSettings(false, true)), null, null, null));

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

    @Test
    void moderatorsModerateButOnlyAdminsChangeTheSettings() throws Exception {
        User moderator = data.moderator();
        String token = "Bearer " + jwtService.generateAccessToken(userRepository.findById(moderator.getId()).orElseThrow());
        mvc.perform(get("/api/admin/community/comments").header("Authorization", token))
                .andExpect(status().isOk());
        mvc.perform(put("/api/admin/community/settings").header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\": false}"))
                .andExpect(status().isForbidden());

        String player = "Bearer " + jwtService.generateAccessToken(userRepository.findById(data.player().getId()).orElseThrow());
        mvc.perform(get("/api/admin/community/comments").header("Authorization", player))
                .andExpect(status().isForbidden());
    }
}
