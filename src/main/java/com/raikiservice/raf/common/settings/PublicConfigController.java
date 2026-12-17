package com.raikiservice.raf.common.settings;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.wallet.availability.TopUpAvailabilityService;
import com.raikiservice.raf.wallet.service.AutoPayoutService;
import com.raikiservice.raf.wallet.service.WithdrawalCodeService;
import com.raikiservice.raf.wallet.service.OnlineTopUpService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Reglages d'affichage publics, lus sans connexion par l'app joueur et le site
 * vitrine. N'expose que ce que l'administrateur a choisi de montrer.
 */
@RestController
@RequestMapping("/api/public")
@RequiredArgsConstructor
@Tag(name = "Public")
public class PublicConfigController {

    private final SocialService socialService;
    private final DepositNumbersService depositNumbersService;
    private final TopUpAvailabilityService topUpAvailabilityService;
    private final PlayerAppService playerAppService;
    private final HomeTabsService homeTabsService;
    private final OnlineTopUpService onlineTopUpService;
    private final AutoPayoutService autoPayoutService;
    private final WithdrawalCodeService withdrawalCodeService;

    @GetMapping("/social")
    @Operation(summary = "Liens vers les reseaux sociaux actives par l'administrateur")
    public SocialService.PublicLinks social() {
        return socialService.publicLinks();
    }

    @GetMapping("/topup-availability")
    @Operation(summary = "Un agent est-il en ligne pour crediter les recharges en ce moment ?")
    public TopUpAvailabilityService.Availability topUpAvailability() {
        return topUpAvailabilityService.availability();
    }

    @GetMapping("/app-config")
    @Operation(summary = "Comportements de l'app joueur choisis par l'administrateur")
    public PlayerAppService.PlayerAppConfig appConfig() {
        return playerAppService.get();
    }

    @GetMapping("/home-tabs")
    @Operation(summary = "Onglets de l'accueil de l'app joueur : noms, icones, ordre, affiches ou caches")
    public HomeTabsService.HomeTabs homeTabs() {
        return homeTabsService.get();
    }

    @GetMapping("/deposit-numbers")
    @Operation(summary = "Numeros MonCash / NatCash ou envoyer une recharge a distance")
    public DepositNumbersService.PublicNumbers depositNumbers() {
        return depositNumbersService.publicNumbers();
    }

    @GetMapping("/payouts")
    @Operation(summary = "Retraits MonCash / NatCash : envoi automatique actif, frais en points de base")
    public AutoPayoutService.Config payouts() {
        return autoPayoutService.config();
    }

    @GetMapping("/withdrawal-codes")
    @Operation(summary = "Codes de retrait envoyes par email au lieu du SMS (secours) ?")
    public WithdrawalCodeService.Config withdrawalCodes() {
        return withdrawalCodeService.config();
    }

    @GetMapping("/online-topup")
    @Operation(summary = "Recharge en ligne MonCash / NatCash : disponibilite, frais (points de base) et bornes")
    public OnlineTopUpService.Config onlineTopUp(@AuthenticationPrincipal UserPrincipal principal) {
        // Public, mais le joueur connecte envoie son jeton : en mode test, seuls les
        // comptes de test voient la recharge en ligne.
        return onlineTopUpService.config(principal == null ? null : principal.getId());
    }
}
