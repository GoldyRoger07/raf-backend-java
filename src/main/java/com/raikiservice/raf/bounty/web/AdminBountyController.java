package com.raikiservice.raf.bounty.web;

import java.util.List;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.bounty.service.BountyService;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.AdminDetail;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.AdminSummary;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.CancelRequest;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.Config;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.ConfigRequest;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.CreateRequest;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.KeyCountRequest;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.KeyRequest;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.QuizOption;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.RefuseRequest;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.UpdateRequest;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Chasse aux cles au back-office. Consultation : ADMIN et SUPER_ADMIN (regle
 * {@code /api/admin/**}) ; toute modification et le versement : SUPER_ADMIN.
 */
@RestController
@RequestMapping("/api/admin/bounties")
@RequiredArgsConstructor
@Tag(name = "Administration - Chasse aux cles")
public class AdminBountyController {

    private static final String SUPER_ADMIN = "hasRole('SUPER_ADMIN')";

    private final BountyService bountyService;

    @GetMapping
    @Operation(summary = "Primes : en cours d'abord, puis les plus recentes")
    public List<AdminSummary> list() {
        return bountyService.list();
    }

    @GetMapping("/config")
    @Operation(summary = "Nom et sous-titre dans l'app, versement automatique")
    public Config config() {
        return bountyService.config();
    }

    @PutMapping("/config")
    @PreAuthorize(SUPER_ADMIN)
    @Operation(summary = "Modifier les reglages de la chasse")
    public Config setConfig(@AuthenticationPrincipal UserPrincipal admin, @Valid @RequestBody ConfigRequest request) {
        return bountyService.setConfig(admin.getId(),
                new Config(request.name(), request.subtitle(), request.autoPayout()));
    }

    @GetMapping("/quiz-options")
    @Operation(summary = "Quiz solo ou cacher une cle, avec la raison d'un refus")
    public List<QuizOption> quizOptions() {
        return bountyService.quizOptions();
    }

    @GetMapping("/{id}")
    @Operation(summary = "Une prime : cles, avertissements, classement nominatif")
    public AdminDetail get(@PathVariable Long id) {
        return bountyService.get(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(SUPER_ADMIN)
    @Operation(summary = "Creer une prime (brouillon)")
    public AdminDetail create(@AuthenticationPrincipal UserPrincipal admin, @Valid @RequestBody CreateRequest request) {
        return bountyService.create(admin.getId(), request);
    }

    @PutMapping("/{id}")
    @PreAuthorize(SUPER_ADMIN)
    @Operation(summary = "Modifier le titre, le montant, l'ordre (brouillon seulement)")
    public AdminDetail update(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long id,
            @Valid @RequestBody UpdateRequest request) {
        return bountyService.update(admin.getId(), id, request);
    }

    @PutMapping("/{id}/key-count")
    @PreAuthorize(SUPER_ADMIN)
    @Operation(summary = "Changer le nombre de cles")
    public AdminDetail keyCount(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long id,
            @Valid @RequestBody KeyCountRequest request) {
        return bountyService.setKeyCount(admin.getId(), id, request.keyCount());
    }

    @PutMapping("/{id}/keys/{keyId}")
    @PreAuthorize(SUPER_ADMIN)
    @Operation(summary = "Nom, couleur, indice et quiz d'une cle")
    public AdminDetail updateKey(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long id,
            @PathVariable Long keyId, @Valid @RequestBody KeyRequest request) {
        return bountyService.updateKey(admin.getId(), id, keyId, request);
    }

    @PostMapping("/{id}/start")
    @PreAuthorize(SUPER_ADMIN)
    @Operation(summary = "Lancer la prime")
    public AdminDetail start(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long id) {
        return bountyService.start(admin.getId(), id);
    }

    @PostMapping("/{id}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PreAuthorize(SUPER_ADMIN)
    @Operation(summary = "Annuler une prime en cours (sans gagnant) ou supprimer un brouillon")
    public void cancel(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long id,
            @Valid @RequestBody CancelRequest request) {
        bountyService.cancel(admin.getId(), id, request.reason());
    }

    @PostMapping("/{id}/refuse")
    @PreAuthorize(SUPER_ADMIN)
    @Operation(summary = "Refuser le gagnant (avant versement) : ses cles retirees, la prime reprend")
    public AdminDetail refuse(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long id,
            @Valid @RequestBody RefuseRequest request) {
        return bountyService.refuseWinner(admin.getId(), id, request.reason());
    }

    @PostMapping("/{id}/pay")
    @PreAuthorize(SUPER_ADMIN)
    @Operation(summary = "Verser la prime au gagnant")
    public AdminDetail pay(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long id) {
        return bountyService.pay(admin.getId(), id);
    }
}
