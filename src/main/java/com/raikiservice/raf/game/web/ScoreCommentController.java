package com.raikiservice.raf.game.web;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.game.service.ScoreCommentService;
import com.raikiservice.raf.game.service.ScoreCommentService.Bank;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Commentaires de fin de partie selon la note : lecture publique pour l'app,
 * modification au back-office (regle de /api/admin/** : ADMIN et SUPER_ADMIN).
 */
@RestController
@RequiredArgsConstructor
@Tag(name = "Commentaires de fin de partie")
public class ScoreCommentController {

    private final ScoreCommentService scoreCommentService;

    @GetMapping("/api/public/score-comments")
    @Operation(summary = "Banque des commentaires par plage de note (sous 50 %, 50 a 60 %, au-dessus)")
    public Bank bank() {
        return scoreCommentService.bank();
    }

    @GetMapping("/api/admin/score-comments")
    @Operation(summary = "Banque des commentaires de fin de partie")
    public Bank adminBank() {
        return scoreCommentService.bank();
    }

    @PutMapping("/api/admin/score-comments")
    @Operation(summary = "Remplacer la banque des commentaires (trace au journal d'audit)")
    public Bank replace(@AuthenticationPrincipal UserPrincipal admin, @RequestBody Bank bank) {
        return scoreCommentService.replace(admin.getId(), bank);
    }
}
