-- Abonnements mensuels (SubscriptionService) : Gratuit, Chasseur, Legende.
--
-- Interrupteur app.subscription.enabled (« Mode abonnement »), coupe par defaut. Coupe,
-- rien ne change. Allume : le solo devient gratuit (ni prix d'entree ni prime de
-- sans-faute), les parties par sujet et par jour dependent du plan du joueur, et seuls
-- les abonnes payants collectent les cles de la chasse et peuvent la gagner. Cashback,
-- premiere partie offerte, disjoncteur et rappels freemium sont mis en veille.
--
-- Paiement en credits seulement, periodes de 30 jours, renouvellement automatique si le
-- solde suffit (coupable par le joueur). Montee de plan au prorata, descente a
-- l'echeance, jamais de remboursement.

CREATE TABLE subscription_plans (
    code           VARCHAR(20)  NOT NULL,
    name           VARCHAR(40)  NOT NULL,
    -- Prix mensuel en HTG ; paye en credits au taux du moment, arrondi au credit superieur.
    price_htg      BIGINT       NOT NULL,
    -- Parties solo par sujet et par jour ; 0 = illimite.
    daily_plays    INT          NOT NULL,
    -- Ordre des plans : 0 = Gratuit, puis du moins cher au plus cher.
    rank_no        INT          NOT NULL,
    -- Peut collecter les cles et gagner la prime.
    bounty         BOOLEAN      NOT NULL,
    -- Indices de cles visibles : 1 = public, 2 = abonnes, 3 = Legende.
    hint_level     INT          NOT NULL,
    -- Propose a la souscription (un plan coupe reste valable pour ses abonnes).
    active         BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_at     DATETIME(6)  NOT NULL,
    PRIMARY KEY (code),
    CONSTRAINT ck_subscription_plans_price CHECK (price_htg >= 0),
    CONSTRAINT ck_subscription_plans_plays CHECK (daily_plays >= 0)
) ENGINE = InnoDB;

INSERT INTO subscription_plans (code, name, price_htg, daily_plays, rank_no, bounty, hint_level, active, updated_at)
VALUES ('FREE', 'Gratuit', 0, 1, 0, FALSE, 1, TRUE, NOW(6)),
       ('CHASSEUR', 'Chasseur', 500, 5, 1, TRUE, 2, TRUE, NOW(6)),
       ('LEGENDE', 'Légende', 1000, 0, 2, TRUE, 3, TRUE, NOW(6));

-- Abonnement en cours d'un joueur (une ligne par joueur). Expire (period_end passe) :
-- le joueur est au plan Gratuit.
CREATE TABLE user_subscriptions (
    user_id          BIGINT       NOT NULL,
    plan_code        VARCHAR(20)  NOT NULL,
    period_start     DATETIME(6)  NOT NULL,
    period_end       DATETIME(6)  NOT NULL,
    -- Renouvellement automatique sur les credits a l'echeance.
    auto_renew       BOOLEAN      NOT NULL,
    -- Descente de plan programmee : prend effet a l'echeance.
    next_plan_code   VARCHAR(20)  NULL,
    -- PAID, GIFT (offert par le staff) ou PROMO (jours offerts par un code).
    source           VARCHAR(10)  NOT NULL,
    -- Echeance pour laquelle le rappel est deja parti.
    reminded_for     DATETIME(6)  NULL,
    -- Echeance deja traitee (renouvelee ou terminee) : un seul traitement.
    ended_for        DATETIME(6)  NULL,
    created_at       DATETIME(6)  NOT NULL,
    updated_at       DATETIME(6)  NOT NULL,
    PRIMARY KEY (user_id),
    KEY ix_user_subscriptions_end (period_end),
    KEY ix_user_subscriptions_plan (plan_code, period_end),
    CONSTRAINT fk_user_subscriptions_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_user_subscriptions_plan FOREIGN KEY (plan_code) REFERENCES subscription_plans (code),
    CONSTRAINT fk_user_subscriptions_next FOREIGN KEY (next_plan_code) REFERENCES subscription_plans (code)
) ENGINE = InnoDB;

