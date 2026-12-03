package com.raikiservice.raf.community.web;

import java.util.List;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.community.service.BannedWordsService;
import com.raikiservice.raf.community.service.CommentStatus;
import com.raikiservice.raf.community.service.CommunityModerationService;
import com.raikiservice.raf.community.service.CommunitySettingsService;
import com.raikiservice.raf.community.service.TargetType;
import com.raikiservice.raf.community.web.dto.CommunityDtos.AdminComment;
import com.raikiservice.raf.community.web.dto.CommunityDtos.Ban;
import com.raikiservice.raf.community.web.dto.CommunityDtos.BanRequest;
import com.raikiservice.raf.community.web.dto.CommunityDtos.BannedWord;
import com.raikiservice.raf.community.web.dto.CommunityDtos.BannedWordRequest;
import com.raikiservice.raf.community.web.dto.CommunityDtos.ModerationRequest;
import com.raikiservice.raf.community.web.dto.CommunityDtos.OfficialCommentRequest;
import com.raikiservice.raf.community.web.dto.CommunityDtos.Report;
import com.raikiservice.raf.community.web.dto.CommunityDtos.TargetState;
import com.raikiservice.raf.community.web.dto.CommunityDtos.TargetStateRequest;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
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

/**
 * Moderation des likes et commentaires : tout le staff (voir SecurityConfig). Les
 * reglages globaux sont reserves a ADMIN et SUPER_ADMIN.
 */
@RestController
@RequestMapping("/api/admin/community")
@RequiredArgsConstructor
@Tag(name = "Administration - Communaute")
public class AdminCommunityController {

    private final CommunityModerationService moderation;
    private final CommunitySettingsService settings;
    private final BannedWordsService bannedWords;

    // --- Reglages ---------------------------------------------------------------

    @GetMapping("/settings")
    @Operation(summary = "Reglages globaux : interrupteur general, par type, limites")
    public CommunitySettingsService.Settings settings() {
        return settings.get();
    }

    @PutMapping("/settings")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Modifier les reglages globaux (ADMIN, SUPER_ADMIN) ; un champ absent est garde")
    public CommunitySettingsService.Settings updateSettings(@AuthenticationPrincipal UserPrincipal admin,
            @RequestBody CommunitySettingsService.Settings request) {
        return settings.update(admin.getId(), request);
    }

    // --- Commentaires -----------------------------------------------------------

