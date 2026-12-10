package com.raikiservice.raf.quiz.web;

import com.raikiservice.raf.quiz.web.dto.PerfectCooldownDto;
import com.raikiservice.raf.quiz.web.dto.HiddenFlagDto;
import com.raikiservice.raf.common.web.TestFlagDto;
import java.util.List;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.quiz.domain.GameMode;
import com.raikiservice.raf.quiz.domain.QuizStatus;
import com.raikiservice.raf.quiz.service.AdminQuizFilter;
import com.raikiservice.raf.quiz.service.QuizService;
import com.raikiservice.raf.quiz.service.RewardService;
import com.raikiservice.raf.quiz.service.SoloEconomicsService;
import com.raikiservice.raf.quiz.service.SoloQuizStatsService;
import com.raikiservice.raf.quiz.service.VoteService;
import com.raikiservice.raf.quiz.web.dto.AntiFraudFlagDto;
import com.raikiservice.raf.quiz.web.dto.CashbackPercentDto;
import com.raikiservice.raf.quiz.web.dto.SoloDailyPlaysDto;
import com.raikiservice.raf.quiz.web.dto.CancelQuizDto;
import com.raikiservice.raf.quiz.web.dto.DifficultyMixDto;
import com.raikiservice.raf.quiz.web.dto.QuizDto;
import com.raikiservice.raf.quiz.web.dto.QuizResponse;
import com.raikiservice.raf.quiz.web.dto.RewardTierDto;
import com.raikiservice.raf.quiz.web.dto.SoloQuizDto;
import com.raikiservice.raf.quiz.web.dto.SoloTermsDto;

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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin/quizzes")
@RequiredArgsConstructor
@Tag(name = "Administration - Quiz")
public class AdminQuizController {

    private final QuizService quizService;
    private final RewardService rewardService;
    private final SoloEconomicsService soloEconomicsService;
    private final VoteService voteService;
    private final SoloQuizStatsService soloQuizStatsService;

    @PostMapping
    @Operation(summary = "Creer un quiz de groupe en brouillon")
    public ResponseEntity<QuizResponse> create(@AuthenticationPrincipal UserPrincipal admin,
            @Valid @RequestBody QuizDto request) {
        Long id = quizService.create(admin.getId(), request).getId();
        return ResponseEntity.status(HttpStatus.CREATED).body(quizService.view(id));
    }

    @PutMapping("/{id}")
    @Operation(summary = "Modifier un quiz de groupe encore en brouillon")
    public QuizResponse update(@AuthenticationPrincipal UserPrincipal admin,
            @PathVariable Long id, @Valid @RequestBody QuizDto request) {
        quizService.update(admin.getId(), id, request);
        return quizService.view(id);
    }

    @PostMapping("/solo")
    @Operation(summary = "Creer un quiz solo en brouillon")
    public ResponseEntity<QuizResponse> createSolo(@AuthenticationPrincipal UserPrincipal admin,
            @Valid @RequestBody SoloQuizDto request) {
        Long id = quizService.createSolo(admin.getId(), request).getId();
        return ResponseEntity.status(HttpStatus.CREATED).body(quizService.view(id));
    }

    @PutMapping("/solo/{id}")
    @Operation(summary = "Modifier un quiz solo encore en brouillon")
    public QuizResponse updateSolo(@AuthenticationPrincipal UserPrincipal admin,
            @PathVariable Long id, @Valid @RequestBody SoloQuizDto request) {
        quizService.updateSolo(admin.getId(), id, request);
        return quizService.view(id);
    }

    @PutMapping("/solo/{id}/terms")
    @Operation(summary = "Changer le prix, la prime, le nombre de questions ou le temps par question d'un quiz solo ouvert",
            description = "Prend effet des la prochaine partie ; les parties passees et en cours gardent leurs "
                    + "valeurs. Estimation perdante : 409 SOLO_TERMS_UNPROFITABLE sauf confirmUnprofitable. "
                    + "Nombre de questions change : le classement du quiz repart de zero.")
    public QuizResponse changeSoloTerms(@AuthenticationPrincipal UserPrincipal admin,
            @PathVariable Long id, @Valid @RequestBody SoloTermsDto request) {
        quizService.changeSoloTerms(admin.getId(), id, request);
        return quizService.view(id);
    }

