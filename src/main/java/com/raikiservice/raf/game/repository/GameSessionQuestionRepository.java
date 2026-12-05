package com.raikiservice.raf.game.repository;

import java.time.LocalDate;
import java.util.List;

import com.raikiservice.raf.game.domain.GameSessionQuestion;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface GameSessionQuestionRepository extends JpaRepository<GameSessionQuestion, Long> {

    List<GameSessionQuestion> findBySessionIdOrderByPositionAsc(Long sessionId);

    int countBySessionId(Long sessionId);

    /**
     * Questions servies au joueur en solo sur ce sujet ce jour-la, toutes parties
     * comprises (terminees, en cours ou abandonnees) : a eviter s'il rejoue le sujet.
     */
    @Query("select distinct q.question.id from GameSessionQuestion q where q.session.user.id = :userId "
            + "and q.session.categoryId = :categoryId and q.session.soloDay = :day")
    List<Long> findSoloQuestionIdsOfDay(@Param("userId") Long userId, @Param("categoryId") Long categoryId,
            @Param("day") LocalDate day);
}
