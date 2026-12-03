package com.raikiservice.raf.community.service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import com.raikiservice.raf.common.audit.AuditService;
import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.common.web.SearchTerms;
import com.raikiservice.raf.community.web.dto.CommunityDtos.AdminComment;
import com.raikiservice.raf.community.web.dto.CommunityDtos.Ban;
import com.raikiservice.raf.community.web.dto.CommunityDtos.BanRequest;
import com.raikiservice.raf.community.web.dto.CommunityDtos.Report;
import com.raikiservice.raf.community.web.dto.CommunityDtos.TargetState;
import com.raikiservice.raf.community.web.dto.CommunityDtos.TargetStateRequest;

import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Moderation des commentaires depuis le back-office (MODERATOR, ADMIN, SUPER_ADMIN) :
 * masquer, reafficher, valider, supprimer, epingler, repondre au nom de RAF, fermer ou
 * verrouiller le fil d'un element, interdire a un joueur de commenter. Tout est trace
 * au journal d'audit.
 */
@Service
@RequiredArgsConstructor
public class CommunityModerationService {

    public static final int BAN_MAX_DAYS = 3650;

    private final JdbcTemplate jdbc;
    private final CommunityService community;
    private final AuditService auditService;
    private final CommunityNotifier notifier;

    // --- File de moderation -------------------------------------------------------

    /** Premier parametre : l'instant present (interdictions en cours). */
    private static final String SELECT = """
            SELECT c.id, c.target_type, c.target_id, c.parent_id, c.user_id, c.body, c.status, c.official,
                   c.pinned, c.edited_at, c.created_at, c.moderated_at, c.moderation_note,
                   u.first_name, u.last_name, u.email, u.deleted_at,
                   m.first_name AS m_first, m.last_name AS m_last,
                   CASE c.target_type
                        WHEN 'NEWS' THEN (SELECT n.title FROM news_posts n WHERE n.id = c.target_id)
                        WHEN 'QUIZ' THEN (SELECT q.title FROM quizzes q WHERE q.id = c.target_id)
                   END AS target_title,
                   (SELECT COUNT(*) FROM community_likes l WHERE l.target_type = 'COMMENT' AND l.target_id = c.id) AS like_count,
                   (SELECT COUNT(*) FROM community_comments r WHERE r.parent_id = c.id AND r.status = 'VISIBLE') AS reply_count,
                   EXISTS (SELECT 1 FROM community_bans b WHERE b.user_id = c.user_id
                           AND (b.until IS NULL OR b.until > ?)) AS author_banned,
                   (SELECT COUNT(*) FROM community_reports rp WHERE rp.comment_id = c.id AND rp.resolved_at IS NULL) AS open_reports
            FROM community_comments c
            JOIN users u ON u.id = c.user_id
            LEFT JOIN users m ON m.id = c.moderated_by_id
            """;

    /**
     * Commentaires, du plus recent au plus ancien. Criteres facultatifs : etat, type et
     * element, auteur, signalements a traiter, recherche dans le texte ou le nom de l'auteur.
     */
    @Transactional(readOnly = true)
    public Page<AdminComment> list(CommentStatus status, TargetType type, Long targetId, Long userId, String query,
            boolean reportedOnly, Pageable pageable) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (status != null) {
            where.append(" AND c.status = ?");
            args.add(status.name());
        }
        if (type != null) {
            where.append(" AND c.target_type = ?");
            args.add(type.name());
        }
        if (targetId != null) {
            where.append(" AND c.target_id = ?");
            args.add(targetId);
        }
        if (userId != null) {
            where.append(" AND c.user_id = ?");
            args.add(userId);
        }
        if (reportedOnly) {
            where.append(" AND EXISTS (SELECT 1 FROM community_reports rp WHERE rp.comment_id = c.id"
                    + " AND rp.resolved_at IS NULL)");
        }
        String term = SearchTerms.contains(query);
        if (term != null) {
            where.append(" AND (LOWER(c.body) LIKE ? OR LOWER(CONCAT(u.first_name, ' ', u.last_name)) LIKE ?"
                    + " OR LOWER(u.email) LIKE ?)");
            args.add(term);
            args.add(term);
            args.add(term);
        }
        Long total = jdbc.queryForObject("SELECT COUNT(*) FROM community_comments c JOIN users u ON u.id = c.user_id"
                + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>();
        pageArgs.add(Timestamp.from(Instant.now()));
        pageArgs.addAll(args);
        pageArgs.add(pageable.getPageSize());
        pageArgs.add(pageable.getOffset());
        List<AdminComment> content = jdbc.query(SELECT + where + " ORDER BY c.created_at DESC, c.id DESC LIMIT ? OFFSET ?",
                (rs, n) -> map(rs), pageArgs.toArray());
        return new PageImpl<>(content, pageable, total == null ? 0 : total);
    }