    @GetMapping("/{id}/solo-economics/preview")
    @Operation(summary = "Bilan estime d'un quiz solo avec d'autres prix, prime et nombre de questions")
    public SoloEconomicsService.SoloEconomics previewSoloTerms(@PathVariable Long id,
            @RequestParam int entryPriceCredits, @RequestParam long prizeHtg, @RequestParam int questionsPerGame) {
        return soloEconomicsService.previewForQuiz(quizService.require(id), entryPriceCredits, prizeHtg,
                questionsPerGame);
    }

    /** Activite des quiz solo d'un statut : parties, sans-fautes, recettes et prix verses. */
    @GetMapping("/solo/stats")
    @Operation(summary = "Activite des quiz solo, avec filtres (sans-faute, resultat, sujet) et tri")
    public SoloQuizStatsService.StatsPage soloStats(
            @RequestParam(defaultValue = "RUNNING") QuizStatus status,
            @RequestParam(defaultValue = "ALL_TIME") SoloQuizStatsService.Period period,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(defaultValue = "ALL") SoloQuizStatsService.PerfectFilter perfect,
            @RequestParam(defaultValue = "ALL") SoloQuizStatsService.ResultFilter result,
            @RequestParam(defaultValue = "RECENT") SoloQuizStatsService.Sort sort,
            @PageableDefault(size = 20) Pageable pageable) {
        return soloQuizStatsService.stats(new SoloQuizStatsService.Filters(status, period, q, categoryId,
                perfect, result, sort), pageable);
    }

    /**
     * Simulation pendant la saisie d'un quiz solo : taux de sans-faute estime sur
     * les questions publiees du sujet, et marge attendue par partie.
     */
    @GetMapping("/solo/economics")
    @Operation(summary = "Simuler le bilan d'un quiz solo avant de l'enregistrer")
    public SoloEconomicsService.SoloEconomics previewSoloEconomics(@RequestParam Long categoryId,
            @RequestParam int entryPriceCredits, @RequestParam long prizeHtg,
            @RequestParam int questionsPerGame,
            @RequestParam(required = false) Integer easyPercent,
            @RequestParam(required = false) Integer mediumPercent,
            @RequestParam(required = false) Integer hardPercent) {
        return soloEconomicsService.preview(categoryId, entryPriceCredits, prizeHtg, questionsPerGame,
                DifficultyMixDto.toMix(easyPercent, mediumPercent, hardPercent));
    }

    @GetMapping("/{id}/solo-economics")
    @Operation(summary = "Bilan d'un quiz solo : estimation, et taux observe une fois ouvert")
    public SoloEconomicsService.SoloEconomics soloEconomics(@PathVariable Long id) {
        return soloEconomicsService.forQuiz(quizService.require(id));
    }

    @PostMapping("/{id}/duplicate")
    @Operation(summary = "Copier un quiz (quel que soit son etat) dans un nouveau brouillon")
    public ResponseEntity<QuizResponse> duplicate(@AuthenticationPrincipal UserPrincipal admin,
            @PathVariable Long id) {
        Long copyId = quizService.duplicate(admin.getId(), id).getId();
        return ResponseEntity.status(HttpStatus.CREATED).body(quizService.view(copyId));
    }

    @PostMapping("/{id}/pool/add-new")
    @Operation(summary = "Quiz solo ouvert : ajouter au vivier les questions publiees depuis son ouverture",
            description = "Aucune question n'est retiree. Reserve au mode solo.")
    public QuizResponse addNewQuestionsToSoloPool(@AuthenticationPrincipal UserPrincipal admin,
            @PathVariable Long id) {
        quizService.addNewQuestionsToSoloPool(admin.getId(), id);
        return quizService.view(id);
    }

