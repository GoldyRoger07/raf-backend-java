package com.raikiservice.raf.bounty.web;

import com.raikiservice.raf.auth.security.UserPrincipal;
import com.raikiservice.raf.bounty.service.BountyService;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.HuntResponse;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Chasse aux cles vue par le joueur. Ne dit jamais dans quel quiz se cache une cle. */
@RestController
@RequestMapping("/api/bounty")
@RequiredArgsConstructor
@Tag(name = "Chasse aux cles")
public class BountyController {

    private final BountyService bountyService;

    @GetMapping
    @Operation(summary = "Prime affichee, cles et indices, classement, ma place, tableau d'honneur")
    public HuntResponse hunt(@AuthenticationPrincipal UserPrincipal player) {
        return bountyService.hunt(player.getId());
    }
}
