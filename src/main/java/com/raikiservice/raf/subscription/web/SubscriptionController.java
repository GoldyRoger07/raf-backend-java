package com.raikiservice.raf.subscription.web;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.subscription.service.SubscriptionService;
import com.raikiservice.raf.subscription.service.SubscriptionService.PlayerStatus;
import com.raikiservice.raf.subscription.service.SubscriptionService.PublicPlans;
import com.raikiservice.raf.subscription.service.SubscriptionService.Quote;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Abonnements, cote joueur, et liste publique des plans (app et site, sans connexion). */
@RestController
@RequiredArgsConstructor
@Tag(name = "Abonnements")
public class SubscriptionController {

    private final SubscriptionService subscriptionService;

    @GetMapping("/api/public/subscriptions")
    @Operation(summary = "Mode abonnement ouvert ? Plans proposes, prix en HTG et en credits")
    public PublicPlans plans() {
        return subscriptionService.publicPlans();
    }

    @GetMapping("/api/subscription")
    @Operation(summary = "Mon abonnement : plan, echeance, renouvellement, prix de chaque plan pour moi")
    public PlayerStatus me(@AuthenticationPrincipal UserPrincipal player) {
        return subscriptionService.status(player.getId());
    }

    @GetMapping("/api/subscription/quote")
    @Operation(summary = "Ce que coute un plan maintenant (prorata, code promo de reduction)")
    public Quote quote(@AuthenticationPrincipal UserPrincipal player, @RequestParam String plan,
            @RequestParam(required = false) String promoCode) {
        return subscriptionService.quote(player.getId(), plan, promoCode);
    }

    @PostMapping("/api/subscription")
    @Operation(summary = "Prendre un plan : souscription, montee immediate ou descente a l'echeance")
    public PlayerStatus subscribe(@AuthenticationPrincipal UserPrincipal player,
            @Valid @RequestBody SubscribeRequest request) {
        return subscriptionService.subscribe(player.getId(), request.plan(), request.promoCode());
    }

    @PutMapping("/api/subscription/auto-renew")
    @Operation(summary = "Allumer ou couper le renouvellement automatique")
    public PlayerStatus autoRenew(@AuthenticationPrincipal UserPrincipal player,
            @Valid @RequestBody AutoRenewRequest request) {
        return subscriptionService.setAutoRenew(player.getId(), request.autoRenew());
    }

    @DeleteMapping("/api/subscription/next-plan")
    @Operation(summary = "Annuler un changement de plan programme")
    public PlayerStatus cancelDowngrade(@AuthenticationPrincipal UserPrincipal player) {
        return subscriptionService.cancelDowngrade(player.getId());
    }

    @PostMapping("/api/subscription/redeem")
    @Operation(summary = "Code promo de jours offerts")
    public PlayerStatus redeem(@AuthenticationPrincipal UserPrincipal player,
            @Valid @RequestBody RedeemRequest request) {
        return subscriptionService.redeemDays(player.getId(), request.code());
    }

    public record SubscribeRequest(@NotBlank @Size(max = 20) String plan, @Size(max = 30) String promoCode) {
    }

    public record AutoRenewRequest(@NotNull Boolean autoRenew) {
    }

    public record RedeemRequest(@NotBlank @Size(max = 30) String code) {
    }
}
