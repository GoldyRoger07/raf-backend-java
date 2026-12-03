-- Chasse aux cles (BountyService), facon Ready Player One.
--
-- Une prime en HTG et des cles cachees dans des quiz solo. Un sans-faute sur une partie
-- solo PAYANTE, lancee apres le placement de la cle, donne la cle au joueur (une fois par
-- joueur et par cle). Rien n'indique au joueur qu'un quiz contient une cle. Le premier qui
-- a toutes les cles gagne la prime, versee sur son solde de gains (transaction PRIZE,
-- reference "Bounty") apres validation du SUPER_ADMIN, ou tout de suite si
-- app.bounty.auto_payout est allume.
--
-- Une seule prime en cours (RUNNING) a la fois. Les compteurs de cles sont propres a une
-- prime : la suivante repart de 0, l'historique reste (tableau d'honneur).
--
-- Reglages : app.bounty.name, app.bounty.subtitle (textes de l'app), app.bounty.auto_payout
-- (coupe par defaut).

CREATE TABLE bounties (
    id                    BIGINT AUTO_INCREMENT PRIMARY KEY,
    -- Nom interne au back-office (« Prime de decembre ») ; l'app affiche le nom general.
    title                 VARCHAR(120) NOT NULL,
    amount_htg            BIGINT       NOT NULL,
    -- TRUE : la cle n n'est collectable qu'avec les cles 1 a n-1.
    in_order              BOOLEAN      NOT NULL DEFAULT TRUE,
    -- DRAFT, RUNNING, WON, CANCELLED.
    status                VARCHAR(16)  NOT NULL,
    started_at            DATETIME(6)  NULL,
    finished_at           DATETIME(6)  NULL,
    winner_user_id        BIGINT       NULL,
    -- Versement de la prime : PENDING (en attente du SUPER_ADMIN), PAID ; null sans gagnant.
    payout_status         VARCHAR(16)  NULL,
    payout_transaction_id BIGINT       NULL,
    paid_by_id            BIGINT       NULL,
    paid_at               DATETIME(6)  NULL,
    cancel_reason         VARCHAR(255) NULL,
    created_by_id         BIGINT       NULL,
    created_at            DATETIME(6)  NOT NULL,
    updated_at            DATETIME(6)  NOT NULL,
    KEY ix_bounties_status (status),
    CONSTRAINT fk_bounties_winner FOREIGN KEY (winner_user_id) REFERENCES users (id),
    CONSTRAINT fk_bounties_payout FOREIGN KEY (payout_transaction_id) REFERENCES wallet_transactions (id)
);

CREATE TABLE bounty_keys (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    bounty_id  BIGINT       NOT NULL,
    -- Ordre de la cle (1, 2, 3...).
    position   INT          NOT NULL,
    name       VARCHAR(60)  NOT NULL,
    -- Couleur CSS (#RRGGBB).
    color      VARCHAR(7)   NOT NULL,
    -- Indice facultatif affiche dans l'app, sans nommer le quiz.
    hint       VARCHAR(500) NULL,
    -- Quiz solo ou la cle est cachee ; null : pas encore placee.
    quiz_id    BIGINT       NULL,
    -- Seules les parties lancees depuis ce moment comptent.
    placed_at  DATETIME(6)  NULL,
    created_at DATETIME(6)  NOT NULL,
    updated_at DATETIME(6)  NOT NULL,
    UNIQUE KEY uk_bounty_keys_position (bounty_id, position),
    UNIQUE KEY uk_bounty_keys_quiz (bounty_id, quiz_id),
    KEY ix_bounty_keys_quiz (quiz_id),
    CONSTRAINT fk_bounty_keys_bounty FOREIGN KEY (bounty_id) REFERENCES bounties (id) ON DELETE CASCADE,
    CONSTRAINT fk_bounty_keys_quiz FOREIGN KEY (quiz_id) REFERENCES quizzes (id)
);

CREATE TABLE bounty_key_finds (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    bounty_id  BIGINT      NOT NULL,
    key_id     BIGINT      NOT NULL,
    user_id    BIGINT      NOT NULL,
    session_id BIGINT      NOT NULL,
    found_at   DATETIME(6) NOT NULL,
    UNIQUE KEY uk_bounty_key_finds (key_id, user_id),
    KEY ix_bounty_key_finds_user (bounty_id, user_id),
    KEY ix_bounty_key_finds_session (session_id),
    CONSTRAINT fk_bounty_key_finds_bounty FOREIGN KEY (bounty_id) REFERENCES bounties (id) ON DELETE CASCADE,
    CONSTRAINT fk_bounty_key_finds_key FOREIGN KEY (key_id) REFERENCES bounty_keys (id),
    CONSTRAINT fk_bounty_key_finds_user FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_bounty_key_finds_session FOREIGN KEY (session_id) REFERENCES game_sessions (id)
);
