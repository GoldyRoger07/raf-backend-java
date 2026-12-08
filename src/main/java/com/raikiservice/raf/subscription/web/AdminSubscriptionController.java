package com.raikiservice.raf.subscription.web;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.subscription.service.SubscriptionService;
import com.raikiservice.raf.subscription.service.SubscriptionService.Commission;
import com.raikiservice.raf.subscription.service.SubscriptionService.Config;
import com.raikiservice.raf.subscription.service.SubscriptionService.Current;
import com.raikiservice.raf.subscription.service.SubscriptionService.Plan;
import com.raikiservice.raf.subscription.service.SubscriptionService.Promo;
import com.raikiservice.raf.subscription.service.SubscriptionService.Redemption;
import com.raikiservice.raf.subscription.service.SubscriptionService.Stats;
import com.raikiservice.raf.subscription.service.SubscriptionService.SubscriberPage;
import com.raikiservice.raf.subscription.service.SubscriptionService.UserSubscription;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Abonnements au back-office : consultation pour ADMIN, toute modification reservee au
 * SUPER_ADMIN. Chaque changement est trace.
 */
@RestController
@RequestMapping("/api/admin/subscriptions")
@RequiredArgsConstructor
@Tag(name = "Administration - Abonnements")
public class AdminSubscriptionController {

    private static final String SUPER_ADMIN = "hasRole('SUPER_ADMIN')";

    private final SubscriptionService subscriptionService;

    @GetMapping("/config")
    @Operation(summary = "Mode abonnement, commission des leaders (%), rappel avant l'echeance (jours)")
    public Config config() {
        return subscriptionService.config();
    }

    @PutMapping("/config")
    @PreAuthorize(SUPER_ADMIN)
    @Operation(summary = "Regler le mode abonnement")
    public Config setConfig(@AuthenticationPrincipal UserPrincipal admin, @Valid @RequestBody ConfigRequest request) {
        return subscriptionService.setConfig(admin.getId(),
                new Config(request.enabled(), request.leaderPercent(), request.reminderDays()));
    }

    @GetMapping("/plans")
    @Operation(summary = "Plans : nom, prix, parties par jour")
    public List<Plan> plans() {
        return subscriptionService.plans();
    }

    @PutMapping("/plans/{code}")
    @PreAuthorize(SUPER_ADMIN)
    @Operation(summary = "Modifier un plan")
    public Plan updatePlan(@AuthenticationPrincipal UserPrincipal admin, @PathVariable String code,
            @Valid @RequestBody PlanRequest request) {
        return subscriptionService.updatePlan(admin.getId(), code, request.name(), request.priceHtg(),
                request.dailyPlays(), request.active());
    }

    @GetMapping("/subscribers")
    @Operation(summary = "Abonnes en cours, filtrables par plan, echeance, renouvellement, nom ou email")
    public SubscriberPage subscribers(@RequestParam(required = false) String plan,
            @RequestParam(required = false) String q, @RequestParam(required = false) Integer expiringDays,
            @RequestParam(required = false) Boolean autoRenew, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return subscriptionService.subscribers(plan, q, expiringDays, autoRenew, page, size);
    }

    @GetMapping("/users/{userId}")
    @Operation(summary = "Fiche joueur : abonnement en cours et historique")
    public UserSubscription forUser(@PathVariable Long userId) {
        return subscriptionService.forUser(userId);
    }

    @PostMapping("/users/{userId}/gift")
    @PreAuthorize(SUPER_ADMIN)
    @Operation(summary = "Offrir un abonnement (plan, jours, motif)")
    public Current gift(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long userId,
            @Valid @RequestBody GiftRequest request) {
        return subscriptionService.gift(admin.getId(), userId, request.plan(), request.days(), request.reason());
    }

    @GetMapping("/stats")
    @Operation(summary = "Revenu, abonnes actifs, nouveaux, arrets, taux de renouvellement")
    public Stats stats(@RequestParam(defaultValue = "30") int days) {
        return subscriptionService.stats(days);
    }

    @GetMapping("/commissions")
    @Operation(summary = "Commissions versees aux leaders sur les abonnements")
    public List<Commission> commissions(@RequestParam(defaultValue = "30") int days) {
        return subscriptionService.commissions(days);
    }

    @GetMapping("/promo-codes")
    @Operation(summary = "Codes promo")
    public List<Promo> promos() {
        return subscriptionService.promos();
    }

    @PostMapping("/promo-codes")
    @PreAuthorize(SUPER_ADMIN)
    @Operation(summary = "Creer un code promo (reduction sur le 1er mois, ou jours offerts)")
    public Promo createPromo(@AuthenticationPrincipal UserPrincipal admin, @Valid @RequestBody PromoRequest request) {
        return subscriptionService.createPromo(admin.getId(), request.code(), request.kind(), request.plan(),
                request.discountPercent(), request.days(), request.maxUses(), request.expiresAt(), request.note());
    }

    @PutMapping("/promo-codes/{id}/active")
    @PreAuthorize(SUPER_ADMIN)
    @Operation(summary = "Activer ou desactiver un code promo")
    public Promo setPromoActive(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long id,
            @Valid @RequestBody ActiveRequest request) {
        return subscriptionService.setPromoActive(admin.getId(), id, request.active());
    }

    @GetMapping("/promo-codes/{id}/redemptions")
    @Operation(summary = "Joueurs qui ont utilise un code promo")
    public List<Redemption> redemptions(@PathVariable Long id) {
        return subscriptionService.redemptions(id);
    }

    public record ConfigRequest(
            @NotNull Boolean enabled,
            @NotNull @DecimalMin("0") @DecimalMax("100") BigDecimal leaderPercent,
            @NotNull @Min(1) @Max(SubscriptionService.MAX_REMINDER_DAYS) Integer reminderDays) {
    }

    public record PlanRequest(
            @NotBlank @Size(max = 40) String name,
            @NotNull @Min(0) @Max(10_000_000) Long priceHtg,
            @NotNull @Min(0) @Max(100) Integer dailyPlays,
            @NotNull Boolean active) {
    }

    public record GiftRequest(
            @NotBlank @Size(max = 20) String plan,
            @NotNull @Min(1) @Max(SubscriptionService.MAX_GIFT_DAYS) Integer days,
            @NotBlank @Size(max = 255) String reason) {
    }

    public record PromoRequest(
            @NotBlank @Size(max = 30) String code,
            @NotBlank String kind,
            @Size(max = 20) String plan,
            @Min(1) @Max(100) Integer discountPercent,
            @Min(1) @Max(SubscriptionService.MAX_GIFT_DAYS) Integer days,
            @Min(1) Integer maxUses,
            Instant expiresAt,
            @Size(max = 255) String note) {
    }

    public record ActiveRequest(@NotNull Boolean active) {
    }
}
