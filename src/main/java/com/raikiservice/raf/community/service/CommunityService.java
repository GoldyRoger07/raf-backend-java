package com.raikiservice.raf.community.service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import com.raikiservice.raf.auth.domain.User;
import com.raikiservice.raf.auth.repository.UserRepository;
import com.raikiservice.raf.common.audit.AuditService;
import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.community.web.dto.CommunityDtos.Comment;
import com.raikiservice.raf.community.web.dto.CommunityDtos.CommentBlock;
import com.raikiservice.raf.community.web.dto.CommunityDtos.LikeState;
import com.raikiservice.raf.community.web.dto.CommunityDtos.Summary;
import com.raikiservice.raf.quiz.domain.Quiz;
import com.raikiservice.raf.quiz.domain.QuizStatus;
import com.raikiservice.raf.quiz.repository.QuizRepository;
import com.raikiservice.raf.quiz.service.QuizAccess;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Likes et commentaires des joueurs sur les actualites et les quiz.
 *
 * <p>Le plus restrictif l'emporte : interrupteur general, puis type, puis element
 * (community_targets), puis joueur (community_bans, pour commenter seulement).
 *
 * <p>Un joueur voit les commentaires visibles, plus les siens en attente ou masques
 * (avec leur etat). Reponses sur un seul niveau : on repond a un commentaire principal.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CommunityService {

    static final ZoneId DAY_ZONE = ZoneId.of("America/Port-au-Prince");
    /** Reponses montrees sous chaque commentaire principal ; les autres se chargent a la demande. */
    static final int REPLY_PREVIEW = 3;
    public static final String OFFICIAL_NAME = "RAF";
    static final String DELETED_ACCOUNT_NAME = "Compte supprime";

    private final JdbcTemplate jdbc;
    private final CommunitySettingsService settings;
    private final BannedWordsService bannedWords;
    private final AuditService auditService;
    private final QuizRepository quizRepository;
    private final QuizAccess quizAccess;
    private final UserRepository userRepository;
    private final CommunityNotifier notifier;
    private final com.raikiservice.raf.subscription.service.SubscriptionService subscriptionService;

    // --- Etat d'un element --------------------------------------------------------

    @Transactional(readOnly = true)
    public Summary summary(Long userId, TargetType type, Long targetId) {
        assertVisible(userId, type, targetId);
        return summaries(userId, type, List.of(targetId)).get(0);
    }

    /**
     * Etat de plusieurs elements d'un coup (fil d'actualite, liste de quiz). Les elements
     * invisibles pour ce joueur sont ignores.
     */
    @Transactional(readOnly = true)
    public List<Summary> summaries(Long userId, TargetType type, Collection<Long> ids) {
        Set<Long> wanted = new LinkedHashSet<>(ids);
        wanted.removeIf(id -> id == null || !isVisible(userId, type, id));
        if (wanted.isEmpty()) {
            return List.of();
        }
        boolean typeComments = settings.commentsOpen(type);
        boolean typeLikes = settings.likesOpen(type);
        Map<Long, TargetRow> targets = targetRows(type, wanted);
        Map<Long, Long> likes = counts("SELECT target_id, COUNT(*) FROM community_likes WHERE target_type = ? AND target_id IN (%s) GROUP BY target_id", type, wanted);
        Map<Long, Long> comments = counts("SELECT target_id, COUNT(*) FROM community_comments c WHERE target_type = ? AND target_id IN (%s) AND status = 'VISIBLE' AND (parent_id IS NULL OR EXISTS (SELECT 1 FROM community_comments p WHERE p.id = c.parent_id AND p.status = 'VISIBLE')) GROUP BY target_id", type, wanted);
        Set<Long> liked = userId == null ? Set.of() : new HashSet<>(jdbc.queryForList(
                "SELECT target_id FROM community_likes WHERE target_type = ? AND user_id = ? AND target_id IN ("
                        + placeholders(wanted.size()) + ")",
                Long.class, args(type.name(), userId, wanted)));
        Optional<Instant[]> ban = userId == null ? Optional.empty() : activeBan(userId);
        boolean verified = userId != null && contactVerified(userId);

        List<Summary> result = new ArrayList<>();
        for (Long id : wanted) {
            TargetRow row = targets.getOrDefault(id, TargetRow.DEFAULT);
            boolean likesEnabled = typeLikes && row.likesEnabled();
            CommentsState state = !typeComments ? CommentsState.CLOSED : row.state();
            CommentBlock block = state == CommentsState.CLOSED ? CommentBlock.CLOSED
                    : state == CommentsState.LOCKED ? CommentBlock.LOCKED
                    : ban.isPresent() ? CommentBlock.BANNED
                    : !verified ? CommentBlock.CONTACT_UNVERIFIED
                    : null;
            result.add(new Summary(type, id, likesEnabled, likes.getOrDefault(id, 0L), liked.contains(id),
                    state, state == CommentsState.CLOSED ? 0 : comments.getOrDefault(id, 0L), block,
                    ban.map(b -> b[0]).orElse(null), settings.maxLength()));
        }
        return result;
    }

    // --- Likes ------------------------------------------------------------------

    @Transactional
    public Summary like(Long userId, TargetType type, Long targetId, boolean on) {
        assertVisible(userId, type, targetId);
        if (!settings.likesOpen(type) || !targetRow(type, targetId).likesEnabled()) {
            throw new ApiException(ErrorCode.COMMUNITY_LIKES_CLOSED);
        }
        toggleLike(userId, type, targetId, on);
        return summaries(userId, type, List.of(targetId)).get(0);
    }

    @Transactional
    public LikeState likeComment(Long userId, Long commentId, boolean on) {
        CommentRow comment = visibleComment(userId, commentId);
        if (comment.status() != CommentStatus.VISIBLE) {
            throw new ApiException(ErrorCode.COMMUNITY_COMMENT_INVALID);
        }
        if (!settings.likesOpen(comment.targetType()) || !targetRow(comment.targetType(), comment.targetId()).likesEnabled()) {
            throw new ApiException(ErrorCode.COMMUNITY_LIKES_CLOSED);
        }
        if (toggleLike(userId, TargetType.COMMENT, commentId, on)) {
            notifier.liked(commentId, userId);
        }
        return new LikeState(likeCount(TargetType.COMMENT, commentId), on);
    }

    /** @return vrai si un nouveau « j'aime » vient d'etre ajoute */
    private boolean toggleLike(Long userId, TargetType type, Long targetId, boolean on) {
        if (on) {
            try {
                jdbc.update("INSERT INTO community_likes (target_type, target_id, user_id, created_at) VALUES (?, ?, ?, ?)",
                        type.name(), targetId, userId, Timestamp.from(Instant.now()));
                return true;
            } catch (DuplicateKeyException alreadyLiked) {
                // Double clic : deja aime, rien a faire.
                return false;
            }
        } else {
            jdbc.update("DELETE FROM community_likes WHERE target_type = ? AND target_id = ? AND user_id = ?",
                    type.name(), targetId, userId);
            return false;
        }
    }

    // --- Lecture des commentaires -------------------------------------------------

    /** Commentaires principaux : epingles d'abord, puis du plus recent au plus ancien. */
    @Transactional(readOnly = true)
    public Page<Comment> comments(Long userId, TargetType type, Long targetId, Pageable pageable) {
        assertVisible(userId, type, targetId);
        if (effectiveState(type, targetId) == CommentsState.CLOSED) {
            return Page.empty(pageable);
        }
        String where = " WHERE c.target_type = ? AND c.target_id = ? AND c.parent_id IS NULL AND " + readable("c");
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM community_comments c" + where, Long.class,
                type.name(), targetId, userId);
        List<CommentRow> rows = jdbc.query(SELECT + where
                        + " ORDER BY c.pinned DESC, c.created_at DESC, c.id DESC LIMIT ? OFFSET ?",
                (rs, n) -> row(rs), type.name(), targetId, userId, pageable.getPageSize(), pageable.getOffset());
        return new PageImpl<>(toComments(userId, rows, true), pageable, total == null ? 0 : total);
    }

    /** Reponses a un commentaire principal, de la plus ancienne a la plus recente. */
    @Transactional(readOnly = true)
    public Page<Comment> replies(Long userId, Long commentId, Pageable pageable) {
        CommentRow parent = visibleComment(userId, commentId);
        if (parent.parentId() != null) {
            throw new ApiException(ErrorCode.COMMUNITY_COMMENT_INVALID);
        }
        String where = " WHERE c.parent_id = ? AND " + readable("c");
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM community_comments c" + where, Long.class,
                commentId, userId);
        List<CommentRow> rows = jdbc.query(SELECT + where + " ORDER BY c.created_at ASC, c.id ASC LIMIT ? OFFSET ?",
                (rs, n) -> row(rs), commentId, userId, pageable.getPageSize(), pageable.getOffset());
        return new PageImpl<>(toComments(userId, rows, false), pageable, total == null ? 0 : total);
    }

    // --- Ecriture ---------------------------------------------------------------

    @Transactional
    public Comment post(Long userId, TargetType type, Long targetId, String rawBody, Long parentId) {
        assertVisible(userId, type, targetId);
        assertWritable(type, targetId);
        User user = userRepository.findById(userId).orElseThrow(() -> ApiException.notFound("Compte"));
        assertMayComment(user);
        String body = cleanBody(rawBody);
        if (parentId != null) {
            CommentRow parent = visibleComment(userId, parentId);
            if (parent.targetType() != type || !parent.targetId().equals(targetId)) {
                throw new ApiException(ErrorCode.COMMUNITY_COMMENT_INVALID);
            }
            if (parent.parentId() != null) {
                throw new ApiException(ErrorCode.COMMUNITY_COMMENT_INVALID,
                        "On ne repond pas a une reponse : reponds au commentaire principal.");
            }
            if (parent.status() != CommentStatus.VISIBLE) {
                throw new ApiException(ErrorCode.COMMUNITY_COMMENT_INVALID);
            }
        }
        assertRate(userId);
        Optional<String> banned = bannedWords.find(body);
        Long id = insert(type, targetId, parentId, userId, body,
                banned.isPresent() ? CommentStatus.PENDING : CommentStatus.VISIBLE, false, false);
        banned.ifPresent(word -> noteBannedWord(id, word));
        notifier.replied(id);
        log.info("Commentaire {} du joueur {} sur {} {}", id, userId, type, targetId);
        return comment(userId, id);
    }

    @Transactional
    public Comment edit(Long userId, Long commentId, String rawBody) {
        CommentRow comment = ownComment(userId, commentId);
        if (comment.status() != CommentStatus.VISIBLE && comment.status() != CommentStatus.PENDING) {
            throw new ApiException(ErrorCode.COMMUNITY_COMMENT_INVALID);
        }
        assertWritable(comment.targetType(), comment.targetId());
        assertMayComment(userRepository.findById(userId).orElseThrow(() -> ApiException.notFound("Compte")));
        String body = cleanBody(rawBody);
        if (body.equals(comment.body())) {
            return comment(userId, commentId);
        }
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("UPDATE community_comments SET body = ?, edited_at = ?, updated_at = ? WHERE id = ?",
                body, now, now, commentId);
        // Un mot interdit ajoute apres coup renvoie en validation ; un commentaire deja en
        // attente y reste, meme corrige : c'est au staff de le valider.
        bannedWords.find(body).ifPresent(word -> {
            jdbc.update("UPDATE community_comments SET status = 'PENDING', pinned = FALSE WHERE id = ?", commentId);
            noteBannedWord(commentId, word);
        });
        return comment(userId, commentId);
    }

    /** Pour le staff : pourquoi ce commentaire attend. */
    private void noteBannedWord(Long commentId, String word) {
        jdbc.update("""
                UPDATE community_comments SET moderation_note = ?, moderated_by_id = NULL, moderated_at = NULL
                WHERE id = ?
                """, "Mot interdit : " + word, commentId);
    }

    /** Retire par son auteur : n'apparait plus, ni lui ni ses reponses. */
    @Transactional
    public void delete(Long userId, Long commentId) {
        CommentRow comment = ownComment(userId, commentId);
        if (comment.status() == CommentStatus.DELETED) {
            return;
        }
        jdbc.update("UPDATE community_comments SET status = 'DELETED', pinned = FALSE, updated_at = ? WHERE id = ?",
                Timestamp.from(Instant.now()), commentId);
        resolveReports(commentId, null);
    }

    // --- Signalements -------------------------------------------------------------

    /**
     * Signale un commentaire au staff, une seule fois par joueur. Au seuil regle, il est
     * masque en attendant la decision du staff.
     */
    @Transactional
    public void report(Long userId, Long commentId, ReportReason reason, String details) {
        if (!contactVerified(userId)) {
            throw new ApiException(ErrorCode.COMMUNITY_CONTACT_UNVERIFIED,
                    "Confirme ton email ou ton telephone pour pouvoir signaler.");
        }
        // Verrou : deux signalements simultanes sont comptes l'un apres l'autre.
        jdbc.queryForList("SELECT id FROM community_comments WHERE id = ? FOR UPDATE", Long.class, commentId);
        CommentRow comment = visibleComment(userId, commentId);
        if (comment.official() || comment.userId().equals(userId) || comment.status() != CommentStatus.VISIBLE) {
            throw new ApiException(ErrorCode.COMMUNITY_COMMENT_INVALID, "Ce commentaire ne peut pas etre signale.");
        }
        Timestamp now = Timestamp.from(Instant.now());
        try {
            jdbc.update("""
                    INSERT INTO community_reports (comment_id, user_id, reason, details, created_at)
                    VALUES (?, ?, ?, ?, ?)
                    """, commentId, userId, reason.name(),
                    details == null || details.isBlank() ? null : details.strip(), now);
        } catch (DuplicateKeyException alreadyReported) {
            return;
        }
        int threshold = settings.reportThreshold();
        Long open = jdbc.queryForObject(
                "SELECT COUNT(*) FROM community_reports WHERE comment_id = ? AND resolved_at IS NULL",
                Long.class, commentId);
        if (threshold > 0 && open != null && open >= threshold) {
            jdbc.update("""
                    UPDATE community_comments SET status = 'HIDDEN', pinned = FALSE, moderated_by_id = NULL,
                           moderated_at = ?, moderation_note = ?, updated_at = ?
                    WHERE id = ?
                    """, now, "Masque automatiquement : " + open + " signalement(s)", now, commentId);
            auditService.record(null, "COMMENT_AUTO_HIDDEN", "Comment", String.valueOf(commentId), "VISIBLE",
                    open + " signalement(s)");
            notifier.hidden(commentId, "signale par plusieurs joueurs, en attente de verification");
        }
    }

    /** Decision prise (ou commentaire retire) : ses signalements ouverts sont clos. */
    int resolveReports(Long commentId, Long actorId) {
        return jdbc.update("""
                UPDATE community_reports SET resolved_at = ?, resolved_by_id = ?
                WHERE comment_id = ? AND resolved_at IS NULL
                """, Timestamp.from(Instant.now()), actorId, commentId);
    }

    // --- Regles -----------------------------------------------------------------

    /** Element inexistant ou invisible pour ce joueur : 404, comme s'il n'existait pas. */
    void assertVisible(Long userId, TargetType type, Long targetId) {
        if (!isVisible(userId, type, targetId)) {
            throw ApiException.notFound("Contenu");
        }
    }

    boolean isVisible(Long userId, TargetType type, Long targetId) {
        return switch (type) {
            case NEWS -> {
                Long count = jdbc.queryForObject("SELECT COUNT(*) FROM news_posts WHERE id = ? AND published = TRUE",
                        Long.class, targetId);
                yield count != null && count > 0;
            }
            case QUIZ -> {
                Optional<Quiz> quiz = quizRepository.findById(targetId);
                if (quiz.isEmpty() || quiz.get().getStatus() == QuizStatus.DRAFT) {
                    yield false;
                }
                try {
                    quizAccess.assertVisible(quiz.get(), userId);
                    yield true;
                } catch (ApiException hidden) {
                    yield false;
                }
            }
            case COMMENT -> false;
        };
    }

    CommentsState effectiveState(TargetType type, Long targetId) {
        return settings.commentsOpen(type) ? targetRow(type, targetId).state() : CommentsState.CLOSED;
    }

    private void assertWritable(TargetType type, Long targetId) {
        CommentsState state = effectiveState(type, targetId);
        if (state == CommentsState.CLOSED) {
            throw new ApiException(ErrorCode.COMMUNITY_COMMENTS_CLOSED);
        }
        if (state == CommentsState.LOCKED) {
            throw new ApiException(ErrorCode.COMMUNITY_COMMENTS_LOCKED);
        }
    }

    private void assertMayComment(User user) {
        if (user.getEmailVerifiedAt() == null && user.getPhoneVerifiedAt() == null) {
            throw new ApiException(ErrorCode.COMMUNITY_CONTACT_UNVERIFIED);
        }
        Optional<Instant[]> ban = activeBan(user.getId());
        if (ban.isPresent()) {
            Instant until = ban.get()[0];
            if (until == null) {
                throw new ApiException(ErrorCode.COMMUNITY_BANNED);
            }
            throw new ApiException(ErrorCode.COMMUNITY_BANNED, "Tu ne peux pas commenter jusqu'au "
                    + java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
                            .format(until.atZone(DAY_ZONE)) + ".");
        }
    }

    private void assertRate(Long userId) {
        int interval = settings.minIntervalSeconds();
        Instant now = Instant.now();
        if (interval > 0) {
            Long recent = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM community_comments
                    WHERE user_id = ? AND official = FALSE AND created_at > ?
                    """, Long.class, userId, Timestamp.from(now.minusSeconds(interval)));
            if (recent != null && recent > 0) {
                throw new ApiException(ErrorCode.COMMUNITY_TOO_FAST);
            }
        }
        ZonedDateTime dayStart = LocalDate.now(DAY_ZONE).atStartOfDay(DAY_ZONE);
        Long today = jdbc.queryForObject("""
                SELECT COUNT(*) FROM community_comments
                WHERE user_id = ? AND official = FALSE AND created_at >= ?
                """, Long.class, userId, Timestamp.from(dayStart.toInstant()));
        if (today != null && today >= settings.dailyLimit()) {
            throw new ApiException(ErrorCode.COMMUNITY_DAILY_LIMIT);
        }
    }

    String cleanBody(String raw) {
        String body = raw == null ? "" : raw.strip().replaceAll("\\n{3,}", "\n\n");
        if (body.isEmpty()) {
            throw new ApiException(ErrorCode.COMMUNITY_COMMENT_INVALID, "Le commentaire est vide.");
        }
        int max = settings.maxLength();
        if (body.codePointCount(0, body.length()) > max) {
            throw new ApiException(ErrorCode.COMMUNITY_COMMENT_INVALID,
                    "Un commentaire fait au plus " + max + " caracteres.");
        }
        return body;
    }

    /** [fin] de l'interdiction en cours (fin null = definitive), ou vide. */
    Optional<Instant[]> activeBan(Long userId) {
        return jdbc.query("SELECT until FROM community_bans WHERE user_id = ? AND (until IS NULL OR until > ?)",
                (rs, n) -> new Instant[] {instant(rs, "until")}, userId, Timestamp.from(Instant.now()))
                .stream().findFirst();
    }

    private boolean contactVerified(Long userId) {
        return userRepository.findById(userId)
                .map(u -> u.getEmailVerifiedAt() != null || u.getPhoneVerifiedAt() != null)
                .orElse(false);
    }

    // --- Acces aux donnees --------------------------------------------------------

    static final String SELECT = """
            SELECT c.id, c.target_type, c.target_id, c.parent_id, c.user_id, c.body, c.status, c.official,
                   c.pinned, c.edited_at, c.created_at, u.first_name, u.last_name, u.deleted_at
            FROM community_comments c
            JOIN users u ON u.id = c.user_id
            """;

    /**
     * Lisible par le joueur (parametre suivant : son id) : visible, ou a lui et en attente
     * ou masque. Une reponse disparait avec son commentaire principal.
     */
    private static String readable(String alias) {
        return "(" + alias + ".status = 'VISIBLE' OR (" + alias + ".user_id = ? AND " + alias
                + ".status IN ('PENDING', 'HIDDEN')))"
                + " AND (" + alias + ".parent_id IS NULL OR EXISTS (SELECT 1 FROM community_comments pp WHERE pp.id = "
                + alias + ".parent_id AND pp.status <> 'DELETED'))";
    }

    record CommentRow(Long id, TargetType targetType, Long targetId, Long parentId, Long userId, String body,
            CommentStatus status, boolean official, boolean pinned, Instant editedAt, Instant createdAt,
            String author) {
    }

    static CommentRow row(ResultSet rs) throws SQLException {
        boolean official = rs.getBoolean("official");
        return new CommentRow(rs.getLong("id"), TargetType.valueOf(rs.getString("target_type")),
                rs.getLong("target_id"), rs.getObject("parent_id", Long.class), rs.getLong("user_id"),
                rs.getString("body"), CommentStatus.valueOf(rs.getString("status")), official,
                rs.getBoolean("pinned"), instant(rs, "edited_at"), instant(rs, "created_at"),
                official ? OFFICIAL_NAME
                        : rs.getTimestamp("deleted_at") != null ? DELETED_ACCOUNT_NAME
                        : displayName(rs.getString("first_name"), rs.getString("last_name")));
    }

    /** « Jean D. » : prenom et initiale du nom. */
    public static String displayName(String firstName, String lastName) {
        String first = firstName == null ? "" : firstName.strip();
        String last = lastName == null ? "" : lastName.strip();
        String initial = last.isEmpty() ? "" : " " + last.substring(0, last.offsetByCodePoints(0, 1)).toUpperCase() + ".";
        String name = (first + initial).strip();
        return name.isEmpty() ? "Joueur" : name;
    }

    /** Commentaire lisible par ce joueur, sur un element qu'il voit. */
    private CommentRow visibleComment(Long userId, Long commentId) {
        CommentRow comment = jdbc.query(SELECT + " WHERE c.id = ? AND " + readable("c"), (rs, n) -> row(rs),
                commentId, userId).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("Commentaire"));
        if (comment.targetType() == TargetType.COMMENT || !isVisible(userId, comment.targetType(), comment.targetId())
                || effectiveState(comment.targetType(), comment.targetId()) == CommentsState.CLOSED) {
            throw ApiException.notFound("Commentaire");
        }
        return comment;
    }

    private CommentRow ownComment(Long userId, Long commentId) {
        CommentRow comment = jdbc.query(SELECT + " WHERE c.id = ?", (rs, n) -> row(rs), commentId).stream()
                .findFirst().orElseThrow(() -> ApiException.notFound("Commentaire"));
        if (!comment.userId().equals(userId) || comment.official()) {
            throw new ApiException(ErrorCode.ACCESS_DENIED, "Ce n'est pas ton commentaire.");
        }
        return comment;
    }

    private Comment comment(Long userId, Long id) {
        CommentRow row = jdbc.query(SELECT + " WHERE c.id = ?", (rs, n) -> row(rs), id).get(0);
        return toComments(userId, List.of(row), false).get(0);
    }

    private List<Comment> toComments(Long userId, List<CommentRow> rows, boolean withReplies) {
        if (rows.isEmpty()) {
            return List.of();
        }
        Set<Long> ids = rows.stream().map(CommentRow::id).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Long, List<CommentRow>> previews = new HashMap<>();
        Map<Long, Long> replyCounts = new HashMap<>();
        if (withReplies) {
            List<Object> replyArgs = new ArrayList<>(ids);
            replyArgs.add(userId);
            List<CommentRow> replies = jdbc.query(SELECT + " WHERE c.parent_id IN (" + placeholders(ids.size()) + ") AND "
                    + readable("c") + " ORDER BY c.created_at ASC, c.id ASC", (rs, n) -> row(rs), replyArgs.toArray());
            for (CommentRow reply : replies) {
                replyCounts.merge(reply.parentId(), 1L, Long::sum);
                List<CommentRow> preview = previews.computeIfAbsent(reply.parentId(), k -> new ArrayList<>());
                if (preview.size() < REPLY_PREVIEW) {
                    preview.add(reply);
                }
            }
            previews.values().forEach(list -> list.forEach(r -> ids.add(r.id())));
        }
        Map<Long, Long> likes = counts("SELECT target_id, COUNT(*) FROM community_likes WHERE target_type = ? AND target_id IN (%s) GROUP BY target_id",
                TargetType.COMMENT, ids);
        Set<Long> liked = userId == null ? Set.of() : new HashSet<>(jdbc.queryForList(
                "SELECT target_id FROM community_likes WHERE target_type = 'COMMENT' AND user_id = ? AND target_id IN ("
                        + placeholders(ids.size()) + ")", Long.class, args(userId, ids)));
        Set<Long> reported = userId == null ? Set.of() : new HashSet<>(jdbc.queryForList(
                "SELECT comment_id FROM community_reports WHERE user_id = ? AND comment_id IN ("
                        + placeholders(ids.size()) + ")", Long.class, args(userId, ids)));
        // Badge du plan payant des auteurs (mode abonnement seulement).
        List<Long> authors = new ArrayList<>();
        rows.forEach(r -> authors.add(r.userId()));
        previews.values().forEach(list -> list.forEach(r -> authors.add(r.userId())));
        Map<Long, String> plans = subscriptionService.paidPlans(authors);
        List<Comment> result = new ArrayList<>();
        for (CommentRow row : rows) {
            List<Comment> replies = null;
            if (withReplies) {
                replies = previews.getOrDefault(row.id(), List.of()).stream()
                        .map(r -> toComment(userId, r, likes, liked, reported, 0, null, plans)).toList();
            }
            result.add(toComment(userId, row, likes, liked, reported, replyCounts.getOrDefault(row.id(), 0L), replies,
                    plans));
        }
        return result;
    }

    private static Comment toComment(Long userId, CommentRow row, Map<Long, Long> likes, Set<Long> liked,
            Set<Long> reported, long replyCount, List<Comment> replies, Map<Long, String> plans) {
        return new Comment(row.id(), row.parentId(), row.author(), row.official(),
                !row.official() && row.userId().equals(userId), row.body(), row.status(), row.pinned(),
                row.editedAt() != null, row.createdAt(), likes.getOrDefault(row.id(), 0L), liked.contains(row.id()),
                replyCount, reported.contains(row.id()), replies, row.official() ? null : plans.get(row.userId()));
    }

    Long insert(TargetType type, Long targetId, Long parentId, Long userId, String body, CommentStatus status,
            boolean official, boolean pinned) {
        Timestamp now = Timestamp.from(Instant.now());
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO community_comments (target_type, target_id, parent_id, user_id, body, status,
                                                    official, pinned, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, new String[] {"id"});
            statement.setString(1, type.name());
            statement.setLong(2, targetId);
            statement.setObject(3, parentId);
            statement.setLong(4, userId);
            statement.setString(5, body);
            statement.setString(6, status.name());
            statement.setBoolean(7, official);
            statement.setBoolean(8, pinned);
            statement.setTimestamp(9, now);
            statement.setTimestamp(10, now);
            return statement;
        }, key);
        return key.getKey().longValue();
    }

    record TargetRow(CommentsState state, boolean likesEnabled) {
        static final TargetRow DEFAULT = new TargetRow(CommentsState.OPEN, true);
    }

    TargetRow targetRow(TargetType type, Long targetId) {
        return targetRows(type, Set.of(targetId)).getOrDefault(targetId, TargetRow.DEFAULT);
    }

    private Map<Long, TargetRow> targetRows(TargetType type, Collection<Long> ids) {
        Map<Long, TargetRow> rows = new HashMap<>();
        jdbc.query("SELECT target_id, comments_state, likes_enabled FROM community_targets WHERE target_type = ? AND target_id IN ("
                + placeholders(ids.size()) + ")", rs -> {
                    rows.put(rs.getLong("target_id"), new TargetRow(CommentsState.valueOf(rs.getString("comments_state")),
                            rs.getBoolean("likes_enabled")));
                }, args(type.name(), ids));
        return rows;
    }

    long likeCount(TargetType type, Long targetId) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM community_likes WHERE target_type = ? AND target_id = ?",
                Long.class, type.name(), targetId);
        return count == null ? 0 : count;
    }

    Map<Long, Long> counts(String sql, TargetType type, Collection<Long> ids) {
        Map<Long, Long> result = new HashMap<>();
        if (ids.isEmpty()) {
            return result;
        }
        jdbc.query(String.format(sql, placeholders(ids.size())), rs -> {
            result.put(rs.getLong(1), rs.getLong(2));
        }, args(type.name(), ids));
        return result;
    }

    static String placeholders(int count) {
        return String.join(", ", java.util.Collections.nCopies(Math.max(1, count), "?"));
    }

    static Object[] args(Object first, Collection<Long> ids) {
        List<Object> all = new ArrayList<>();
        all.add(first);
        all.addAll(ids);
        return all.toArray();
    }

    static Object[] args(Object first, Object second, Collection<Long> ids) {
        List<Object> all = new ArrayList<>();
        all.add(first);
        all.add(second);
        all.addAll(ids);
        return all.toArray();
    }

    static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
