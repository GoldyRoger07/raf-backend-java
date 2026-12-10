package com.raikiservice.raf.game.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.raikiservice.raf.common.audit.AuditService;
import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Banque des commentaires affiches en fin de partie selon la note obtenue. Trois
 * plages : sous 50 %, de 50 % a 60 % inclus, au-dessus de 60 %. L'app tire un
 * commentaire au hasard dans la plage de la note. Modifiable au back-office
 * (ADMIN, SUPER_ADMIN), trace au journal d'audit.
 */
@Service
@RequiredArgsConstructor
public class ScoreCommentService {

    public static final int TEXT_MAX = 80;
    public static final int PER_BAND_MAX = 50;

    private final JdbcTemplate jdbc;
    private final AuditService auditService;

    /** {@code low} : sous 50 %, {@code mid} : 50 a 60 %, {@code high} : au-dessus de 60 %. */
    public record Bank(List<String> low, List<String> mid, List<String> high) {
    }

    @Transactional(readOnly = true)
    public Bank bank() {
        return new Bank(band("LOW"), band("MID"), band("HIGH"));
    }

    /** Remplace toute la banque d'un bloc. */
    @Transactional
    public Bank replace(Long actorId, Bank bank) {
        if (bank == null) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Banque de commentaires absente.");
        }
        Map<String, List<String>> bands = Map.of(
                "LOW", clean("sous 50 %", bank.low()),
                "MID", clean("de 50 à 60 %", bank.mid()),
                "HIGH", clean("au-dessus de 60 %", bank.high()));
        Bank before = bank();
        jdbc.update("DELETE FROM score_comments");
        bands.forEach((band, texts) -> {
            for (int i = 0; i < texts.size(); i++) {
                jdbc.update("INSERT INTO score_comments (band, text, position) VALUES (?, ?, ?)",
                        band, texts.get(i), i + 1);
            }
        });
        Bank after = bank();
        auditService.record(actorId, "SCORE_COMMENTS_UPDATED", "ScoreComments", "bank",
                describe(before), describe(after));
        return after;
    }

    private List<String> band(String band) {
        return jdbc.queryForList("SELECT text FROM score_comments WHERE band = ? ORDER BY position, id",
                String.class, band);
    }

    private static List<String> clean(String label, List<String> texts) {
        List<String> out = new ArrayList<>();
        if (texts != null) {
            for (String text : texts) {
                String t = text == null ? "" : text.trim();
                if (t.isEmpty()) {
                    continue;
                }
                if (t.length() > TEXT_MAX) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "Commentaire " + label
                            + " trop long (" + TEXT_MAX + " caractères maximum) : « " + t + " »");
                }
                if (!out.contains(t)) {
                    out.add(t);
                }
            }
        }
        if (out.isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR,
                    "Gardez au moins un commentaire pour les notes " + label + ".");
        }
        if (out.size() > PER_BAND_MAX) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR,
                    PER_BAND_MAX + " commentaires maximum pour les notes " + label + ".");
        }
        return out;
    }

    private static String describe(Bank bank) {
        String s = "low=" + bank.low() + " mid=" + bank.mid() + " high=" + bank.high();
        return s.length() > 4000 ? s.substring(0, 4000) : s;
    }
}
