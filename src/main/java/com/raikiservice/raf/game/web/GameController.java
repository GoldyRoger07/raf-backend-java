package com.raikiservice.raf.game.web;

import java.util.List;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.common.util.RequestContext;
import com.raikiservice.raf.game.service.FirstSoloOfferService;
import com.raikiservice.raf.game.service.GameService;
import com.raikiservice.raf.game.service.PayoutTermsService;
import com.raikiservice.raf.game.web.dto.AnswerQuestionDto;
import com.raikiservice.raf.game.web.dto.GameOutcomeResponse;
import com.raikiservice.raf.game.web.dto.GameResultResponse;
import com.raikiservice.raf.game.web.dto.GameStartResponse;
import com.raikiservice.raf.game.web.dto.GameTurnResponse;
import com.raikiservice.raf.game.web.dto.StartGameDto;
import com.raikiservice.raf.game.web.dto.SubmitGameDto;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Parties de jeu : lancement, reponses, historique et corrige. */
@RestController
@RequestMapping("/api/game")
@RequiredArgsConstructor
@Tag(name = "Jeu")
public class GameController {

    private final GameService gameService;
    private final PayoutTermsService payoutTermsService;
    private final FirstSoloOfferService firstSoloOfferService;

    /**
     * 201 pour une nouvelle partie (un ticket vient d'etre consomme), 200 pour la
     * reprise d'une partie en cours.
     */
    @PostMapping("/start")
    @Operation(summary = "Lancer une partie (consomme un ticket) ou reprendre la partie en cours")
    public ResponseEntity<GameStartResponse> start(@AuthenticationPrincipal UserPrincipal player,
            @Valid @RequestBody StartGameDto request, HttpServletRequest http) {

        GameStartResponse response = gameService.start(player.getId(), request.quizId(),
                RequestContext.clientIp(http), RequestContext.userAgent(http),
                RequestContext.deviceId(http), new GameService.SeenTerms(request.expectedPriceCredits(),
                        request.expectedPrizeHtg(), request.expectedQuestions(),
                        request.expectedQuestionSeconds()));

        return ResponseEntity.status(response.resumed() ? HttpStatus.OK : HttpStatus.CREATED)
                .body(response);
    }

    @PostMapping("/submit")
    @Operation(summary = "Partie BATCH : soumettre toutes les reponses, le score est recalcule par le serveur")
    public GameResultResponse submit(@AuthenticationPrincipal UserPrincipal player,
            @Valid @RequestBody SubmitGameDto request) {
        return gameService.submit(player.getId(), request);
    }

    @PostMapping("/{sessionId}/answer")
    @Operation(summary = "Partie SEQUENTIAL : repondre a la question en cours et recevoir la suivante")
    public GameTurnResponse answer(@AuthenticationPrincipal UserPrincipal player,
            @PathVariable Long sessionId, @Valid @RequestBody AnswerQuestionDto request) {
        return gameService.answer(player.getId(), sessionId, request);
    }

    @GetMapping("/solo/played-today")
    @Operation(summary = "Anciennes versions de l'app : sujets dont la limite globale du jour est atteinte",
            description = "Remplace par /solo/plays-today, qui donne le nombre de parties par sujet.")
    public List<Long> soloSubjectsPlayedToday(@AuthenticationPrincipal UserPrincipal player,
            HttpServletRequest http) {
        return gameService.soloSubjectsPlayedToday(player.getId(), RequestContext.deviceId(http));
    }

    @GetMapping("/solo/plays-today")
    @Operation(summary = "Parties solo jouees aujourd'hui, sujet par sujet",
            description = "Comptees comme pour la limite du jour : le joueur, ses comptes lies et cet appareil. "
                    + "Parties restantes d'un quiz = soloDailyPlays du quiz (0 = illimite) moins played.")
    public List<GameService.SubjectPlays> soloPlaysToday(@AuthenticationPrincipal UserPrincipal player,
            HttpServletRequest http) {
        return gameService.soloPlaysToday(player.getId(), RequestContext.deviceId(http));
    }

    @GetMapping("/solo/first-game-offer")
    @Operation(summary = "Premiere partie solo offerte : la prochaine partie solo payante du joueur l'est-elle ?",
            description = "Interrupteur de l'ecran App joueur ; une fois par compte et par groupe de comptes "
                    + "lies par appareil. Le sans-faute rapporte le prix complet.")
    public FirstGameOffer firstGameOffer(@AuthenticationPrincipal UserPrincipal player) {
        return new FirstGameOffer(firstSoloOfferService.offeredTo(player.getId()));
    }

    public record FirstGameOffer(boolean offered) {
    }

    @GetMapping("/solo/payout-terms")
    @Operation(summary = "Accord du paiement des retraits par tranches : a accepter avant le solo ?",
            description = "required : le joueur a deja fait un sans-faute en solo et n'a pas accepte la "
                    + "version en cours du texte. Sans accord, une partie solo est refusee "
                    + "(SOLO_PAYOUT_TERMS_REQUIRED).")
    public PayoutTermsService.Status payoutTerms(@AuthenticationPrincipal UserPrincipal player) {
        return payoutTermsService.status(player.getId());
    }

    @PostMapping("/solo/payout-terms")
    @Operation(summary = "Accepter que RAF puisse verser les retraits en plusieurs fois",
            description = "version : celle du texte lu, renvoyee par GET. Une version perimee est refusee.")
    public PayoutTermsService.Status acceptPayoutTerms(@AuthenticationPrincipal UserPrincipal player,
            @RequestBody PayoutTermsAcceptance request) {
        return payoutTermsService.accept(player.getId(), request.version());
    }

    public record PayoutTermsAcceptance(int version) {
    }

    @GetMapping("/sessions")
    @Operation(summary = "Mes parties sur un quiz, avec mon meilleur score")
    public List<GameResultResponse> mySessions(@AuthenticationPrincipal UserPrincipal player,
            @RequestParam Long quizId) {
        return gameService.mySessions(player.getId(), quizId);
    }

    @GetMapping("/{sessionId}/review")
    @Operation(summary = "Corrige : juste, fausse ou sans reponse par question, sans enonce ni reponse "
            + "(disponible a la cloture du quiz)")
    public GameOutcomeResponse review(@AuthenticationPrincipal UserPrincipal player,
            @PathVariable Long sessionId) {
        return gameService.outcome(player.getId(), sessionId);
    }
}
