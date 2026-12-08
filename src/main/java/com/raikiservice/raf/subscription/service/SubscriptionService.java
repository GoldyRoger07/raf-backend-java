package com.raikiservice.raf.subscription.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import com.raikiservice.raf.common.audit.AuditService;
import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.common.settings.SettingKeys;
import com.raikiservice.raf.common.settings.SettingsService;
import com.raikiservice.raf.leader.service.CommissionService;
import com.raikiservice.raf.notification.service.NotificationMessages;
import com.raikiservice.raf.notification.service.NotificationService;
import com.raikiservice.raf.wallet.domain.BalanceType;
import com.raikiservice.raf.wallet.domain.WalletTransaction;
import com.raikiservice.raf.wallet.domain.WalletTransactionType;
import com.raikiservice.raf.wallet.service.WalletService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Abonnements mensuels : Gratuit (par defaut), Chasseur et Legende.
 *
 * <ul>
 *   <li>« Mode abonnement » ({@code app.subscription.enabled}), coupe par defaut. Coupe, rien
 *       ne change dans le jeu et aucun abonnement ne peut etre pris ni renouvele.</li>
 *   <li>Paiement en credits seulement : prix du plan en HTG, converti au taux du moment et
 *       arrondi au credit superieur. Periode de {@value #PERIOD_DAYS} jours.</li>
 *   <li>Montee de plan : immediate, la difference de prix au prorata des jours restants.
 *       Descente : a l'echeance. Jamais de remboursement.</li>
 *   <li>Renouvellement automatique a l'echeance si le joueur l'a laisse allume et que ses
 *       credits suffisent ; sinon retour au plan Gratuit. Rappel N jours avant.</li>
 *   <li>Offert : par un SUPER_ADMIN (plan + jours + motif) ou par un code promo « jours
 *       offerts ». Un code « reduction » s'applique au premier mois d'un plan. Les periodes
 *       offertes ne se renouvellent pas toutes seules.</li>
 *   <li>Commission du leader du joueur sur chaque paiement (pourcentage global), jamais sur
 *       une periode offerte.</li>
 * </ul>
 *
 * <p>Verrous : la ligne du joueur dans {@code users} d'abord (serialise ses operations
 * d'abonnement), puis son portefeuille (debit). La chasse aux cles est revue apres le
 * commit ({@link SubscriptionActivatedEvent}), jamais sous ces verrous.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SubscriptionService {

    public static final String FREE = "FREE";
    public static final int PERIOD_DAYS = 30;
    public static final int DEFAULT_LEADER_PERCENT = 10;
    public static final int DEFAULT_REMINDER_DAYS = 3;
    public static final int MAX_REMINDER_DAYS = 15;
    public static final int MAX_GIFT_DAYS = 365;
    /** Echeance depassee depuis plus longtemps (mode coupe entre-temps) : pas de prelevement automatique. */
    static final Duration MAX_RENEW_DELAY = Duration.ofDays(7);
    private static final Duration PERIOD = Duration.ofDays(PERIOD_DAYS);

    private final JdbcTemplate jdbc;
    private final SettingsService settingsService;
    private final WalletService walletService;
    private final CommissionService commissionService;
    private final NotificationService notificationService;
    private final AuditService auditService;
    private final ApplicationEventPublisher events;

    // =================================================================================
    // Modeles
    // =================================================================================

    /**
     * @param dailyPlays parties solo par sujet et par jour, 0 = illimite
     * @param bounty collecte les cles et peut gagner la prime
     * @param hintLevel indices de cles visibles : 1 public, 2 abonnes, 3 Legende
     */
    public record Plan(String code, String name, long priceHtg, int dailyPlays, int rank, boolean bounty,
            int hintLevel, boolean active) {
        public boolean free() {
            return FREE.equals(code);
        }
    }

    public record Config(boolean enabled, BigDecimal leaderPercent, int reminderDays) {
    }

    /** Abonnement en cours d'un joueur ; plan Gratuit : periode, source et suite nulles. */
    public record Current(Plan plan, Instant periodStart, Instant periodEnd, boolean autoRenew, Plan nextPlan,
            String source) {
    }

    /**
     * Ce que coute un plan pour ce joueur maintenant. {@code action} : SUBSCRIBE, UPGRADE,
     * DOWNGRADE (programmee a l'echeance), CURRENT (deja le sien), SCHEDULED (deja programme).
     * {@code costCredits} : preleve tout de suite.
     */
    public record Quote(Plan plan, String action, long priceCredits, long costCredits, Integer discountPercent,
            String promoCode, Instant periodEnd) {
    }

    /** Ecran « Mon abonnement » de l'app joueur. */
    public record PlayerStatus(boolean enabled, Current current, long creditBalance, long htgRate,
            int periodDays, List<Quote> plans) {
    }

    /** Liste publique des plans (app et site), meme sans connexion. */
    public record PublicPlans(boolean enabled, int periodDays, long htgRate, List<PublicPlan> plans) {
    }

    public record PublicPlan(String code, String name, long priceHtg, long priceCredits, int dailyPlays,
            boolean bounty, int hintLevel, int rank) {
    }

    // =================================================================================
    // Reglages et plans
    // =================================================================================

    @Transactional(readOnly = true)
    public boolean enabled() {
        return Boolean.parseBoolean(settingsService.getString(SettingKeys.APP_SUBSCRIPTION_ENABLED, "false"));
    }

    @Transactional(readOnly = true)
    public Config config() {
        BigDecimal percent;
        try {
            percent = new BigDecimal(settingsService.getString(SettingKeys.APP_SUBSCRIPTION_LEADER_PERCENT,
                    String.valueOf(DEFAULT_LEADER_PERCENT)).trim());
        } catch (NumberFormatException e) {
            percent = BigDecimal.valueOf(DEFAULT_LEADER_PERCENT);
        }
        if (percent.signum() < 0 || percent.compareTo(BigDecimal.valueOf(100)) > 0) {
            percent = BigDecimal.valueOf(DEFAULT_LEADER_PERCENT);
        }
        long days = settingsService.getLong(SettingKeys.APP_SUBSCRIPTION_REMINDER_DAYS, DEFAULT_REMINDER_DAYS);
        int reminder = days < 1 || days > MAX_REMINDER_DAYS ? DEFAULT_REMINDER_DAYS : (int) days;
        return new Config(enabled(), percent.setScale(2, RoundingMode.HALF_UP), reminder);
    }

    @Transactional
    public Config setConfig(Long actorId, Config config) {
        if (config.leaderPercent() == null || config.leaderPercent().signum() < 0
                || config.leaderPercent().compareTo(BigDecimal.valueOf(100)) > 0) {
            throw new ApiException(ErrorCode.SETTING_INVALID, "La commission doit etre entre 0 et 100 %.");
        }
        if (config.reminderDays() < 1 || config.reminderDays() > MAX_REMINDER_DAYS) {
            throw new ApiException(ErrorCode.SETTING_INVALID,
                    "Le rappel doit partir 1 a " + MAX_REMINDER_DAYS + " jours avant l'echeance.");
        }
        Config current = config();
        if (current.enabled() != config.enabled()) {
            settingsService.update(actorId, SettingKeys.APP_SUBSCRIPTION_ENABLED, String.valueOf(config.enabled()));
        }
        if (current.leaderPercent().compareTo(config.leaderPercent()) != 0) {
            settingsService.update(actorId, SettingKeys.APP_SUBSCRIPTION_LEADER_PERCENT,
                    config.leaderPercent().stripTrailingZeros().toPlainString());
        }
        if (current.reminderDays() != config.reminderDays()) {
            settingsService.update(actorId, SettingKeys.APP_SUBSCRIPTION_REMINDER_DAYS,
                    String.valueOf(config.reminderDays()));
        }
        return config();
    }

    @Transactional(readOnly = true)
    public List<Plan> plans() {
        return jdbc.query("SELECT * FROM subscription_plans ORDER BY rank_no", (rs, row) -> plan(rs));
    }

    @Transactional(readOnly = true)
    public Plan plan(String code) {
        if (code == null) {
            throw ApiException.notFound("Plan");
        }
        return jdbc.query("SELECT * FROM subscription_plans WHERE code = ?", (rs, row) -> plan(rs),
                code.toUpperCase(Locale.ROOT)).stream().findFirst().orElseThrow(() -> ApiException.notFound("Plan"));
    }

    /** Nom, prix, parties par jour et disponibilite d'un plan. Le plan Gratuit reste a 0 HTG et actif. */
    @Transactional
    public Plan updatePlan(Long actorId, String code, String name, long priceHtg, int dailyPlays, boolean active) {
        Plan before = plan(code);
        if (name == null || name.isBlank() || name.trim().length() > 40) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Le nom du plan est obligatoire (40 caracteres au plus).");
        }
        if (dailyPlays < 0 || dailyPlays > 100) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR,
                    "Les parties par jour doivent etre entre 1 et 100, ou illimitees (0).");
        }
        if (before.free()) {
            if (dailyPlays == 0) {
                throw new ApiException(ErrorCode.VALIDATION_ERROR, "Le plan Gratuit doit garder une limite de parties.");
            }
            priceHtg = 0;
            active = true;
        } else if (priceHtg < 1 || priceHtg > 10_000_000) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Le prix d'un plan payant doit etre d'au moins 1 HTG.");
        }
        jdbc.update("UPDATE subscription_plans SET name = ?, price_htg = ?, daily_plays = ?, active = ?, updated_at = ? "
                + "WHERE code = ?", name.trim(), priceHtg, dailyPlays, active, now(), before.code());
        Plan after = plan(code);
        auditService.record(actorId, "SUBSCRIPTION_PLAN_UPDATED", "SubscriptionPlan", before.code(),
                describe(before), describe(after));
        return after;
    }

    private static String describe(Plan plan) {
        return plan.name() + ", " + plan.priceHtg() + " HTG, " + (plan.dailyPlays() == 0 ? "illimite"
                : plan.dailyPlays() + " partie(s)/jour") + (plan.active() ? "" : ", ferme");
    }

    /** Prix d'un plan en credits : HTG / taux, arrondi au credit superieur. */
    public long credits(Plan plan) {
        return creditsFor(plan.priceHtg());
    }

    long creditsFor(long priceHtg) {
        if (priceHtg <= 0) {
            return 0;
        }
        long rate = Math.max(1, walletService.htgRate());
        return (priceHtg + rate - 1) / rate;
    }

    @Transactional(readOnly = true)
    public PublicPlans publicPlans() {
        List<PublicPlan> list = plans().stream().filter(p -> p.active() || p.free())
                .map(p -> new PublicPlan(p.code(), p.name(), p.priceHtg(), credits(p), p.dailyPlays(), p.bounty(),
                        p.hintLevel(), p.rank()))
                .toList();
        return new PublicPlans(enabled(), PERIOD_DAYS, walletService.htgRate(), list);
    }

    // =================================================================================
    // Plan d'un joueur (lu par le jeu, la chasse, les classements)
    // =================================================================================

    /** Plan en cours du joueur, Gratuit s'il n'a pas d'abonnement actif. Ne tient pas compte du mode. */
    @Transactional(readOnly = true)
    public Plan currentPlan(Long userId) {
        return current(userId).plan();
    }

    @Transactional(readOnly = true)
    public Current current(Long userId) {
        Instant now = Instant.now();
        return jdbc.query("SELECT s.*, p.code AS p_code FROM user_subscriptions s "
                + "JOIN subscription_plans p ON p.code = s.plan_code WHERE s.user_id = ? AND s.period_end > ?",
                (rs, row) -> new Current(plan(rs.getString("plan_code")), instant(rs, "period_start"),
                        instant(rs, "period_end"), rs.getBoolean("auto_renew"),
                        rs.getString("next_plan_code") == null ? null : plan(rs.getString("next_plan_code")),
                        rs.getString("source")),
                userId, Timestamp.from(now)).stream().findFirst()
                .orElseGet(() -> new Current(plan(FREE), null, null, false, null, null));
    }

    /**
     * Plans payants en cours de ces joueurs (code), pour les badges des classements et des
     * commentaires. Vide si le mode abonnement est coupe : aucun badge.
     */
    @Transactional(readOnly = true)
    public Map<Long, String> paidPlans(Collection<Long> userIds) {
        if (userIds == null || userIds.isEmpty() || !enabled()) {
            return Map.of();
        }
        List<Long> ids = userIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        String marks = ids.stream().map(id -> "?").collect(Collectors.joining(","));
        List<Object> args = new ArrayList<>(ids);
        args.add(Timestamp.from(Instant.now()));
        Map<Long, String> plans = new HashMap<>();
        jdbc.query("SELECT user_id, plan_code FROM user_subscriptions WHERE user_id IN (" + marks
                + ") AND period_end > ? AND plan_code <> 'FREE'",
                rs -> {
                    plans.put(rs.getLong("user_id"), rs.getString("plan_code"));
                }, args.toArray());
        return plans;
    }

    // =================================================================================
    // App joueur
    // =================================================================================

    @Transactional(readOnly = true)
    public PlayerStatus status(Long userId) {
        Current current = current(userId);
        List<Quote> quotes = new ArrayList<>();
        for (Plan plan : plans()) {
            if (!plan.active() && !plan.code().equals(current.plan().code())) {
                continue;
            }
            quotes.add(quote(current, plan, null, Instant.now()));
        }
        return new PlayerStatus(enabled(), current, creditBalance(userId), walletService.htgRate(), PERIOD_DAYS,
                quotes);
    }

    /** Devis d'un plan, code promo « reduction » compris (refuse s'il ne s'applique pas). */
    @Transactional(readOnly = true)
    public Quote quote(Long userId, String planCode, String promoCode) {
        Current current = current(userId);
        Plan plan = plan(planCode);
        Promo promo = promoCode == null || promoCode.isBlank() ? null : usablePromo(userId, promoCode, "DISCOUNT");
        if (promo != null) {
            checkDiscountApplies(promo, current, plan);
        }
        return quote(current, plan, promo, Instant.now());
    }

    private Quote quote(Current current, Plan plan, Promo promo, Instant now) {
        long price = credits(plan);
        Plan mine = current.plan();
        if (plan.free()) {
            if (mine.free()) {
                return new Quote(plan, "CURRENT", 0, 0, null, null, null);
            }
            // Revenir au Gratuit : simplement ne pas renouveler.
            String action = !current.autoRenew() && current.nextPlan() == null ? "SCHEDULED" : "DOWNGRADE";
            return new Quote(plan, action, 0, 0, null, null, current.periodEnd());
        }
        if (mine.code().equals(plan.code())) {
            return new Quote(plan, "CURRENT", price, 0, null, null, current.periodEnd());
        }
        if (mine.free()) {
            Integer discount = promo == null ? null : promo.discountPercent();
            long cost = discount == null ? price : discounted(price, discount);
            return new Quote(plan, "SUBSCRIBE", price, cost, discount, promo == null ? null : promo.code(),
                    now.plus(PERIOD));
        }
        if (plan.rank() > mine.rank()) {
            return new Quote(plan, "UPGRADE", price, upgradeCost(current, plan, now), null, null,
                    current.periodEnd());
        }
        boolean scheduled = current.nextPlan() != null && current.nextPlan().code().equals(plan.code());
        return new Quote(plan, scheduled ? "SCHEDULED" : "DOWNGRADE", price, 0, null, null, current.periodEnd());
    }

    /** Prix reduit, arrondi au credit superieur. 100 % : gratuit. */
    static long discounted(long price, int percent) {
        long kept = price * (100 - percent);
        return (kept + 99) / 100;
    }

    /** Difference de prix au prorata du temps restant, arrondie au credit superieur (1 au moins). */
    private long upgradeCost(Current current, Plan target, Instant now) {
        long diff = credits(target) - credits(current.plan());
        if (diff <= 0) {
            return 0;
        }
        long total = Math.max(1, Duration.between(current.periodStart(), current.periodEnd()).toSeconds());
        long left = Math.max(0, Duration.between(now, current.periodEnd()).toSeconds());
        long cost = (long) Math.ceil((double) diff * left / total);
        return Math.max(1, Math.min(diff, cost));
    }

    /**
     * Prend un plan : souscription (depuis le Gratuit), montee immediate au prorata, ou
     * descente programmee a l'echeance (Gratuit compris : le renouvellement est coupe).
     */
    @Transactional
    public PlayerStatus subscribe(Long userId, String planCode, String promoCode) {
        requireEnabled();
        lockUser(userId);
        Instant now = Instant.now();
        Current current = current(userId);
        Plan plan = plan(planCode);
        if (!plan.active() && !plan.free()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Ce plan n'est plus propose.");
        }
        Promo promo = promoCode == null || promoCode.isBlank() ? null : usablePromo(userId, promoCode, "DISCOUNT");
        if (promo != null) {
            checkDiscountApplies(promo, current, plan);
        }
        Quote quote = quote(current, plan, promo, now);
        switch (quote.action()) {
            case "CURRENT", "SCHEDULED" -> throw new ApiException(ErrorCode.CONFLICT,
                    plan.free() ? "Tu es deja au plan Gratuit." : "Tu as deja ce plan.");
            case "SUBSCRIBE" -> {
                Instant end = now.plus(PERIOD);
                long eventId = pay(userId, "SUBSCRIBE", plan, null, quote.costCredits(), quote.discountPercent(),
                        promo == null ? null : promo.id(), now, end, null, null);
                jdbc.update("""
                        INSERT INTO user_subscriptions (user_id, plan_code, period_start, period_end, auto_renew,
                            next_plan_code, source, reminded_for, ended_for, created_at, updated_at)
                        VALUES (?, ?, ?, ?, TRUE, NULL, 'PAID', NULL, NULL, ?, ?)
                        ON DUPLICATE KEY UPDATE plan_code = VALUES(plan_code), period_start = VALUES(period_start),
                            period_end = VALUES(period_end), auto_renew = TRUE, next_plan_code = NULL, source = 'PAID',
                            reminded_for = NULL, ended_for = NULL, updated_at = VALUES(updated_at)
                        """, userId, plan.code(), ts(now), ts(end), ts(now), ts(now));
                if (promo != null) {
                    redeem(promo, userId, eventId, now);
                }
                activated(userId, plan, end);
                notificationService.notifyUser(userId, NotificationMessages.subscriptionActivated(plan.name(), end));
            }
            case "UPGRADE" -> {
                pay(userId, "UPGRADE", plan, current.plan().code(), quote.costCredits(), null, null,
                        current.periodStart(), current.periodEnd(), null, null);
                // La periode et son echeance ne changent pas ; une descente programmee est oubliee.
                jdbc.update("UPDATE user_subscriptions SET plan_code = ?, next_plan_code = NULL, updated_at = ? "
                        + "WHERE user_id = ?", plan.code(), ts(now), userId);
                activated(userId, plan, current.periodEnd());
                notificationService.notifyUser(userId,
                        NotificationMessages.subscriptionActivated(plan.name(), current.periodEnd()));
            }
            case "DOWNGRADE" -> {
                if (plan.free()) {
                    jdbc.update("UPDATE user_subscriptions SET auto_renew = FALSE, next_plan_code = NULL, updated_at = ? "
                            + "WHERE user_id = ?", ts(now), userId);
                } else {
                    jdbc.update("UPDATE user_subscriptions SET next_plan_code = ?, updated_at = ? WHERE user_id = ?",
                            plan.code(), ts(now), userId);
                }
                event(userId, "DOWNGRADE_SCHEDULED", plan.code(), current.plan().code(), 0, 0, null, null, null,
                        current.periodStart(), current.periodEnd(), null, null);
            }
            default -> throw new IllegalStateException(quote.action());
        }
        return status(userId);
    }

    /** Annule une descente programmee (le plan en cours continue d'etre renouvele). */
    @Transactional
    public PlayerStatus cancelDowngrade(Long userId) {
        requireEnabled();
        lockUser(userId);
        Current current = current(userId);
        if (current.plan().free() || current.nextPlan() == null) {
            throw new ApiException(ErrorCode.CONFLICT, "Aucun changement de plan n'est programme.");
        }
        jdbc.update("UPDATE user_subscriptions SET next_plan_code = NULL, updated_at = ? WHERE user_id = ?",
                ts(Instant.now()), userId);
        event(userId, "DOWNGRADE_CANCELLED", current.plan().code(), current.nextPlan().code(), 0, 0, null, null,
                null, current.periodStart(), current.periodEnd(), null, null);
        return status(userId);
    }

    @Transactional
    public PlayerStatus setAutoRenew(Long userId, boolean on) {
        lockUser(userId);
        Current current = current(userId);
        if (current.plan().free()) {
            throw new ApiException(ErrorCode.CONFLICT, "Tu n'as pas d'abonnement en cours.");
        }
        if (current.autoRenew() != on) {
            jdbc.update("UPDATE user_subscriptions SET auto_renew = ?, updated_at = ? WHERE user_id = ?",
                    on, ts(Instant.now()), userId);
            event(userId, on ? "AUTO_RENEW_ON" : "AUTO_RENEW_OFF", current.plan().code(), null, 0, 0, null, null,
                    null, current.periodStart(), current.periodEnd(), null, null);
        }
        return status(userId);
    }

    /** Code promo « jours offerts » saisi par le joueur. */
    @Transactional
    public PlayerStatus redeemDays(Long userId, String code) {
        requireEnabled();
        lockUser(userId);
        Promo promo = usablePromo(userId, code, null);
        if (!"DAYS".equals(promo.kind())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR,
                    "Ce code donne une reduction : choisis un plan et saisis-le au moment de payer.");
        }
        Plan plan = plan(promo.planCode());
        long eventId = grant(userId, plan, promo.days(), "PROMO_DAYS", "PROMO", promo.id(), null, "code " + promo.code());
        redeem(promo, userId, eventId, Instant.now());
        return status(userId);
    }

    // =================================================================================
    // Offert par le staff
    // =================================================================================

    /**
     * Offre {@code days} jours d'un plan. Meme plan en cours : la periode est prolongee.
     * Pas d'abonnement : une periode offerte commence. Autre plan : il le remplace tout de
     * suite, jusqu'a la plus lointaine des deux echeances.
     */
    @Transactional
    public Current gift(Long actorId, Long userId, String planCode, int days, String reason) {
        if (days < 1 || days > MAX_GIFT_DAYS) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "La duree doit etre de 1 a " + MAX_GIFT_DAYS + " jours.");
        }
        if (reason == null || reason.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Le motif est obligatoire.");
        }
        Integer exists = jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id = ?", Integer.class, userId);
        if (exists == null || exists == 0) {
            throw ApiException.notFound("Joueur");
        }
        lockUser(userId);
        Plan plan = plan(planCode);
        if (plan.free()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Choisis un plan payant a offrir.");
        }
        grant(userId, plan, days, "GIFT", "GIFT", null, actorId, reason.trim());
        auditService.record(actorId, "SUBSCRIPTION_GIFTED", "User", String.valueOf(userId), null,
                plan.code() + ", " + days + " jour(s) : " + reason.trim());
        return current(userId);
    }

    /** Ajoute des jours offerts (cadeau ou code promo). @return l'evenement cree */
    private long grant(Long userId, Plan plan, int days, String kind, String source, Long promoId, Long actorId,
            String reason) {
        Instant now = Instant.now();
        Current current = current(userId);
        Duration extra = Duration.ofDays(days);
        Instant start;
        Instant end;
        if (current.plan().free()) {
            start = now;
            end = now.plus(extra);
            jdbc.update("""
                    INSERT INTO user_subscriptions (user_id, plan_code, period_start, period_end, auto_renew,
                        next_plan_code, source, reminded_for, ended_for, created_at, updated_at)
                    VALUES (?, ?, ?, ?, FALSE, NULL, ?, NULL, NULL, ?, ?)
                    ON DUPLICATE KEY UPDATE plan_code = VALUES(plan_code), period_start = VALUES(period_start),
                        period_end = VALUES(period_end), auto_renew = FALSE, next_plan_code = NULL,
                        source = VALUES(source), reminded_for = NULL, ended_for = NULL, updated_at = VALUES(updated_at)
                    """, userId, plan.code(), ts(start), ts(end), source, ts(now), ts(now));
        } else if (current.plan().code().equals(plan.code())) {
            // Prolongation : la periode payee garde sa source et son renouvellement.
            start = current.periodStart();
            end = current.periodEnd().plus(extra);
            jdbc.update("UPDATE user_subscriptions SET period_end = ?, reminded_for = NULL, updated_at = ? "
                    + "WHERE user_id = ?", ts(end), ts(now), userId);
        } else {
            if ("PROMO".equals(source)) {
                throw new ApiException(ErrorCode.CONFLICT, "Ce code offre le plan " + plan.name()
                        + " : il s'utilise sans abonnement en cours ou avec ce meme plan.");
            }
            start = now;
            Instant offered = now.plus(extra);
            end = offered.isAfter(current.periodEnd()) ? offered : current.periodEnd();
            jdbc.update("UPDATE user_subscriptions SET plan_code = ?, period_start = ?, period_end = ?, "
                    + "auto_renew = FALSE, next_plan_code = NULL, source = ?, reminded_for = NULL, updated_at = ? "
                    + "WHERE user_id = ?", plan.code(), ts(start), ts(end), source, ts(now), userId);
        }
        long eventId = event(userId, kind, plan.code(), current.plan().free() ? null : current.plan().code(), 0, 0,
                null, null, promoId, start, end, actorId, reason);
        activated(userId, plan, end);
        notificationService.notifyUser(userId, NotificationMessages.subscriptionGifted(plan.name(), days, end));
        return eventId;
    }

    // =================================================================================
    // Echeances (SubscriptionScheduler)
    // =================================================================================

    /** Joueurs dont l'echeance est passee et pas encore traitee. */
    @Transactional(readOnly = true)
    public List<Long> dueUserIds(Instant now) {
        return jdbc.query("SELECT user_id FROM user_subscriptions WHERE period_end <= ? "
                + "AND (ended_for IS NULL OR ended_for <> period_end) ORDER BY period_end LIMIT 500",
                (rs, row) -> rs.getLong(1), ts(now));
    }

    /** Joueurs a prevenir : echeance dans moins de N jours, rappel pas encore parti. */
    @Transactional(readOnly = true)
    public List<Long> reminderUserIds(Instant now) {
        Instant until = now.plus(Duration.ofDays(config().reminderDays()));
        return jdbc.query("SELECT user_id FROM user_subscriptions WHERE period_end > ? AND period_end <= ? "
                + "AND plan_code <> 'FREE' AND (reminded_for IS NULL OR reminded_for <> period_end) LIMIT 500",
                (rs, row) -> rs.getLong(1), ts(now), ts(until));
    }

    /**
     * Echeance d'un joueur : renouvellement automatique (plan programme ou plan en cours)
     * si possible, sinon retour au Gratuit. Une seule fois par echeance ({@code ended_for}).
     */
    @Transactional
    public void processEnd(Long userId) {
        lockUser(userId);
        Instant now = Instant.now();
        Row row = row(userId);
        if (row == null) {
            return;
        }
        Instant end = row.periodEnd();
        Instant endedFor = row.endedFor();
        if (end.isAfter(now) || end.equals(endedFor)) {
            return;
        }
        Plan plan = plan(row.planCode());
        String nextCode = row.nextPlanCode();
        Plan target = nextCode == null ? plan : plan(nextCode);
        boolean autoRenew = row.autoRenew();
        boolean renewable = enabled() && autoRenew && !target.free() && target.active()
                && Duration.between(end, now).compareTo(MAX_RENEW_DELAY) <= 0;
        boolean missing = false;
        if (renewable) {
            long cost = credits(target);
            if (creditBalance(userId) >= cost) {
                Instant start = end;
                Instant newEnd = start.plus(PERIOD);
                if (!newEnd.isAfter(now)) {
                    start = now;
                    newEnd = now.plus(PERIOD);
                }
                pay(userId, target.code().equals(plan.code()) ? "RENEW" : "DOWNGRADED", target, plan.code(), cost,
                        null, null, start, newEnd, null, "subscription:renew:" + userId + ":" + end.toEpochMilli());
                jdbc.update("UPDATE user_subscriptions SET plan_code = ?, period_start = ?, period_end = ?, "
                        + "next_plan_code = NULL, source = 'PAID', reminded_for = NULL, ended_for = ?, updated_at = ? "
                        + "WHERE user_id = ?", target.code(), ts(start), ts(newEnd), ts(end), ts(now), userId);
                notificationService.notifyUser(userId,
                        NotificationMessages.subscriptionRenewed(target.name(), cost, newEnd));
                log.info("Abonnement du joueur {} renouvele : {} jusqu'au {}", userId, target.code(), newEnd);
                return;
            }
            missing = true;
        }
        event(userId, missing ? "RENEW_FAILED" : "EXPIRED", plan.code(), null, 0, 0, null, null, null,
                row.periodStart(), end, null, null);
        jdbc.update("UPDATE user_subscriptions SET next_plan_code = NULL, ended_for = ?, updated_at = ? WHERE user_id = ?",
                ts(end), ts(now), userId);
        if (enabled()) {
            notificationService.notifyUser(userId, NotificationMessages.subscriptionEnded(plan.name(), missing));
        }
        log.info("Abonnement {} du joueur {} termine ({})", plan.code(), userId,
                missing ? "credits insuffisants" : "pas de renouvellement");
    }

    /** Rappel avant l'echeance, une fois par echeance. */
    @Transactional
    public void remind(Long userId) {
        lockUser(userId);
        Instant now = Instant.now();
        Row row = row(userId);
        if (row == null) {
            return;
        }
        Instant end = row.periodEnd();
        if (!end.isAfter(now) || end.equals(row.remindedFor())) {
            return;
        }
        Plan plan = plan(row.planCode());
        String nextCode = row.nextPlanCode();
        Plan target = nextCode == null ? plan : plan(nextCode);
        boolean autoRenew = row.autoRenew();
        long cost = target.free() ? 0 : credits(target);
        long missing = Math.max(0, cost - creditBalance(userId));
        jdbc.update("UPDATE user_subscriptions SET reminded_for = ? WHERE user_id = ?", ts(end), userId);
        notificationService.notifyUser(userId, NotificationMessages.subscriptionReminder(target.name(), end,
                autoRenew && !target.free(), cost, missing));
    }

    // =================================================================================
    // Codes promo
    // =================================================================================

    public record Promo(Long id, String code, String kind, String planCode, Integer discountPercent, Integer days,
            Integer maxUses, int uses, Instant expiresAt, boolean active, String note, Instant createdAt) {
    }

    @Transactional(readOnly = true)
    public List<Promo> promos() {
        return jdbc.query("SELECT * FROM subscription_promo_codes ORDER BY created_at DESC, id DESC",
                (rs, row) -> promo(rs));
    }

    @Transactional
    public Promo createPromo(Long actorId, String code, String kind, String planCode, Integer discountPercent,
            Integer days, Integer maxUses, Instant expiresAt, String note) {
        String normalized = normalizeCode(code);
        if (normalized.length() < 3 || normalized.length() > 30 || !normalized.matches("[A-Z0-9_-]+")) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR,
                    "Le code doit faire 3 a 30 caracteres : lettres, chiffres, tiret ou souligne.");
        }
        String type = kind == null ? "" : kind.toUpperCase(Locale.ROOT);
        Plan plan = planCode == null || planCode.isBlank() ? null : plan(planCode);
        if (plan != null && plan.free()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Un code promo vise un plan payant.");
        }
        switch (type) {
            case "DISCOUNT" -> {
                if (discountPercent == null || discountPercent < 1 || discountPercent > 100) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "La reduction doit etre de 1 a 100 %.");
                }
                days = null;
            }
            case "DAYS" -> {
                if (plan == null) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR, "Choisis le plan offert par ce code.");
                }
                if (days == null || days < 1 || days > MAX_GIFT_DAYS) {
                    throw new ApiException(ErrorCode.VALIDATION_ERROR,
                            "Le nombre de jours offerts doit etre de 1 a " + MAX_GIFT_DAYS + ".");
                }
                discountPercent = null;
            }
            default -> throw new ApiException(ErrorCode.VALIDATION_ERROR, "Type de code inconnu.");
        }
        if (maxUses != null && maxUses < 1) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Le nombre d'utilisations doit etre d'au moins 1.");
        }
        Integer taken = jdbc.queryForObject("SELECT COUNT(*) FROM subscription_promo_codes WHERE code = ?",
                Integer.class, normalized);
        if (taken != null && taken > 0) {
            throw new ApiException(ErrorCode.CONFLICT, "Ce code existe deja.");
        }
        GeneratedKeyHolder holder = new GeneratedKeyHolder();
        String planValue = plan == null ? null : plan.code();
        Integer percent = discountPercent;
        Integer dayCount = days;
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO subscription_promo_codes (code, kind, plan_code, discount_percent, days, max_uses,
                        uses, expires_at, active, note, created_by_id, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, 0, ?, TRUE, ?, ?, ?)
                    """, java.sql.Statement.RETURN_GENERATED_KEYS);
            statement.setString(1, normalized);
            statement.setString(2, type);
            statement.setString(3, planValue);
            statement.setObject(4, percent);
            statement.setObject(5, dayCount);
            statement.setObject(6, maxUses);
            statement.setTimestamp(7, expiresAt == null ? null : Timestamp.from(expiresAt));
            statement.setString(8, note == null || note.isBlank() ? null : note.trim());
            statement.setObject(9, actorId);
            statement.setTimestamp(10, Timestamp.from(Instant.now()));
            return statement;
        }, holder);
        long id = holder.getKey().longValue();
        auditService.record(actorId, "SUBSCRIPTION_PROMO_CREATED", "SubscriptionPromoCode", String.valueOf(id), null,
                normalized + " (" + type + ")");
        return promoById(id);
    }

    @Transactional
    public Promo setPromoActive(Long actorId, Long id, boolean active) {
        Promo promo = promoById(id);
        jdbc.update("UPDATE subscription_promo_codes SET active = ? WHERE id = ?", active, id);
        auditService.record(actorId, "SUBSCRIPTION_PROMO_" + (active ? "ENABLED" : "DISABLED"),
                "SubscriptionPromoCode", String.valueOf(id), null, promo.code());
        return promoById(id);
    }

    public record Redemption(Long userId, String name, String email, Instant at) {
    }

    @Transactional(readOnly = true)
    public List<Redemption> redemptions(Long promoId) {
        promoById(promoId);
        return jdbc.query("""
                SELECT r.user_id, u.first_name, u.last_name, u.email, r.created_at
                FROM subscription_promo_redemptions r JOIN users u ON u.id = r.user_id
                WHERE r.promo_code_id = ? ORDER BY r.created_at DESC LIMIT 500
                """, (rs, row) -> new Redemption(rs.getLong("user_id"),
                (nz(rs.getString("first_name")) + " " + nz(rs.getString("last_name"))).trim(), rs.getString("email"),
                instant(rs, "created_at")), promoId);
    }

    private Promo promoById(Long id) {
        return jdbc.query("SELECT * FROM subscription_promo_codes WHERE id = ?", (rs, row) -> promo(rs), id).stream()
                .findFirst().orElseThrow(() -> ApiException.notFound("Code promo"));
    }

    /** Code utilisable par ce joueur maintenant ; {@code kind} non null : de ce type seulement. */
    private Promo usablePromo(Long userId, String code, String kind) {
        String normalized = normalizeCode(code);
        Promo promo = jdbc.query("SELECT * FROM subscription_promo_codes WHERE code = ?", (rs, row) -> promo(rs),
                normalized).stream().findFirst().orElse(null);
        if (promo == null || !promo.active()
                || (promo.expiresAt() != null && !promo.expiresAt().isAfter(Instant.now()))
                || (promo.maxUses() != null && promo.uses() >= promo.maxUses())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Ce code promo n'est pas valable.");
        }
        Integer used = jdbc.queryForObject("SELECT COUNT(*) FROM subscription_promo_redemptions "
                + "WHERE promo_code_id = ? AND user_id = ?", Integer.class, promo.id(), userId);
        if (used != null && used > 0) {
            throw new ApiException(ErrorCode.CONFLICT, "Tu as deja utilise ce code promo.");
        }
        if (kind != null && !kind.equals(promo.kind())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "DAYS".equals(promo.kind())
                    ? "Ce code offre des jours d'abonnement : saisis-le dans « J'ai un code »."
                    : "Ce code donne une reduction : saisis-le au moment de payer un plan.");
        }
        return promo;
    }

    private void checkDiscountApplies(Promo promo, Current current, Plan plan) {
        if (plan.free() || !current.plan().free()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR,
                    "Une reduction s'applique au premier mois d'un plan, sans abonnement en cours.");
        }
        if (promo.planCode() != null && !promo.planCode().equals(plan.code())) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR,
                    "Ce code promo vaut pour le plan " + plan(promo.planCode()).name() + " seulement.");
        }
    }

    /** Compte l'utilisation ; la limite est relue sous verrou pour deux joueurs simultanes. */
    private void redeem(Promo promo, Long userId, long eventId, Instant now) {
        Integer uses = jdbc.query("SELECT uses FROM subscription_promo_codes WHERE id = ? FOR UPDATE",
                (rs, row) -> rs.getInt(1), promo.id()).stream().findFirst().orElse(0);
        if (promo.maxUses() != null && uses >= promo.maxUses()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "Ce code promo n'est pas valable.");
        }
        jdbc.update("UPDATE subscription_promo_codes SET uses = uses + 1 WHERE id = ?", promo.id());
        jdbc.update("INSERT INTO subscription_promo_redemptions (promo_code_id, user_id, event_id, created_at) "
                + "VALUES (?, ?, ?, ?)", promo.id(), userId, eventId, ts(now));
    }

    private static String normalizeCode(String code) {
        return code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
    }

    // =================================================================================
    // Back-office : abonnes, historique, statistiques, commissions
    // =================================================================================

    public record Subscriber(Long userId, String name, String email, String planCode, String planName,
            Instant periodStart, Instant periodEnd, boolean autoRenew, String nextPlanCode, String source) {
    }

    public record SubscriberPage(List<Subscriber> items, long total, int page, int size) {
    }

    @Transactional(readOnly = true)
    public SubscriberPage subscribers(String planCode, String query, Integer expiringDays, Boolean autoRenew,
            int page, int size) {
        int pageSize = Math.max(1, Math.min(200, size));
        int pageNo = Math.max(0, page);
        StringBuilder where = new StringBuilder(" WHERE s.period_end > ? ");
        List<Object> args = new ArrayList<>();
        Instant now = Instant.now();
        args.add(ts(now));
        if (planCode != null && !planCode.isBlank()) {
            where.append(" AND s.plan_code = ?");
            args.add(planCode.toUpperCase(Locale.ROOT));
        }
        if (query != null && !query.isBlank()) {
            where.append(" AND (LOWER(CONCAT(u.first_name, ' ', u.last_name)) LIKE ? OR LOWER(u.email) LIKE ?)");
            String like = "%" + query.trim().toLowerCase(Locale.ROOT) + "%";
            args.add(like);
            args.add(like);
        }
        if (expiringDays != null && expiringDays > 0) {
            where.append(" AND s.period_end <= ?");
            args.add(ts(now.plus(Duration.ofDays(expiringDays))));
        }
        if (autoRenew != null) {
            where.append(" AND s.auto_renew = ?");
            args.add(autoRenew);
        }
        String from = " FROM user_subscriptions s JOIN users u ON u.id = s.user_id "
                + "JOIN subscription_plans p ON p.code = s.plan_code";
        Long total = jdbc.queryForObject("SELECT COUNT(*)" + from + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize);
        pageArgs.add(pageNo * pageSize);
        List<Subscriber> items = jdbc.query("SELECT s.*, u.first_name, u.last_name, u.email, p.name AS plan_name"
                + from + where + " ORDER BY s.period_end ASC, s.user_id LIMIT ? OFFSET ?",
                (rs, row) -> new Subscriber(rs.getLong("user_id"),
                        (nz(rs.getString("first_name")) + " " + nz(rs.getString("last_name"))).trim(),
                        rs.getString("email"), rs.getString("plan_code"), rs.getString("plan_name"),
                        instant(rs, "period_start"), instant(rs, "period_end"), rs.getBoolean("auto_renew"),
                        rs.getString("next_plan_code"), rs.getString("source")),
                pageArgs.toArray());
        return new SubscriberPage(items, total == null ? 0 : total, pageNo, pageSize);
    }

    public record Event(Long id, String kind, String planCode, String previousPlan, long priceHtg, long creditsPaid,
            Integer discountPercent, String promoCode, Instant periodStart, Instant periodEnd, String actorName,
            String reason, Instant createdAt) {
    }

    /** Fiche joueur : abonnement en cours et historique. */
    public record UserSubscription(Current current, List<Event> events) {
    }

    @Transactional(readOnly = true)
    public UserSubscription forUser(Long userId) {
        List<Event> history = jdbc.query("""
                SELECT e.*, pc.code AS promo, a.first_name AS a_first, a.last_name AS a_last
                FROM subscription_events e
                LEFT JOIN subscription_promo_codes pc ON pc.id = e.promo_code_id
                LEFT JOIN users a ON a.id = e.actor_id
                WHERE e.user_id = ? ORDER BY e.created_at DESC, e.id DESC LIMIT 200
                """, (rs, row) -> new Event(rs.getLong("id"), rs.getString("kind"), rs.getString("plan_code"),
                rs.getString("previous_plan"), rs.getLong("price_htg"), rs.getLong("credits_paid"),
                rs.getObject("discount_percent", Integer.class), rs.getString("promo"), instant(rs, "period_start"),
                instant(rs, "period_end"),
                rs.getObject("actor_id") == null ? null : (nz(rs.getString("a_first")) + " " + nz(rs.getString("a_last"))).trim(),
                rs.getString("reason"), instant(rs, "created_at")), userId);
        return new UserSubscription(current(userId), history);
    }

    public record PlanCount(String code, String name, long active, long autoRenew) {
    }

    public record DayRevenue(java.time.LocalDate day, long credits, long payments) {
    }

    /**
     * Statistiques sur {@code days} jours. Revenu : credits payes (souscriptions, montees,
     * renouvellements). Arrets : echeances non renouvelees. Taux de renouvellement :
     * renouvelees / echeances arrivees (renouvelees + arrets) sur la periode.
     */
    public record Stats(int days, long htgRate, List<PlanCount> active, long activeTotal, long revenueCredits,
            long revenueHtg, long payments, long newSubscriptions, long upgrades, long renewals, long ended,
            long renewFailed, double renewalPercent, long gifts, long promoDays, long monthlyRecurringCredits,
            long commissionsHtg, List<DayRevenue> daily) {
    }

    @Transactional(readOnly = true)
    public Stats stats(int days) {
        int span = Math.max(1, Math.min(365, days));
        Instant now = Instant.now();
        Timestamp since = ts(now.minus(Duration.ofDays(span)));
        List<PlanCount> active = jdbc.query("""
                SELECT p.code, p.name,
                       (SELECT COUNT(*) FROM user_subscriptions s WHERE s.plan_code = p.code AND s.period_end > ?) AS nb,
                       (SELECT COUNT(*) FROM user_subscriptions s WHERE s.plan_code = p.code AND s.period_end > ?
                          AND s.auto_renew = TRUE) AS renew
                FROM subscription_plans p WHERE p.code <> 'FREE' ORDER BY p.rank_no
                """, (rs, row) -> new PlanCount(rs.getString("code"), rs.getString("name"), rs.getLong("nb"),
                rs.getLong("renew")), ts(now), ts(now));
        long activeTotal = active.stream().mapToLong(PlanCount::active).sum();
        Map<String, Long> kinds = new HashMap<>();
        jdbc.query("SELECT kind, COUNT(*) AS nb FROM subscription_events WHERE created_at >= ? GROUP BY kind",
                rs -> {
                    kinds.put(rs.getString("kind"), rs.getLong("nb"));
                }, since);
        long revenue = count("SELECT COALESCE(SUM(credits_paid), 0) FROM subscription_events WHERE created_at >= ?",
                since);
        long payments = count("SELECT COUNT(*) FROM subscription_events WHERE created_at >= ? AND credits_paid > 0",
                since);
        long renewals = kinds.getOrDefault("RENEW", 0L) + kinds.getOrDefault("DOWNGRADED", 0L);
        long ended = kinds.getOrDefault("EXPIRED", 0L) + kinds.getOrDefault("RENEW_FAILED", 0L);
        double renewalPercent = renewals + ended == 0 ? 0 : Math.round(renewals * 1000.0 / (renewals + ended)) / 10.0;
        // Revenu mensuel recurrent : abonnes qui se renouvellent, au prix actuel de leur plan suivant.
        long mrr = 0;
        for (Map<String, Object> row : jdbc.queryForList("""
                SELECT COALESCE(s.next_plan_code, s.plan_code) AS code, COUNT(*) AS nb FROM user_subscriptions s
                WHERE s.period_end > ? AND s.auto_renew = TRUE GROUP BY COALESCE(s.next_plan_code, s.plan_code)
                """, ts(now))) {
            Plan plan = plan((String) row.get("code"));
            mrr += credits(plan) * ((Number) row.get("nb")).longValue();
        }
        long commissions = count("SELECT COALESCE(SUM(amount_htg), 0) FROM leader_commissions "
                + "WHERE source = 'SUBSCRIPTION' AND created_at >= ?", since);
        List<DayRevenue> daily = jdbc.query("""
                SELECT DATE(created_at) AS d, COALESCE(SUM(credits_paid), 0) AS credits,
                       SUM(CASE WHEN credits_paid > 0 THEN 1 ELSE 0 END) AS nb
                FROM subscription_events WHERE created_at >= ? GROUP BY DATE(created_at) ORDER BY DATE(created_at)
                """, (rs, row) -> new DayRevenue(rs.getDate("d").toLocalDate(), rs.getLong("credits"),
                rs.getLong("nb")), since);
        long rate = walletService.htgRate();
        return new Stats(span, rate, active, activeTotal, revenue, revenue * rate, payments,
                kinds.getOrDefault("SUBSCRIBE", 0L), kinds.getOrDefault("UPGRADE", 0L), renewals, ended,
                kinds.getOrDefault("RENEW_FAILED", 0L), renewalPercent, kinds.getOrDefault("GIFT", 0L),
                kinds.getOrDefault("PROMO_DAYS", 0L), mrr, commissions, daily);
    }

    public record Commission(Long id, Long leaderId, String leaderName, Long playerId, String playerName,
            long baseCredits, java.math.BigDecimal percent, long amountHtg, Instant createdAt) {
    }

    @Transactional(readOnly = true)
    public List<Commission> commissions(int days) {
        int span = Math.max(1, Math.min(365, days));
        return jdbc.query("""
                SELECT c.*, l.first_name AS l_first, l.last_name AS l_last, p.first_name AS p_first,
                       p.last_name AS p_last
                FROM leader_commissions c JOIN users l ON l.id = c.leader_id JOIN users p ON p.id = c.player_id
                WHERE c.source = 'SUBSCRIPTION' AND c.created_at >= ?
                ORDER BY c.created_at DESC LIMIT 500
                """, (rs, row) -> new Commission(rs.getLong("id"), rs.getLong("leader_id"),
                (nz(rs.getString("l_first")) + " " + nz(rs.getString("l_last"))).trim(), rs.getLong("player_id"),
                (nz(rs.getString("p_first")) + " " + nz(rs.getString("p_last"))).trim(), rs.getLong("base_credits"),
                rs.getBigDecimal("commission_percent"), rs.getLong("amount_htg"), instant(rs, "created_at")),
                ts(Instant.now().minus(Duration.ofDays(span))));
    }

    // =================================================================================
    // Outils
    // =================================================================================

    private void requireEnabled() {
        if (!enabled()) {
            throw new ApiException(ErrorCode.CONFLICT, "Les abonnements ne sont pas encore ouverts.");
        }
    }

    /** Serialise les operations d'abonnement d'un joueur (avant tout verrou de portefeuille). */
    private void lockUser(Long userId) {
        List<Long> found = jdbc.query("SELECT id FROM users WHERE id = ? FOR UPDATE", (rs, row) -> rs.getLong(1),
                userId);
        if (found.isEmpty()) {
            throw ApiException.notFound("Joueur");
        }
    }

    /** Par JPA : apres un paiement dans la meme transaction, le debit est deja compte. */
    private long creditBalance(Long userId) {
        return walletService.creditBalance(userId);
    }

    /**
     * Debit (si {@code credits} > 0), evenement et commission du leader.
     *
     * @return l'evenement cree
     */
    private long pay(Long userId, String kind, Plan plan, String previous, long credits, Integer discount,
            Long promoId, Instant start, Instant end, String reason, String idempotencyKey) {
        Long transactionId = null;
        if (credits > 0) {
            WalletTransaction debit = walletService.debit(userId, BalanceType.CREDIT, credits,
                    WalletTransactionType.SUBSCRIPTION, "SubscriptionEvent", null, idempotencyKey,
                    "Abonnement " + plan.name() + label(kind));
            transactionId = debit.getId();
        }
        long eventId = event(userId, kind, plan.code(), previous, plan.priceHtg(), credits, discount, transactionId,
                promoId, start, end, null, reason);
        if (transactionId != null) {
            jdbc.update("UPDATE wallet_transactions SET reference_id = ? WHERE id = ?", String.valueOf(eventId),
                    transactionId);
            commissionService.paySubscriptionCommission(userId, eventId, credits, config().leaderPercent());
        }
        return eventId;
    }

    private static String label(String kind) {
        return switch (kind) {
            case "RENEW" -> " (renouvellement)";
            case "UPGRADE" -> " (changement de plan)";
            case "DOWNGRADED" -> " (nouveau plan)";
            default -> "";
        };
    }

    private long event(Long userId, String kind, String planCode, String previous, long priceHtg, long credits,
            Integer discount, Long transactionId, Long promoId, Instant start, Instant end, Long actorId,
            String reason) {
        GeneratedKeyHolder holder = new GeneratedKeyHolder();
        Long rate = credits > 0 ? walletService.htgRate() : null;
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO subscription_events (user_id, kind, plan_code, previous_plan, price_htg, credits_paid,
                        htg_rate, discount_percent, promo_code_id, transaction_id, period_start, period_end, actor_id,
                        reason, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, java.sql.Statement.RETURN_GENERATED_KEYS);
            statement.setLong(1, userId);
            statement.setString(2, kind);
            statement.setString(3, planCode);
            statement.setString(4, previous);
            statement.setLong(5, priceHtg);
            statement.setLong(6, credits);
            statement.setObject(7, rate);
            statement.setObject(8, discount);
            statement.setObject(9, promoId);
            statement.setObject(10, transactionId);
            statement.setTimestamp(11, start == null ? null : Timestamp.from(start));
            statement.setTimestamp(12, end == null ? null : Timestamp.from(end));
            statement.setObject(13, actorId);
            statement.setString(14, reason == null ? null : reason.length() > 255 ? reason.substring(0, 255) : reason);
            statement.setTimestamp(15, Timestamp.from(Instant.now()));
            return statement;
        }, holder);
        return holder.getKey().longValue();
    }

    /** Apres le commit : la chasse aux cles verifie si un joueur revenu a toutes les cles. */
    private void activated(Long userId, Plan plan, Instant end) {
        log.info("Abonnement {} actif pour le joueur {} jusqu'au {}", plan.code(), userId, end);
        if (plan.bounty()) {
            events.publishEvent(new SubscriptionActivatedEvent(userId, plan.code()));
        }
    }

    private Plan plan(ResultSet rs) throws SQLException {
        return new Plan(rs.getString("code"), rs.getString("name"), rs.getLong("price_htg"), rs.getInt("daily_plays"),
                rs.getInt("rank_no"), rs.getBoolean("bounty"), rs.getInt("hint_level"), rs.getBoolean("active"));
    }

    private Promo promo(ResultSet rs) throws SQLException {
        return new Promo(rs.getLong("id"), rs.getString("code"), rs.getString("kind"), rs.getString("plan_code"),
                rs.getObject("discount_percent", Integer.class), rs.getObject("days", Integer.class),
                rs.getObject("max_uses", Integer.class), rs.getInt("uses"), instant(rs, "expires_at"),
                rs.getBoolean("active"), rs.getString("note"), instant(rs, "created_at"));
    }

    private long count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    private static Timestamp ts(Instant instant) {
        return Timestamp.from(instant);
    }

    private static Timestamp now() {
        return Timestamp.from(Instant.now());
    }

    private static String nz(String value) {
        return value == null ? "" : value;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }

    /** Ligne de user_subscriptions (dates lues avec getTimestamp : meme fuseau qu'a l'ecriture). */
    private record Row(String planCode, String nextPlanCode, Instant periodStart, Instant periodEnd, boolean autoRenew,
            Instant remindedFor, Instant endedFor) {
    }

    private Row row(Long userId) {
        return jdbc.query("SELECT * FROM user_subscriptions WHERE user_id = ?",
                (rs, n) -> new Row(rs.getString("plan_code"), rs.getString("next_plan_code"),
                        instant(rs, "period_start"), instant(rs, "period_end"), rs.getBoolean("auto_renew"),
                        instant(rs, "reminded_for"), instant(rs, "ended_for")), userId)
                .stream().findFirst().orElse(null);
    }

    private static boolean truthy(Object value) {
        return value instanceof Boolean flag ? flag : value instanceof Number number && number.intValue() != 0;
    }

    private static Instant toInstant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof java.time.LocalDateTime local) {
            return Timestamp.valueOf(local).toInstant();
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        throw new IllegalStateException("Date illisible : " + value.getClass());
    }

    /** Pour les tests et le jeu : plan Gratuit si le mode est coupe ou pas d'abonnement. */
    @Transactional(readOnly = true)
    public Optional<Plan> planInMode(Long userId) {
        return enabled() ? Optional.of(currentPlan(userId)) : Optional.empty();
    }
}
