package com.raikiservice.raf.community.service;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.raikiservice.raf.notification.domain.NotificationType;
import com.raikiservice.raf.notification.service.NotificationMessage;
import com.raikiservice.raf.notification.service.NotificationService;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Notifications des commentaires (etape 3) : reponse a mon commentaire, « j'aime » sur
 * mon commentaire (regroupes : une seule notification non lue par commentaire), et
 * commentaire masque ou interdiction de commenter. Jamais pour soi-meme ni pour une
 * reponse officielle RAF (son auteur est le staff). Envoyees apres le commit.
 */
@Component
@RequiredArgsConstructor
public class CommunityNotifier {

    private static final int EXCERPT = 60;
    private static final ZoneId HAITI = ZoneId.of("America/Port-au-Prince");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.FRENCH);

    private final JdbcTemplate jdbc;
    private final NotificationService notificationService;

    private record Target(Long id, String type, Long targetId, Long parentId, Long userId, boolean official,
            String status, String body) {
    }

    /** Reponse visible a un commentaire principal : son auteur est prevenu. */
    public void replied(Long replyId) {
        Target reply = load(replyId);
        if (reply == null || reply.parentId() == null || !"VISIBLE".equals(reply.status())) {
            return;
        }
        Target parent = load(reply.parentId());
        if (parent == null || parent.official() || parent.userId().equals(reply.userId())
                || "DELETED".equals(parent.status())) {
            return;
        }
        String who = reply.official() ? CommunityService.OFFICIAL_NAME : name(reply.userId());
        notificationService.notifyUser(parent.userId(), new NotificationMessage(NotificationType.COMMENT_REPLY,
                reply.official() ? "L'equipe RAF vous a repondu" : who + " vous a repondu",
                "« " + excerpt(reply.body()) + " »",
                data(parent), path(parent)));
    }

    /** Nouveau « j'aime » : une seule notification non lue par commentaire, mise a jour. */
    public void liked(Long commentId, Long likerId) {
        Target comment = load(commentId);
        if (comment == null || comment.official() || comment.userId().equals(likerId)) {
            return;
        }
        Long others = jdbc.queryForObject("""
                SELECT COUNT(*) FROM community_likes
                WHERE target_type = 'COMMENT' AND target_id = ? AND user_id <> ? AND user_id <> ?
                """, Long.class, commentId, likerId, comment.userId());
        long rest = others == null ? 0 : others;
        String who = name(likerId);
        String title = rest == 0 ? who + " aime votre commentaire"
                : rest == 1 ? who + " et 1 autre personne aiment votre commentaire"
                : who + " et " + rest + " autres personnes aiment votre commentaire";
        notificationService.notifyUser(comment.userId(), new NotificationMessage(NotificationType.COMMENT_LIKES,
                title, "« " + excerpt(comment.body()) + " »", data(comment), path(comment),
                "comment-likes:" + commentId));
    }

    /** Masque par le staff ou par les signalements. */
    public void hidden(Long commentId, String note) {
        Target comment = load(commentId);
        if (comment == null || comment.official()) {
            return;
        }
        String reason = note == null || note.isBlank() ? "" : " Motif : " + note.strip();
        notificationService.notifyUser(comment.userId(), new NotificationMessage(
                NotificationType.COMMENT_MODERATION, "Commentaire masque",
                "Votre commentaire « " + excerpt(comment.body()) + " » a ete masque par la moderation." + reason,
                data(comment), path(comment)));
    }

    /** Interdiction de commenter (le compte reste ouvert). */
    public void banned(Long userId, Instant until, String reason) {
        String when = until == null ? "definitivement" : "jusqu'au " + DAY.format(until.atZone(HAITI));
        String why = reason == null || reason.isBlank() ? "" : " Motif : " + reason.strip();
        notificationService.notifyUser(userId, new NotificationMessage(NotificationType.COMMENT_MODERATION,
                "Commentaires suspendus",
                "Vous ne pouvez plus commenter " + when + ". Vous pouvez toujours lire et jouer." + why,
                Map.of(), null));
    }

    private Target load(Long id) {
        List<Target> rows = jdbc.query("""
                SELECT id, target_type, target_id, parent_id, user_id, official, status, body
                FROM community_comments WHERE id = ?
                """, (rs, n) -> new Target(rs.getLong("id"), rs.getString("target_type"), rs.getLong("target_id"),
                rs.getObject("parent_id", Long.class), rs.getLong("user_id"), rs.getBoolean("official"),
                rs.getString("status"), rs.getString("body")), id);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private String name(Long userId) {
        return jdbc.query("SELECT first_name, last_name FROM users WHERE id = ?",
                (rs, n) -> CommunityService.displayName(rs.getString("first_name"), rs.getString("last_name")),
                userId).stream().findFirst().orElse("Un joueur");
    }

    private static Map<String, Object> data(Target comment) {
        return Map.of("commentId", comment.id(), "targetType", comment.type(), "targetId", comment.targetId(),
                "path", path(comment));
    }

    /** Ecran de l'app ou se trouve le fil. */
    private static String path(Target comment) {
        return "QUIZ".equals(comment.type()) ? "/quiz/" + comment.targetId() : "/accueil?onglet=actualite";
    }

    static String excerpt(String body) {
        String flat = body == null ? "" : body.replaceAll("\\s+", " ").strip();
        return flat.length() <= EXCERPT ? flat : flat.substring(0, EXCERPT - 1).strip() + "…";
    }
}