    @GetMapping("/comments")
    @Operation(summary = "File de moderation",
            description = "Filtres : status (VISIBLE, PENDING, HIDDEN, DELETED), type (NEWS, QUIZ), targetId, "
                    + "userId, q (texte, nom ou email de l'auteur), reported (signalements a traiter).")
    public Page<AdminComment> comments(@RequestParam(required = false) CommentStatus status,
            @RequestParam(required = false) TargetType type, @RequestParam(required = false) Long targetId,
            @RequestParam(required = false) Long userId, @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "false") boolean reported,
            @PageableDefault(size = 30) Pageable pageable) {
        return moderation.list(status, type, targetId, userId, q, reported, pageable);
    }

    @GetMapping("/comments/{id}")
    @Operation(summary = "Un commentaire")
    public AdminComment comment(@PathVariable Long id) {
        return moderation.get(id);
    }

    @PostMapping("/comments/{id}/hide")
    @Operation(summary = "Masquer un commentaire (son auteur le voit encore, avec la mention)")
    public AdminComment hide(@AuthenticationPrincipal UserPrincipal staff, @PathVariable Long id,
            @Valid @RequestBody(required = false) ModerationRequest request) {
        return moderation.hide(staff.getId(), id, request == null ? null : request.note());
    }

    @PostMapping("/comments/{id}/show")
    @Operation(summary = "Reafficher un commentaire masque, ou valider un commentaire en attente")
    public AdminComment show(@AuthenticationPrincipal UserPrincipal staff, @PathVariable Long id,
            @Valid @RequestBody(required = false) ModerationRequest request) {
        return moderation.show(staff.getId(), id, request == null ? null : request.note());
    }

    @PostMapping("/comments/{id}/pin")
    @Operation(summary = "Epingler un commentaire principal en tete du fil")
    public AdminComment pin(@AuthenticationPrincipal UserPrincipal staff, @PathVariable Long id) {
        return moderation.pin(staff.getId(), id, true);
    }

    @DeleteMapping("/comments/{id}/pin")
    @Operation(summary = "Desepingler un commentaire")
    public AdminComment unpin(@AuthenticationPrincipal UserPrincipal staff, @PathVariable Long id) {
        return moderation.pin(staff.getId(), id, false);
    }

    @DeleteMapping("/comments/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Supprimer un commentaire (garde dans l'historique)")
    public void delete(@AuthenticationPrincipal UserPrincipal staff, @PathVariable Long id) {
        moderation.delete(staff.getId(), id);
    }

    @PostMapping("/{type}/{id}/comments")
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Reponse officielle RAF sur un element, ou a un commentaire (parentId)")
    public AdminComment postOfficial(@AuthenticationPrincipal UserPrincipal staff, @PathVariable TargetType type,
            @PathVariable Long id, @Valid @RequestBody OfficialCommentRequest request) {
        return moderation.postOfficial(staff.getId(), type, id, request.body(), request.parentId(), request.pinned());
    }

    // --- Signalements -----------------------------------------------------------

    @GetMapping("/comments/{id}/reports")
    @Operation(summary = "Signalements d'un commentaire")
    public List<Report> reports(@PathVariable Long id) {
        return moderation.reports(id);
    }

    @PostMapping("/comments/{id}/reports/dismiss")
    @Operation(summary = "Clore les signalements sans changer l'etat du commentaire")
    public AdminComment dismissReports(@AuthenticationPrincipal UserPrincipal staff, @PathVariable Long id) {
        return moderation.dismissReports(staff.getId(), id);
    }

    // --- Mots interdits ---------------------------------------------------------

    @GetMapping("/banned-words")
    @Operation(summary = "Mots interdits")
    public List<BannedWord> bannedWords() {
        return bannedWords.list();
    }

    @PostMapping("/banned-words")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Ajouter un mot interdit (ADMIN, SUPER_ADMIN)")
    public List<BannedWord> addBannedWord(@AuthenticationPrincipal UserPrincipal admin,
            @Valid @RequestBody BannedWordRequest request) {
        return bannedWords.add(admin.getId(), request.word());
    }

    @DeleteMapping("/banned-words/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'SUPER_ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Retirer un mot interdit (ADMIN, SUPER_ADMIN)")
    public void removeBannedWord(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long id) {
        bannedWords.remove(admin.getId(), id);
    }

    // --- Etat d'un element ------------------------------------------------------

    @GetMapping("/{type}/{id}")
    @Operation(summary = "Etat du fil et des j'aime d'un element (NEWS, QUIZ)")
    public TargetState target(@PathVariable TargetType type, @PathVariable Long id) {
        return moderation.target(type, id);
    }

    @PutMapping("/{type}/{id}")
    @Operation(summary = "Ouvrir, verrouiller ou fermer le fil d'un element ; activer ses j'aime")
    public TargetState updateTarget(@AuthenticationPrincipal UserPrincipal staff, @PathVariable TargetType type,
            @PathVariable Long id, @Valid @RequestBody TargetStateRequest request) {
        return moderation.updateTarget(staff.getId(), type, id, request);
    }

    // --- Interdictions ----------------------------------------------------------

    @GetMapping("/bans")
    @Operation(summary = "Joueurs interdits de commenter (interdictions en cours)")
    public List<Ban> bans() {
        return moderation.bans();
    }

    @PutMapping("/bans/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Interdire a un joueur de commenter (days vide : definitive)")
    public void ban(@AuthenticationPrincipal UserPrincipal staff, @PathVariable Long userId,
            @Valid @RequestBody BanRequest request) {
        moderation.ban(staff.getId(), userId, request);
    }

    @DeleteMapping("/bans/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "Lever l'interdiction de commenter")
    public void unban(@AuthenticationPrincipal UserPrincipal staff, @PathVariable Long userId) {
        moderation.unban(staff.getId(), userId);
    }
}