    @PostMapping("/{id}/close")
    @Operation(summary = "Fermer un quiz solo : plus aucune partie ne peut y etre lancee")
    public QuizResponse closeSolo(@AuthenticationPrincipal UserPrincipal admin,
            @PathVariable Long id) {
        quizService.closeSolo(admin.getId(), id);
        return quizService.view(id);
    }

    @GetMapping
    @Operation(summary = "Lister les quiz par statut, et eventuellement par mode de jeu",
            description = "Recherche dans le titre et le theme, filtres cumulables. Tris : title, "
                    + "category, ticketPrice, players, deadline, createdAt (par defaut les plus recents).")
    public Page<QuizResponse> list(@RequestParam(defaultValue = "DRAFT") QuizStatus status,
            @RequestParam(required = false) GameMode mode,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Long categoryId,
            @RequestParam(required = false) Boolean free,
            @RequestParam(required = false) Boolean test,
            @PageableDefault(size = 20) Pageable pageable) {
        return quizService.viewByStatus(status, mode, new AdminQuizFilter(q, categoryId, free, test), pageable);
    }

    @GetMapping("/{id}")
    @Operation(summary = "Consulter un quiz")
    public QuizResponse get(@PathVariable Long id) {
        return quizService.view(id);
    }

    @PostMapping("/{id}/test")
    @Operation(summary = "Marquer ou demarquer un quiz de test (invisible des joueurs, hors comptabilite)")
    public QuizResponse setTest(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long id,
            @RequestBody TestFlagDto request) {
        quizService.setTest(admin.getId(), id, request.test());
        return quizService.view(id);
    }

    @PostMapping("/{id}/perfect-cooldown")
    @Operation(summary = "Solo : cacher le quiz a un joueur pendant un delai apres son sans-faute",
            description = "minutes : delai compte depuis le dernier sans-faute du joueur ; null pour desactiver. "
                    + "Modifiable a tout moment, sans-fautes passes compris. Le staff n'est pas concerne.")
    public QuizResponse setPerfectCooldown(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long id,
            @Valid @RequestBody PerfectCooldownDto request) {
        quizService.setPerfectCooldown(admin.getId(), id, request.minutes());
        return quizService.view(id);
    }

    @PostMapping("/{id}/anti-fraud")
    @Operation(summary = "Solo : activer ou couper l'anti-fraude sur ce quiz",
            description = "Coupe par defaut. Active : aucun joueur (hors staff) ne peut faire de sans-faute "
                    + "sur ce quiz. Coupe : les joueurs de la liste anti-fraude, ou tous si l'interrupteur "
                    + "pour tous est active, restent vises (OU). "
                    + "Modifiable a tout moment : seules les parties lancees ensuite changent.")
    public QuizResponse setAntiFraud(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long id,
            @RequestBody AntiFraudFlagDto request) {
        quizService.setAntiFraud(admin.getId(), id, request.enabled());
        return quizService.view(id);
    }

    @PostMapping("/{id}/cashback")
    @Operation(summary = "Solo : cashback du quasi sans-faute sur ce quiz",
            description = "percent : null pour le taux global, 0 pour aucun cashback, 1 a 100 pour un taux "
                    + "propre (% du prix d'entree rendu en credits pour une seule erreur). Modifiable a tout "
                    + "moment ; sans effet tant que l'interrupteur general est coupe.")
    public QuizResponse setCashback(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long id,
            @Valid @RequestBody CashbackPercentDto request) {
        quizService.setCashbackPercent(admin.getId(), id, request.percent());
        return quizService.view(id);
    }

    @PostMapping("/{id}/daily-plays")
    @Operation(summary = "Solo : parties par joueur, par sujet et par jour sur ce quiz",
            description = "plays : null pour la valeur globale (ecran App joueur), 0 pour illimite, 1 a 100 pour "
                    + "une limite propre. Partagee par les comptes lies et l'appareil. Modifiable a tout moment : "
                    + "lue au lancement de chaque partie.")
    public QuizResponse setDailyPlays(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long id,
            @Valid @RequestBody SoloDailyPlaysDto request) {
        quizService.setSoloDailyPlays(admin.getId(), id, request.plays());
        return quizService.view(id);
    }

