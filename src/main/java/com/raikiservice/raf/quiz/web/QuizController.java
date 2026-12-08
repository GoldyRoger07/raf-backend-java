package com.raikiservice.raf.quiz.web;

import java.util.Optional;
import java.util.OptionalInt;

import com.raikiservice.raf.fraud.service.SoloAdjustment;
import com.raikiservice.raf.subscription.service.SubscriptionService;

import com.raikiservice.raf.fraud.service.FraudProfileService;
import com.raikiservice.raf.quiz.service.QuizAccess;
import java.util.List;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.quiz.domain.GameMode;
import com.raikiservice.raf.quiz.service.QuizService;
import com.raikiservice.raf.quiz.service.TicketService;
import com.raikiservice.raf.quiz.service.VoteService;
import com.raikiservice.raf.quiz.web.dto.PurchaseTicketDto;
import com.raikiservice.raf.quiz.web.dto.QuizResponse;
import com.raikiservice.raf.quiz.web.dto.TicketResponse;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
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

/** Vue joueur des quiz : consultation, achat de ticket, vote du sujet. */
@RestController
@RequestMapping("/api/quizzes")
@RequiredArgsConstructor
@Tag(name = "Quiz")
public class QuizController {

    private final QuizService quizService;
    private final TicketService ticketService;
    private final VoteService voteService;
    private final QuizAccess quizAccess;
    private final FraudProfileService fraudProfileService;
    private final SubscriptionService subscriptionService;

    @GetMapping
    @Operation(summary = "Lister les quiz visibles d'un mode de jeu (En groupe par defaut)")
    public Page<QuizResponse> list(@AuthenticationPrincipal UserPrincipal player,
            @RequestParam(defaultValue = "GROUP") GameMode mode,
            @PageableDefault(size = 20) Pageable pageable) {
        Page<QuizResponse> page = quizService.viewVisible(mode, quizAccess.seesTestQuizzes(idOf(player)),
                idOf(player), pageable).map(QuizResponse::forPlayers);
        Optional<SoloAdjustment> adjustment = fraudProfileService.adjustmentFor(idOf(player));
        Page<QuizResponse> adjusted = adjustment.map(a -> page.map(quiz -> quiz.adjustedFor(a))).orElse(page);
        OptionalInt plays = subscriptionPlays(player, adjustment);
        return plays.isPresent() ? adjusted.map(quiz -> quiz.forSubscription(plays.getAsInt())) : adjusted;
    }

    /**
     * Mode abonnement : parties par sujet et par jour du plan du joueur (Gratuit sans
     * connexion), plafond d'un profil fraudeur compris. Vide hors mode abonnement.
     */
    private OptionalInt subscriptionPlays(UserPrincipal player, Optional<SoloAdjustment> adjustment) {
        if (!subscriptionService.enabled()) {
            return OptionalInt.empty();
        }
        Long id = idOf(player);
        int plays = (id == null ? subscriptionService.plan(SubscriptionService.FREE)
                : subscriptionService.currentPlan(id)).dailyPlays();
        return OptionalInt.of(adjustment.map(a -> a.dailyPlays(plays)).orElse(plays));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Consulter un quiz")
    public QuizResponse get(@AuthenticationPrincipal UserPrincipal player, @PathVariable Long id) {
        quizAccess.assertVisible(quizService.require(id), idOf(player));
        return adjusted(quizService.view(id), player);
    }

    /**
     * Solo : un joueur suspecte de fraude voit les valeurs qu'il jouera et paiera. Jamais
     * le reglage anti-fraude du quiz.
     */
    private QuizResponse adjusted(QuizResponse quiz, UserPrincipal player) {
        QuizResponse shown = quiz.forPlayers();
        Optional<SoloAdjustment> adjustment = fraudProfileService.adjustmentFor(idOf(player));
        QuizResponse adjusted = adjustment.map(shown::adjustedFor).orElse(shown);
        OptionalInt plays = subscriptionPlays(player, adjustment);
        return plays.isPresent() ? adjusted.forSubscription(plays.getAsInt()) : adjusted;
    }

    private static Long idOf(UserPrincipal player) {
        return player == null ? null : player.getId();
    }

    @PostMapping("/{id}/tickets")
    @Operation(summary = "Acheter un ticket (1 ticket = 1 partie)")
    public ResponseEntity<TicketResponse> purchase(@AuthenticationPrincipal UserPrincipal player,
            @PathVariable Long id, @Valid @RequestBody PurchaseTicketDto request) {

        TicketResponse response = ticketService.purchase(
                player.getId(), id, request.idempotencyKey());

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping("/{id}/tickets")
    @Operation(summary = "Mes tickets pour ce quiz")
    public List<TicketResponse> myTickets(@AuthenticationPrincipal UserPrincipal player,
            @PathVariable Long id) {
        return ticketService.myTicketsForQuiz(player.getId(), id);
    }

    @PostMapping("/{id}/vote/{topicId}")
    @Operation(summary = "Voter pour un sujet (detenteurs de ticket uniquement)")
    public QuizResponse vote(@AuthenticationPrincipal UserPrincipal player,
            @PathVariable Long id, @PathVariable Long topicId) {
        voteService.vote(player.getId(), id, topicId);
        return adjusted(quizService.view(id), player);
    }
}
