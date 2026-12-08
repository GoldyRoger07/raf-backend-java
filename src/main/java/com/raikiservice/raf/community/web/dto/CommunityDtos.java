package com.raikiservice.raf.community.web.dto;

import java.time.Instant;
import java.util.List;

import com.raikiservice.raf.community.service.CommentStatus;
import com.raikiservice.raf.community.service.CommentsState;
import com.raikiservice.raf.community.service.ReportReason;
import com.raikiservice.raf.community.service.TargetType;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Echanges des likes et commentaires (app joueur et back-office). */
public final class CommunityDtos {

    private CommunityDtos() {
    }

    /** Pourquoi le joueur ne peut pas commenter ici (null : il peut). */
    public enum CommentBlock {
        /** Fil ferme (interrupteur general, type, ou element). */
        CLOSED,
        /** Fil verrouille : lecture seule. */
        LOCKED,
        /** Ni email ni telephone confirme. */
        CONTACT_UNVERIFIED,
        /** Interdit de commenter par le staff (voir bannedUntil). */
        BANNED
    }

    /**
     * Etat social d'un element tel que le voit le joueur.
     *
     * @param commentsState CLOSED si les commentaires sont coupes a quelque niveau que ce soit
     * @param commentCount commentaires visibles, reponses comprises
     * @param bannedUntil fin de l'interdiction de commenter ; null si definitive ou sans interdiction
     */
    public record Summary(
            TargetType type,
            Long id,
            boolean likesEnabled,
            long likeCount,
            boolean liked,
            CommentsState commentsState,
            long commentCount,
            CommentBlock commentBlock,
            Instant bannedUntil,
            int maxLength) {
    }

    /**
     * Un commentaire ou une reponse.
     *
     * @param status VISIBLE pour tous ; PENDING ou HIDDEN ne sont renvoyes qu'a leur auteur
     * @param replies apercu des premieres reponses (commentaire principal seulement)
     */
    public record Comment(
            Long id,
            Long parentId,
            String author,
            boolean official,
            boolean mine,
            String body,
            CommentStatus status,
            boolean pinned,
            boolean edited,
            Instant createdAt,
            long likeCount,
            boolean liked,
            long replyCount,
            /** Deja signale par ce joueur. */
            boolean reported,
            List<Comment> replies,
            /** Badge du plan payant de l'auteur (mode abonnement), null sinon. */
            String plan) {
    }

    public record LikeState(long likeCount, boolean liked) {
    }

    public record CommentRequest(
            @NotNull(message = "Le commentaire est vide.")
            @Size(max = 2000, message = "Un commentaire fait au plus 2000 caracteres.")
            String body,
            /** Reponse a ce commentaire principal ; null pour un nouveau commentaire. */
            Long parentId) {
    }

    public record EditRequest(
            @NotNull(message = "Le commentaire est vide.")
            @Size(max = 2000, message = "Un commentaire fait au plus 2000 caracteres.")
            String body) {
    }

    public record ReportRequest(
            @NotNull(message = "Choisis un motif.")
            ReportReason reason,
            @Size(max = 500, message = "Les details font au plus 500 caracteres.")
            String details) {
    }

    // --- Back-office ------------------------------------------------------------

    /** Un commentaire dans la file de moderation. */
    public record AdminComment(
            Long id,
            TargetType targetType,
            Long targetId,
            String targetTitle,
            Long parentId,
            Long userId,
            String authorName,
            String authorEmail,
            boolean official,
            String body,
            CommentStatus status,
            boolean pinned,
            Instant editedAt,
            Instant createdAt,
            long likeCount,
            long replyCount,
            String moderatedBy,
            Instant moderatedAt,
            String moderationNote,
            /** Interdiction de commenter en cours pour l'auteur. */
            boolean authorBanned,
            /** Signalements pas encore traites. */
            long openReports) {
    }

    /** Un signalement, tel que le voit le staff. */
    public record Report(
            Long id,
            Long userId,
            String reporterName,
            ReportReason reason,
            String details,
            Instant createdAt,
            Instant resolvedAt) {
    }

    public record BannedWord(Long id, String word, Instant createdAt) {
    }

    public record BannedWordRequest(
            @NotNull(message = "Indiquez le mot.")
            @Size(max = 100, message = "Un mot interdit fait au plus 100 caracteres.")
            String word) {
    }

    /** Etat d'un element (fil de commentaires, likes). */
    public record TargetState(
            TargetType type,
            Long id,
            CommentsState commentsState,
            boolean likesEnabled,
            long likeCount,
            long commentCount,
            long pendingCount) {
    }

    public record TargetStateRequest(
            @NotNull(message = "L'etat des commentaires est obligatoire.")
            CommentsState commentsState,
            @NotNull(message = "Indiquez si les j'aime sont actifs.")
            Boolean likesEnabled) {
    }

    public record ModerationRequest(
            @Size(max = 500, message = "La note fait au plus 500 caracteres.")
            String note) {
    }

    public record OfficialCommentRequest(
            @NotNull(message = "Le commentaire est vide.")
            @Size(max = 2000, message = "Un commentaire fait au plus 2000 caracteres.")
            String body,
            Long parentId,
            boolean pinned) {
    }

    /**
     * Interdiction de commenter.
     *
     * @param days duree en jours ; null pour une interdiction definitive
     */
    public record BanRequest(
            Integer days,
            @Size(max = 500, message = "La raison fait au plus 500 caracteres.")
            String reason) {
    }

    public record Ban(
            Long userId,
            String name,
            String email,
            Instant until,
            String reason,
            String createdBy,
            Instant createdAt) {
    }
}
