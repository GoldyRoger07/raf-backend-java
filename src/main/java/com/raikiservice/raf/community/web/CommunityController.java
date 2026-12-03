package com.raikiservice.raf.community.web;

import java.util.List;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.community.service.CommunityService;
import com.raikiservice.raf.community.service.TargetType;
import com.raikiservice.raf.community.web.dto.CommunityDtos.Comment;
import com.raikiservice.raf.community.web.dto.CommunityDtos.CommentRequest;
import com.raikiservice.raf.community.web.dto.CommunityDtos.EditRequest;
import com.raikiservice.raf.community.web.dto.CommunityDtos.LikeState;
import com.raikiservice.raf.community.web.dto.CommunityDtos.ReportRequest;
import com.raikiservice.raf.community.web.dto.CommunityDtos.Summary;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Likes et commentaires des joueurs. {type} : news ou quiz. */
@RestController
@RequestMapping("/api/community")
@RequiredArgsConstructor
@Tag(name = "Communaute")
public class CommunityController {

    private static final int MAX_BATCH = 50;

    private final CommunityService community;

    @GetMapping("/{type}/summaries")
    @Operation(summary = "J'aime et commentaires de plusieurs elements (fil, liste de quiz)",
            description = "ids : au plus 50. Les elements invisibles pour le joueur sont ignores.")
    public List<Summary> summaries(@AuthenticationPrincipal UserPrincipal player, @PathVariable String type,
            @RequestParam List<Long> ids) {
        return community.summaries(player.getId(), TargetType.fromPath(type),
                ids.stream().distinct().limit(MAX_BATCH).toList());
    }

    @GetMapping("/{type}/{id}")
    @Operation(summary = "J'aime et commentaires d'un element, et ce que le joueur peut y faire")
    public Summary summary(@AuthenticationPrincipal UserPrincipal player, @PathVariable String type,
            @PathVariable Long id) {
        return community.summary(player.getId(), TargetType.fromPath(type), id);
    }

    @PostMapping("/{type}/{id}/like")
    @Operation(summary = "Aimer un element")
    public Summary like(@AuthenticationPrincipal UserPrincipal player, @PathVariable String type,
            @PathVariable Long id) {
        return community.like(player.getId(), TargetType.fromPath(type), id, true);
    }

    @DeleteMapping("/{type}/{id}/like")
    @Operation(summary = "Ne plus aimer un element")
    public Summary unlike(@AuthenticationPrincipal UserPrincipal player, @PathVariable String type,
            @PathVariable Long id) {
        return community.like(player.getId(), TargetType.fromPath(type), id, false);
    }

    @GetMapping("/{type}/{id}/comments")
    @Operation(summary = "Commentaires principaux (epingles d'abord, puis les plus recents), avec les premieres reponses")
    public Page<Comment> comments(@AuthenticationPrincipal UserPrincipal player, @PathVariable String type,
            @PathVariable Long id, @PageableDefault(size = 20) Pageable pageable) {
        return community.comments(player.getId(), TargetType.fromPath(type), id, pageable);
    }

    @PostMapping("/{type}/{id}/comments")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Commenter, ou repondre a un commentaire principal (parentId)")
    public Comment post(@AuthenticationPrincipal UserPrincipal player, @PathVariable String type,
            @PathVariable Long id, @Valid @RequestBody CommentRequest request) {
        return community.post(player.getId(), TargetType.fromPath(type), id, request.body(), request.parentId());
    }

    @GetMapping("/comments/{id}/replies")
    @Operation(summary = "Reponses a un commentaire, des plus anciennes aux plus recentes")
    public Page<Comment> replies(@AuthenticationPrincipal UserPrincipal player, @PathVariable Long id,
            @PageableDefault(size = 20) Pageable pageable) {
        return community.replies(player.getId(), id, pageable);
    }

    @PutMapping("/comments/{id}")
    @Operation(summary = "Modifier son commentaire (marque modifie)")
    public Comment edit(@AuthenticationPrincipal UserPrincipal player, @PathVariable Long id,
            @Valid @RequestBody EditRequest request) {
        return community.edit(player.getId(), id, request.body());
    }

    @DeleteMapping("/comments/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Supprimer son commentaire (et ses reponses avec lui)")
    public void delete(@AuthenticationPrincipal UserPrincipal player, @PathVariable Long id) {
        community.delete(player.getId(), id);
    }

    @PostMapping("/comments/{id}/report")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Signaler un commentaire au staff (une fois par joueur)")
    public void report(@AuthenticationPrincipal UserPrincipal player, @PathVariable Long id,
            @Valid @RequestBody ReportRequest request) {
        community.report(player.getId(), id, request.reason(), request.details());
    }

    @PostMapping("/comments/{id}/like")
    @Operation(summary = "Aimer un commentaire")
    public LikeState likeComment(@AuthenticationPrincipal UserPrincipal player, @PathVariable Long id) {
        return community.likeComment(player.getId(), id, true);
    }

    @DeleteMapping("/comments/{id}/like")
    @Operation(summary = "Ne plus aimer un commentaire")
    public LikeState unlikeComment(@AuthenticationPrincipal UserPrincipal player, @PathVariable Long id) {
        return community.likeComment(player.getId(), id, false);
    }
}