    @Transactional(readOnly = true)
    public AdminComment get(Long id) {
        return jdbc.query(SELECT + " WHERE c.id = ?", (rs, n) -> map(rs), Timestamp.from(Instant.now()), id).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("Commentaire"));
    }

    // --- Actions sur un commentaire ----------------------------------------------

    /** Masque : l'auteur le voit encore, avec la mention ; les autres non. */
    @Transactional
    public AdminComment hide(Long actorId, Long id, String note) {
        return moderate(actorId, id, CommentStatus.HIDDEN, note, "COMMENT_HIDDEN");
    }

    /** Reaffiche un commentaire masque, ou valide un commentaire en attente. */
    @Transactional
    public AdminComment show(Long actorId, Long id, String note) {
        AdminComment comment = get(id);
        return moderate(actorId, id, CommentStatus.VISIBLE, note,
                comment.status() == CommentStatus.PENDING ? "COMMENT_APPROVED" : "COMMENT_SHOWN");
    }

    private AdminComment moderate(Long actorId, Long id, CommentStatus status, String note, String action) {
        AdminComment comment = get(id);
        if (comment.status() == CommentStatus.DELETED) {
            throw new ApiException(ErrorCode.COMMUNITY_COMMENT_INVALID,
                    "Ce commentaire a ete supprime par son auteur.");
        }
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("""
                UPDATE community_comments SET status = ?, pinned = CASE WHEN ? = 'VISIBLE' THEN pinned ELSE FALSE END,
                       moderated_by_id = ?, moderated_at = ?, moderation_note = ?, updated_at = ?
                WHERE id = ?
                """, status.name(), status.name(), actorId, now, blankToNull(note), now, id);
        community.resolveReports(id, actorId);
        auditService.record(actorId, action, "Comment", String.valueOf(id), comment.status().name(),
                status.name() + (blankToNull(note) == null ? "" : " : " + note.strip()));
        if (status == CommentStatus.HIDDEN && comment.status() != CommentStatus.HIDDEN) {
            notifier.hidden(id, note);
        } else if (status == CommentStatus.VISIBLE && comment.status() == CommentStatus.PENDING) {
            // Reponse en attente (mot interdit) validee : l'auteur du commentaire principal l'apprend maintenant.
            notifier.replied(id);
        }
        return get(id);
    }

    @Transactional
    public AdminComment pin(Long actorId, Long id, boolean pinned) {
        AdminComment comment = get(id);
        if (pinned && (comment.parentId() != null || comment.status() != CommentStatus.VISIBLE)) {
            throw new ApiException(ErrorCode.COMMUNITY_COMMENT_INVALID,
                    "Seul un commentaire principal visible peut etre epingle.");
        }
        jdbc.update("UPDATE community_comments SET pinned = ?, updated_at = ? WHERE id = ?",
                pinned, Timestamp.from(Instant.now()), id);
        auditService.record(actorId, pinned ? "COMMENT_PINNED" : "COMMENT_UNPINNED", "Comment",
                String.valueOf(id), null, null);
        return get(id);
    }

    /** Reponse officielle (badge RAF), publiee aussitot, meme sur un fil verrouille. */
    @Transactional
    public AdminComment postOfficial(Long actorId, TargetType type, Long targetId, String rawBody, Long parentId,
            boolean pinned) {
        if (type == TargetType.COMMENT || !targetExists(type, targetId)) {
            throw ApiException.notFound("Contenu");
        }
        String body = community.cleanBody(rawBody);
        if (parentId != null) {
            AdminComment parent = get(parentId);
            if (parent.targetType() != type || !parent.targetId().equals(targetId) || parent.parentId() != null) {
                throw new ApiException(ErrorCode.COMMUNITY_COMMENT_INVALID,
                        "On repond a un commentaire principal du meme element.");
            }
        }
        Long id = community.insert(type, targetId, parentId, actorId, body, CommentStatus.VISIBLE, true,
                pinned && parentId == null);
        auditService.record(actorId, "COMMENT_OFFICIAL_POSTED", "Comment", String.valueOf(id), null,
                type + " " + targetId);
        notifier.replied(id);
        return get(id);
    }

    /** Suppression par le staff : definitive pour les joueurs, gardee pour l'historique. */
    @Transactional
    public void delete(Long actorId, Long id) {
        AdminComment comment = get(id);
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("""
                UPDATE community_comments SET status = 'DELETED', pinned = FALSE, moderated_by_id = ?,
                       moderated_at = ?, updated_at = ? WHERE id = ?
                """, actorId, now, now, id);
        community.resolveReports(id, actorId);
        auditService.record(actorId, "COMMENT_DELETED", "Comment", String.valueOf(id), comment.status().name(),
                abbreviate(comment.body()));
    }

    // --- Signalements -------------------------------------------------------------

    /** Signalements d'un commentaire, les plus recents d'abord, traites compris. */
    @Transactional(readOnly = true)
    public List<Report> reports(Long commentId) {
        get(commentId);
        return jdbc.query("""
                SELECT r.id, r.user_id, r.reason, r.details, r.created_at, r.resolved_at, u.first_name, u.last_name
                FROM community_reports r JOIN users u ON u.id = r.user_id
                WHERE r.comment_id = ? ORDER BY r.created_at DESC, r.id DESC
                """, (rs, n) -> new Report(rs.getLong("id"), rs.getLong("user_id"),
                        fullName(rs.getString("first_name"), rs.getString("last_name")),
                        ReportReason.valueOf(rs.getString("reason")), rs.getString("details"),
                        CommunityService.instant(rs, "created_at"), CommunityService.instant(rs, "resolved_at")),
                commentId);
    }

    /** Signalements sans suite : clos, le commentaire ne change pas d'etat. */
    @Transactional
    public AdminComment dismissReports(Long actorId, Long commentId) {
        get(commentId);
        int closed = community.resolveReports(commentId, actorId);
        if (closed > 0) {
            auditService.record(actorId, "COMMENT_REPORTS_DISMISSED", "Comment", String.valueOf(commentId), null,
                    closed + " signalement(s)");
        }
        return get(commentId);
    }

    // --- Etat d'un element -------------------------------------------------------

    @Transactional(readOnly = true)
    public TargetState target(TargetType type, Long targetId) {
        if (type == TargetType.COMMENT || !targetExists(type, targetId)) {
            throw ApiException.notFound("Contenu");
        }
        CommunityService.TargetRow row = community.targetRow(type, targetId);
        Long comments = jdbc.queryForObject("SELECT COUNT(*) FROM community_comments WHERE target_type = ? AND target_id = ? AND status = 'VISIBLE'",
                Long.class, type.name(), targetId);
        Long pending = jdbc.queryForObject("SELECT COUNT(*) FROM community_comments WHERE target_type = ? AND target_id = ? AND status = 'PENDING'",
                Long.class, type.name(), targetId);
        return new TargetState(type, targetId, row.state(), row.likesEnabled(), community.likeCount(type, targetId),
                comments == null ? 0 : comments, pending == null ? 0 : pending);
    }

    @Transactional
    public TargetState updateTarget(Long actorId, TargetType type, Long targetId, TargetStateRequest request) {
        TargetState before = target(type, targetId);
        jdbc.update("""
                INSERT INTO community_targets (target_type, target_id, comments_state, likes_enabled, updated_by_id, updated_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE comments_state = VALUES(comments_state), likes_enabled = VALUES(likes_enabled),
                                        updated_by_id = VALUES(updated_by_id), updated_at = VALUES(updated_at)
                """, type.name(), targetId, request.commentsState().name(), request.likesEnabled(), actorId,
                Timestamp.from(Instant.now()));
        auditService.record(actorId, "COMMUNITY_TARGET_UPDATED", type.name(), String.valueOf(targetId),
                "commentaires=" + before.commentsState() + ", likes=" + before.likesEnabled(),
                "commentaires=" + request.commentsState() + ", likes=" + request.likesEnabled());
        return target(type, targetId);
    }

    /** Element supprime (actualite...) : ses commentaires et likes partent avec lui. */
    @Transactional
    public void purgeTarget(TargetType type, Long targetId) {
        jdbc.update("""
                DELETE r FROM community_reports r JOIN community_comments c ON r.comment_id = c.id
                WHERE c.target_type = ? AND c.target_id = ?
                """, type.name(), targetId);
        jdbc.update("""
                DELETE l FROM community_likes l JOIN community_comments c ON l.target_type = 'COMMENT' AND l.target_id = c.id
                WHERE c.target_type = ? AND c.target_id = ?
                """, type.name(), targetId);
        jdbc.update("DELETE FROM community_comments WHERE target_type = ? AND target_id = ? AND parent_id IS NOT NULL",
                type.name(), targetId);
        jdbc.update("DELETE FROM community_comments WHERE target_type = ? AND target_id = ?", type.name(), targetId);
        jdbc.update("DELETE FROM community_likes WHERE target_type = ? AND target_id = ?", type.name(), targetId);
        jdbc.update("DELETE FROM community_targets WHERE target_type = ? AND target_id = ?", type.name(), targetId);
    }

    // --- Interdictions de commenter -----------------------------------------------

    @Transactional(readOnly = true)
    public List<Ban> bans() {
        return jdbc.query("""
                SELECT b.user_id, b.until, b.reason, b.created_at, u.first_name, u.last_name, u.email,
                       a.first_name AS a_first, a.last_name AS a_last
                FROM community_bans b
                JOIN users u ON u.id = b.user_id
                LEFT JOIN users a ON a.id = b.created_by_id
                WHERE b.until IS NULL OR b.until > ?
                ORDER BY b.created_at DESC
                """, (rs, n) -> new Ban(rs.getLong("user_id"),
                        fullName(rs.getString("first_name"), rs.getString("last_name")), rs.getString("email"),
                        CommunityService.instant(rs, "until"), rs.getString("reason"),
                        fullName(rs.getString("a_first"), rs.getString("a_last")),
                        CommunityService.instant(rs, "created_at")),
                Timestamp.from(Instant.now()));
    }

    @Transactional
    public void ban(Long actorId, Long userId, BanRequest request) {
        Long exists = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id = ?", Long.class, userId);
        if (exists == null || exists == 0) {
            throw ApiException.notFound("Joueur");
        }
        if (request.days() != null && (request.days() < 1 || request.days() > BAN_MAX_DAYS)) {
            throw new ApiException(ErrorCode.SETTING_INVALID,
                    "La duree doit etre entre 1 et " + BAN_MAX_DAYS + " jours (vide : definitive).");
        }
        Instant now = Instant.now();
        Timestamp until = request.days() == null ? null : Timestamp.from(now.plus(Duration.ofDays(request.days())));
        jdbc.update("""
                INSERT INTO community_bans (user_id, until, reason, created_by_id, created_at) VALUES (?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE until = VALUES(until), reason = VALUES(reason),
                                        created_by_id = VALUES(created_by_id), created_at = VALUES(created_at)
                """, userId, until, blankToNull(request.reason()), actorId, Timestamp.from(now));
        notifier.banned(userId, until == null ? null : until.toInstant(), request.reason());
        auditService.record(actorId, "COMMUNITY_USER_BANNED", "User", String.valueOf(userId), null,
                (request.days() == null ? "definitive" : request.days() + " jour(s)")
                        + (blankToNull(request.reason()) == null ? "" : " : " + request.reason().strip()));
    }

    @Transactional
    public void unban(Long actorId, Long userId) {
        int removed = jdbc.update("DELETE FROM community_bans WHERE user_id = ?", userId);
        if (removed > 0) {
            auditService.record(actorId, "COMMUNITY_USER_UNBANNED", "User", String.valueOf(userId), null, null);
        }
    }

    // --- Outils -------------------------------------------------------------------

    private boolean targetExists(TargetType type, Long targetId) {
        String table = switch (type) {
            case NEWS -> "news_posts";
            case QUIZ -> "quizzes";
            case COMMENT -> throw ApiException.notFound("Contenu");
        };
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE id = ?", Long.class, targetId);
        return count != null && count > 0;
    }

    private static AdminComment map(ResultSet rs) throws SQLException {
        boolean official = rs.getBoolean("official");
        String author = fullName(rs.getString("first_name"), rs.getString("last_name"));
        return new AdminComment(rs.getLong("id"), TargetType.valueOf(rs.getString("target_type")),
                rs.getLong("target_id"), rs.getString("target_title"), rs.getObject("parent_id", Long.class),
                rs.getLong("user_id"), official ? CommunityService.OFFICIAL_NAME + " (" + author + ")" : author,
                rs.getString("email"), official, rs.getString("body"), CommentStatus.valueOf(rs.getString("status")),
                rs.getBoolean("pinned"), CommunityService.instant(rs, "edited_at"),
                CommunityService.instant(rs, "created_at"), rs.getLong("like_count"), rs.getLong("reply_count"),
                fullName(rs.getString("m_first"), rs.getString("m_last")), CommunityService.instant(rs, "moderated_at"),
                rs.getString("moderation_note"), rs.getBoolean("author_banned"),
                rs.getLong("open_reports"));
    }

    private static String fullName(String first, String last) {
        String name = ((first == null ? "" : first.strip()) + " " + (last == null ? "" : last.strip())).strip();
        return name.isEmpty() ? null : name;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String abbreviate(String body) {
        return body.length() <= 200 ? body : body.substring(0, 200) + "...";
    }
}