-- Codes promo : soit un % de reduction sur le premier mois d'un plan, soit N jours
-- offerts d'un plan. Un code ne sert qu'une fois par joueur.
CREATE TABLE subscription_promo_codes (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    code             VARCHAR(30)  NOT NULL,
    -- DISCOUNT ou DAYS.
    kind             VARCHAR(10)  NOT NULL,
    -- DISCOUNT : plan vise (NULL = tous) ; DAYS : plan offert (obligatoire).
    plan_code        VARCHAR(20)  NULL,
    discount_percent INT          NULL,
    days             INT          NULL,
    -- NULL = sans limite.
    max_uses         INT          NULL,
    uses             INT          NOT NULL DEFAULT 0,
    expires_at       DATETIME(6)  NULL,
    active           BOOLEAN      NOT NULL DEFAULT TRUE,
    note             VARCHAR(255) NULL,
    created_by_id    BIGINT       NULL,
    created_at       DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_subscription_promo_code (code),
    CONSTRAINT fk_subscription_promo_plan FOREIGN KEY (plan_code) REFERENCES subscription_plans (code),
    CONSTRAINT fk_subscription_promo_creator FOREIGN KEY (created_by_id) REFERENCES users (id) ON DELETE SET NULL,
    CONSTRAINT ck_subscription_promo_discount CHECK (discount_percent IS NULL OR (discount_percent BETWEEN 1 AND 100)),
    CONSTRAINT ck_subscription_promo_days CHECK (days IS NULL OR (days BETWEEN 1 AND 365))
) ENGINE = InnoDB;

-- Historique : chaque souscription, renouvellement, montee, descente, offre, fin.
-- credits_paid > 0 : un debit SUBSCRIPTION du solde CREDIT (transaction_id).
CREATE TABLE subscription_events (
    id               BIGINT       NOT NULL AUTO_INCREMENT,
    user_id          BIGINT       NOT NULL,
    -- SUBSCRIBE, RENEW, UPGRADE, DOWNGRADE_SCHEDULED, DOWNGRADE_CANCELLED, DOWNGRADED,
    -- GIFT, PROMO_DAYS, EXPIRED, RENEW_FAILED, AUTO_RENEW_ON, AUTO_RENEW_OFF.
    kind             VARCHAR(30)  NOT NULL,
    plan_code        VARCHAR(20)  NOT NULL,
    previous_plan    VARCHAR(20)  NULL,
    price_htg        BIGINT       NOT NULL DEFAULT 0,
    credits_paid     BIGINT       NOT NULL DEFAULT 0,
    htg_rate         BIGINT       NULL,
    discount_percent INT          NULL,
    promo_code_id    BIGINT       NULL,
    transaction_id   BIGINT       NULL,
    period_start     DATETIME(6)  NULL,
    period_end       DATETIME(6)  NULL,
    -- Staff qui a offert l'abonnement.
    actor_id         BIGINT       NULL,
    reason           VARCHAR(255) NULL,
    created_at       DATETIME(6)  NOT NULL,
    PRIMARY KEY (id),
    KEY ix_subscription_events_user (user_id, created_at),
    KEY ix_subscription_events_kind (kind, created_at),
    KEY ix_subscription_events_tx (transaction_id),
    CONSTRAINT fk_subscription_events_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_subscription_events_promo FOREIGN KEY (promo_code_id) REFERENCES subscription_promo_codes (id) ON DELETE SET NULL,
    CONSTRAINT fk_subscription_events_tx FOREIGN KEY (transaction_id) REFERENCES wallet_transactions (id),
    CONSTRAINT fk_subscription_events_actor FOREIGN KEY (actor_id) REFERENCES users (id) ON DELETE SET NULL
) ENGINE = InnoDB;

CREATE TABLE subscription_promo_redemptions (
    promo_code_id    BIGINT       NOT NULL,
    user_id          BIGINT       NOT NULL,
    event_id         BIGINT       NULL,
    created_at       DATETIME(6)  NOT NULL,
    PRIMARY KEY (promo_code_id, user_id),
    CONSTRAINT fk_promo_redemptions_code FOREIGN KEY (promo_code_id) REFERENCES subscription_promo_codes (id) ON DELETE CASCADE,
    CONSTRAINT fk_promo_redemptions_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    CONSTRAINT fk_promo_redemptions_event FOREIGN KEY (event_id) REFERENCES subscription_events (id) ON DELETE SET NULL
) ENGINE = InnoDB;

-- Plan du joueur au lancement d'une partie solo, en mode abonnement (NULL sinon) : seules
-- les parties lancees pendant un abonnement donnent une cle.
ALTER TABLE game_sessions
    ADD COLUMN subscription_plan VARCHAR(20) NULL AFTER entry_transaction_id;

-- Indices supplementaires d'une cle : le 2e pour les abonnes, le 3e pour Legende.
ALTER TABLE bounty_keys
    ADD COLUMN hint2 VARCHAR(500) NULL AFTER hint,
    ADD COLUMN hint3 VARCHAR(500) NULL AFTER hint2;

-- Commission des leaders sur les abonnements de leurs filleuls : pas de quiz.
ALTER TABLE leader_commissions
    MODIFY COLUMN quiz_id BIGINT NULL,
    MODIFY COLUMN source VARCHAR(20) NOT NULL;
