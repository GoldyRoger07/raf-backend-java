package com.raikiservice.raf.game;

import java.util.List;

import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.game.service.ScoreCommentService;
import com.raikiservice.raf.game.service.ScoreCommentService.Bank;
import com.raikiservice.raf.support.IntegrationTest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Banque des commentaires de fin de partie, modifiable au back-office. */
class ScoreCommentTest extends IntegrationTest {

    @Autowired private ScoreCommentService service;

    private Bank initial;

    @BeforeEach
    void keep() {
        initial = service.bank();
    }

    @AfterEach
    void restore() {
        service.replace(null, initial);
    }

    @Test
    void theDefaultBankHasCommentsForEveryBand() {
        assertThat(initial.low()).isNotEmpty();
        assertThat(initial.mid()).isNotEmpty();
        assertThat(initial.high()).isNotEmpty();
    }

    @Test
    void theBankIsReplacedInOrderWithoutBlanksOrDuplicates() {
        Bank saved = service.replace(null, new Bank(
                List.of(" Raté ! ", "", "Encore !", "Raté !"),
                List.of("Moyen"),
                List.of("Top", "Génial")));

        assertThat(saved.low()).containsExactly("Raté !", "Encore !");
        assertThat(saved.mid()).containsExactly("Moyen");
        assertThat(saved.high()).containsExactly("Top", "Génial");
        assertThat(service.bank()).isEqualTo(saved);
    }

    @Test
    void anEmptyBandOrATooLongCommentIsRefused() {
        assertThatThrownBy(() -> service.replace(null, new Bank(List.of("a"), List.of(" "), List.of("b"))))
                .isInstanceOf(ApiException.class).hasMessageContaining("50 à 60 %");
        assertThatThrownBy(() -> service.replace(null, new Bank(List.of("a"), List.of("b"),
                List.of("x".repeat(ScoreCommentService.TEXT_MAX + 1)))))
                .isInstanceOf(ApiException.class);
        assertThat(service.bank()).isEqualTo(initial);
    }
}
