-- Likes et commentaires des joueurs (CommunityService).
--
-- Generique : une cible est un couple (target_type, target_id). Types au lancement :
-- NEWS (news_posts) et QUIZ (quizzes) ; COMMENT sert aux likes d'un commentaire.
--
-- Controles, du plus large au plus fin (le plus restrictif l'emporte) :
--   - interrupteur general app.community.enabled (coupe par defaut) ;
--   - par type : app.community.<type>.comments / app.community.<type>.likes ;
--   - par element : community_targets (absent = OPEN, likes actifs) ;
--   - par joueur : community_bans (interdiction de commenter, until null = definitive).
-- Limites (reglages) : app.community.max_length, app.community.min_interval_seconds,
-- app.community.daily_limit.

CREATE TABLE community_targets (
    target_type    VARCHAR(16) NOT NULL,
    target_id      BIGINT      NOT NULL,
    -- OPEN : on lit et on ecrit ; LOCKED : on lit seulement ; CLOSED : fil masque.
    comments_state VARCHAR(16) NOT NULL DEFAULT 'OPEN',
    likes_enabled  BOOLEAN     NOT NULL DEFAULT TRUE,
    updated_by_id  BIGINT      NULL,
    updated_at     DATETIME(6) NOT NULL,
    PRIMARY KEY (target_type, target_id)
);

CREATE TABLE community_comments (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    target_type     VARCHAR(16)   NOT NULL,
    target_id       BIGINT        NOT NULL,
    -- Reponse a un commentaire de premier niveau (jamais a une reponse).
    parent_id       BIGINT        NULL,
    user_id         BIGINT        NOT NULL,
    body            VARCHAR(2000) NOT NULL,
    -- VISIBLE, PENDING (en attente de validation), HIDDEN (masque par le staff),
    -- DELETED (retire par son auteur).
    status          VARCHAR(16)   NOT NULL,
    -- Reponse officielle du staff (badge RAF).
    official        BOOLEAN       NOT NULL DEFAULT FALSE,
    pinned          BOOLEAN       NOT NULL DEFAULT FALSE,
    edited_at       DATETIME(6)   NULL,
    moderated_by_id BIGINT        NULL,
    moderated_at    DATETIME(6)   NULL,
    moderation_note VARCHAR(500)  NULL,
    created_at      DATETIME(6)   NOT NULL,
    updated_at      DATETIME(6)   NOT NULL,
    CONSTRAINT fk_community_comments_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_community_comments_parent FOREIGN KEY (parent_id) REFERENCES community_comments (id)
);

CREATE INDEX ix_community_comments_target ON community_comments (target_type, target_id, parent_id, status, created_at);
CREATE INDEX ix_community_comments_user ON community_comments (user_id, created_at);
CREATE INDEX ix_community_comments_status ON community_comments (status, created_at);

CREATE TABLE community_likes (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    target_type VARCHAR(16) NOT NULL,
    target_id   BIGINT      NOT NULL,
    user_id     BIGINT      NOT NULL,
    created_at  DATETIME(6) NOT NULL,
    CONSTRAINT uk_community_likes UNIQUE (target_type, target_id, user_id),
    CONSTRAINT fk_community_likes_user FOREIGN KEY (user_id) REFERENCES users (id)
);

CREATE TABLE community_bans (
    user_id       BIGINT       NOT NULL PRIMARY KEY,
    -- Null : interdiction definitive.
    until         DATETIME(6)  NULL,
    reason        VARCHAR(500) NULL,
    created_by_id BIGINT       NULL,
    created_at    DATETIME(6)  NOT NULL,
    CONSTRAINT fk_community_bans_user FOREIGN KEY (user_id) REFERENCES users (id)
);