    @PostMapping("/{id}/difficulty-mix")
    @Operation(summary = "Solo : part des questions faciles, moyennes et difficiles de chaque partie",
            description = "Pourcentages entiers dont le total vaut 100 ; les trois vides pour revenir au "
                    + "tirage libre. Modifiable a tout moment : seules les parties lancees ensuite changent.")
    public QuizResponse setDifficultyMix(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long id,
            @Valid @RequestBody DifficultyMixDto request) {
        quizService.setDifficultyMix(admin.getId(), id, request.toMix());
        return quizService.view(id);
    }

    @PostMapping("/{id}/hidden")
    @Operation(summary = "Masquer ou demasquer un quiz aux joueurs, sans changer son statut",
            description = "Masque : hors des listes de l'app, plus de nouveau ticket ni de nouvelle partie "
                    + "solo. Ceux qui ont deja un ticket le voient et jouent normalement.")
    public QuizResponse setHidden(@AuthenticationPrincipal UserPrincipal admin, @PathVariable Long id,
            @RequestBody HiddenFlagDto request) {
        quizService.setHidden(admin.getId(), id, request.hidden());
        return quizService.view(id);
    }

    @PostMapping("/{id}/rewards")
    @Operation(summary = "Definir les tranches de recompense")
    public QuizResponse configureRewards(@AuthenticationPrincipal UserPrincipal admin,
            @PathVariable Long id, @Valid @RequestBody List<RewardTierDto> tiers) {
        rewardService.configure(admin.getId(), quizService.require(id), tiers);
        return quizService.view(id);
    }

    /**
     * Bilan previsionnel : cagnotte totale, seuil de rentabilite, marge au seuil
     * minimum. A consulter avant de publier, puisque les montants sont fixes et
     * que seul le seuil de joueurs protege l'operation.
     */
    @GetMapping("/{id}/economics")
    @Operation(summary = "Bilan financier previsionnel du quiz")
    public RewardService.Economics economics(@PathVariable Long id) {
        return rewardService.economics(quizService.require(id));
    }

    @PostMapping("/{id}/topics")
    @Operation(summary = "Definir les sujets soumis au vote")
    public QuizResponse configureTopics(@AuthenticationPrincipal UserPrincipal admin,
            @PathVariable Long id, @RequestBody List<Long> categoryIds) {
        quizService.configureTopics(admin.getId(), id, categoryIds);
        return quizService.view(id);
    }

    @PostMapping("/{id}/publish")
    @Operation(summary = "Publier le quiz : mise en vente des tickets (groupe) ou ouverture au jeu (solo)")
    public QuizResponse publish(@AuthenticationPrincipal UserPrincipal admin,
            @PathVariable Long id,
            @RequestParam(required = false) Integer voteDurationMinutes,
            @RequestParam(required = false) Boolean notifyPlayers) {
        quizService.publish(admin.getId(), id, voteDurationMinutes, notifyPlayers);
        return quizService.view(id);
    }

    @PostMapping("/{id}/close-vote")
    @Operation(summary = "Arreter le sujet : suivre le vote ou imposer un choix")
    public QuizResponse closeVote(@AuthenticationPrincipal UserPrincipal admin,
            @PathVariable Long id,
            @RequestParam(required = false) Long overrideTopicId) {
        voteService.closeVote(admin.getId(), id, overrideTopicId);
        return quizService.view(id);
    }

    @PostMapping("/{id}/start")
    @Operation(summary = "Demarrer manuellement un quiz programme")
    public QuizResponse start(@AuthenticationPrincipal UserPrincipal admin,
            @PathVariable Long id) {
        quizService.start(admin.getId(), id);
        return quizService.view(id);
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary = "Annuler le quiz et rembourser tous les tickets")
    public QuizResponse cancel(@AuthenticationPrincipal UserPrincipal admin,
            @PathVariable Long id, @Valid @RequestBody CancelQuizDto request) {
        quizService.cancel(admin.getId(), id, request.reason());
        return quizService.view(id);
    }
}
