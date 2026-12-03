package com.raikiservice.raf.community.service;

import java.sql.Timestamp;
import java.text.Normalizer;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import com.raikiservice.raf.common.audit.AuditService;
import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.community.web.dto.CommunityDtos.BannedWord;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Mots interdits : un commentaire qui en contient un attend la validation du staff.
 *
 * <p>Comparaison en mots entiers, sans accents, majuscules ni ponctuation : « con » ne
 * bloque pas « concours ». Une expression de plusieurs mots est acceptee.
 */
@Service
@RequiredArgsConstructor
public class BannedWordsService {

    private static final int WORD_MAX = 100;

    private final JdbcTemplate jdbc;
    private final AuditService auditService;

    @Transactional(readOnly = true)
    public List<BannedWord> list() {
        return jdbc.query("SELECT id, word, created_at FROM community_banned_words ORDER BY normalized",
                (rs, n) -> new BannedWord(rs.getLong("id"), rs.getString("word"),
                        CommunityService.instant(rs, "created_at")));
    }

    @Transactional
    public List<BannedWord> add(Long actorId, String rawWord) {
        String word = rawWord == null ? "" : rawWord.strip();
        String normalized = normalize(word);
        if (normalized.isEmpty() || word.length() > WORD_MAX) {
            throw new ApiException(ErrorCode.SETTING_INVALID,
                    "Un mot interdit contient au moins une lettre ou un chiffre, et au plus " + WORD_MAX
                            + " caracteres.");
        }
        try {
            jdbc.update("""
                    INSERT INTO community_banned_words (word, normalized, created_by_id, created_at)
                    VALUES (?, ?, ?, ?)
                    """, word, normalized, actorId, Timestamp.from(Instant.now()));
        } catch (DuplicateKeyException known) {
            throw new ApiException(ErrorCode.SETTING_INVALID, "Ce mot est deja dans la liste.");
        }
        auditService.record(actorId, "BANNED_WORD_ADDED", "BannedWord", null, null, word);
        return list();
    }

    @Transactional
    public void remove(Long actorId, Long id) {
        String word = jdbc.queryForList("SELECT word FROM community_banned_words WHERE id = ?", String.class, id)
                .stream().findFirst().orElseThrow(() -> ApiException.notFound("Mot"));
        jdbc.update("DELETE FROM community_banned_words WHERE id = ?", id);
        auditService.record(actorId, "BANNED_WORD_REMOVED", "BannedWord", String.valueOf(id), word, null);
    }

    /** Premier mot interdit trouve dans ce texte. */
    Optional<String> find(String body) {
        String text = " " + normalize(body) + " ";
        return jdbc.query("SELECT word, normalized FROM community_banned_words ORDER BY id",
                        (rs, n) -> new String[] {rs.getString("word"), rs.getString("normalized")}).stream()
                .filter(entry -> text.contains(" " + entry[1] + " "))
                .map(entry -> entry[0])
                .findFirst();
    }

    static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKD)
                .replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^\\p{L}\\p{N}]+", " ")
                .strip();
    }
}
