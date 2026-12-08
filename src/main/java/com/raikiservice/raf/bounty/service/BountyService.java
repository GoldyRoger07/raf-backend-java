package com.raikiservice.raf.bounty.service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import com.raikiservice.raf.bounty.web.dto.BountyDtos.AdminDetail;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.AdminKey;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.AdminLeaderboardEntry;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.AdminSummary;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.Config;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.CreateRequest;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.HallOfFameEntry;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.HuntResponse;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.KeyFound;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.KeyRequest;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.LeaderboardEntry;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.PlayerBounty;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.PlayerKey;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.QuizOption;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.Refusal;
import com.raikiservice.raf.bounty.web.dto.BountyDtos.UpdateRequest;
import com.raikiservice.raf.common.audit.AuditService;
import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.common.settings.SettingKeys;
import com.raikiservice.raf.common.settings.SettingsService;
import com.raikiservice.raf.game.domain.GameSession;
import com.raikiservice.raf.game.service.SoloLeaderboardService;
import com.raikiservice.raf.notification.service.NotificationMessages;
import com.raikiservice.raf.notification.service.NotificationService;
import com.raikiservice.raf.subscription.service.SubscriptionActivatedEvent;
import com.raikiservice.raf.subscription.service.SubscriptionService;
import com.raikiservice.raf.wallet.domain.BalanceType;
import com.raikiservice.raf.wallet.domain.WalletTransaction;
import com.raikiservice.raf.wallet.domain.WalletTransactionType;
import com.raikiservice.raf.wallet.service.WalletService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * La Chasse aux Cles, facon Ready Player One.
 *
 * <p>Le back-office cree une prime (montant en HTG) et ses cles, cache chaque cle dans un
 * quiz solo puis lance la prime. Une seule prime en cours a la fois.
 *
 * <p>Collecte ({@link #collect}) : partie solo PAYANTE (ni offerte, ni de test) terminee
 * sans faute, lancee apres le placement de la cle, par un joueur qui n'est pas du
 * personnel et qui n'a pas deja cette cle. Prime « dans l'ordre » : il faut deja avoir
 * les cles precedentes. L'anti-fraude qui fausse des reponses empeche le sans-faute, donc
 * la cle : c'est voulu.
 *
 * <p>Le premier joueur qui a toutes les cles gagne : la prime passe en WON tout de suite ;
 * le versement sur son solde de gains attend le SUPER_ADMIN ({@link #pay}), sauf si
 * {@code app.bounty.auto_payout} est allume. Les compteurs de cles sont propres a une
 * prime : la suivante repart de 0.
 *
 * <p>Classement : nombre de cles, puis celui qui a obtenu sa derniere cle le plus tot.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BountyService {

    public static final String DEFAULT_NAME = "La Chasse aux Clés";
    public static final String DEFAULT_SUBTITLE = "Trouve toutes les clés cachées, gagne la prime";
    static final int TOP = 50;
    static final int HALL_OF_FAME = 20;

    /** Noms et couleurs proposes a la creation, modifiables ensuite. */
    private static final String[][] DEFAULT_KEYS = {
            {"Cuivre", "#B87333"}, {"Jade", "#00A86B"}, {"Cristal", "#7FD8F5"}, {"Argent", "#A8A9AD"},
            {"Or", "#D4AF37"}, {"Rubis", "#E0115F"}, {"Saphir", "#0F52BA"}, {"Émeraude", "#50C878"},
            {"Améthyste", "#9966CC"}, {"Obsidienne", "#3D3D4E"}, {"Topaze", "#FFC87C"}, {"Opale", "#A8C3BC"},
            {"Grenat", "#733635"}, {"Perle", "#EAE0C8"}, {"Onyx", "#353839"}, {"Corail", "#FF7F50"},
            {"Ivoire", "#FFFFF0"}, {"Bronze", "#CD7F32"}, {"Platine", "#E5E4E2"}, {"Diamant", "#B9F2FF"}};

    private static final String STAFF = """
            EXISTS (SELECT 1 FROM user_roles ur JOIN roles r ON r.id = ur.role_id
                    WHERE ur.user_id = %s AND r.name IN ('ADMIN', 'SUPER_ADMIN', 'MODERATOR'))
            """;

    private final JdbcTemplate jdbc;
    private final SettingsService settingsService;
    private final WalletService walletService;
    private final NotificationService notificationService;
    private final AuditService auditService;
    private final SubscriptionService subscriptionService;

    // =================================================================================
    // Collecte (fin d'une partie solo)
    // =================================================================================

    /**
     * Donne au joueur la cle cachee dans le quiz de cette partie, si elle est gagnee.
     * Appele dans la transaction de fin de partie, apres le verrou du quiz et avant celui
     * du portefeuille (meme ordre que {@link #pay}).
     *
     * @return la cle trouvee, ou null
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public KeyFound collect(GameSession session) {
        if (!session.isSolo() || !session.isPerfect() || session.isTest()) {
            return null;
        }
        if (session.getSubscriptionPlan() != null) {
            // Mode abonnement : partie lancee avec un plan qui donne droit a la chasse.
            if (!subscriptionService.plan(session.getSubscriptionPlan()).bounty()) {
                return null;
            }
        } else if (session.getEntryPriceCredits() == null || session.getEntryPriceCredits() <= 0) {
            return null;
        }
        Long quizId = session.getQuiz().getId();
        Long userId = session.getUser().getId();
        List<KeyRow> keys = jdbc.query("""
                SELECT k.id, k.bounty_id, k.position, k.name, k.color, k.placed_at
                FROM bounty_keys k JOIN bounties b ON b.id = k.bounty_id
                WHERE k.quiz_id = ? AND b.status = 'RUNNING'
                """, (rs, row) -> new KeyRow(rs.getLong("id"), rs.getLong("bounty_id"), rs.getInt("position"),
                rs.getString("name"), rs.getString("color"), instant(rs, "placed_at")), quizId);
        if (keys.isEmpty()) {
            return null;
        }
        KeyRow key = keys.get(0);
        // Partie lancee avant que la cle soit cachee la : elle ne compte pas.
        if (key.placedAt() == null || session.getStartedAt() == null || session.getStartedAt().isBefore(key.placedAt())) {
            return null;
        }
        if (isStaffOrTest(userId)) {
            return null;
        }
        // Gagnant refuse de cette prime : plus aucune cle.
        if (count("SELECT COUNT(*) FROM bounty_exclusions WHERE bounty_id = ? AND user_id = ?",
                key.bountyId(), userId) > 0) {
            return null;
        }
        // Verrou de la prime : deux joueurs ne peuvent pas la gagner en meme temps.
        List<Boolean> lock = jdbc.query("SELECT in_order FROM bounties WHERE id = ? AND status = 'RUNNING' FOR UPDATE",
                (rs, row) -> rs.getBoolean("in_order"), key.bountyId());
        if (lock.isEmpty()) {
            return null;
        }
        boolean inOrder = lock.get(0);
        // Relu sous verrou : la cle a pu etre deplacee entre-temps.
        if (count("SELECT COUNT(*) FROM bounty_keys WHERE id = ? AND quiz_id = ? AND placed_at = ?",
                key.id(), quizId, Timestamp.from(key.placedAt())) == 0) {
            return null;
        }
        if (count("SELECT COUNT(*) FROM bounty_key_finds WHERE key_id = ? AND user_id = ?", key.id(), userId) > 0) {
            return null;
        }
        if (inOrder && count("""
                SELECT COUNT(*) FROM bounty_keys k
                WHERE k.bounty_id = ? AND k.position < ?
                  AND NOT EXISTS (SELECT 1 FROM bounty_key_finds f WHERE f.key_id = k.id AND f.user_id = ?)
                """, key.bountyId(), key.position(), userId) > 0) {
            return null;
        }

        Instant now = Instant.now();
        jdbc.update("INSERT INTO bounty_key_finds (bounty_id, key_id, user_id, session_id, found_at) VALUES (?, ?, ?, ?, ?)",
                key.bountyId(), key.id(), userId, session.getId(), Timestamp.from(now));
        log.info("Chasse aux cles : le joueur {} trouve la cle {} ({}) de la prime {} (partie {})",
                userId, key.position(), key.name(), key.bountyId(), session.getId());

        int total = count("SELECT COUNT(*) FROM bounty_keys WHERE bounty_id = ?", key.bountyId());
        int mine = count("SELECT COUNT(*) FROM bounty_key_finds WHERE bounty_id = ? AND user_id = ?",
                key.bountyId(), userId);
        if (count("SELECT COUNT(*) FROM bounty_key_finds WHERE key_id = ?", key.id()) == 1) {
            publishNews("🔑 Une clé a été trouvée !",
                    "Un joueur vient de trouver la clé « " + key.name() + " » (" + key.position() + "/" + total
                            + ") de " + config().name() + ". À toi de jouer !");
        }
        long amount = jdbc.queryForObject("SELECT amount_htg FROM bounties WHERE id = ?", Long.class, key.bountyId());
        boolean won = completeIfWon(key.bountyId(), now);
        return new KeyFound(key.position(), key.name(), key.color(), mine, total, won, amount);
    }

    /** Cle trouvee pendant cette partie, pour l'ecran de fin ; null sinon. */
    @Transactional(readOnly = true)
    public KeyFound foundInSession(Long sessionId) {
        return jdbc.query("""
                SELECT k.position, k.name, k.color, f.user_id, f.bounty_id, b.amount_htg, b.winner_user_id,
                       (SELECT COUNT(*) FROM bounty_key_finds f2 WHERE f2.bounty_id = f.bounty_id
                          AND f2.user_id = f.user_id) AS mine,
                       (SELECT COUNT(*) FROM bounty_keys k2 WHERE k2.bounty_id = f.bounty_id) AS total
                FROM bounty_key_finds f
                JOIN bounty_keys k ON k.id = f.key_id
                JOIN bounties b ON b.id = f.bounty_id
                WHERE f.session_id = ?
                """, (rs, row) -> new KeyFound(rs.getInt("position"), rs.getString("name"), rs.getString("color"),
                rs.getInt("mine"), rs.getInt("total"),
                rs.getObject("winner_user_id") != null && rs.getLong("winner_user_id") == rs.getLong("user_id"),
                rs.getLong("amount_htg")), sessionId).stream().findFirst().orElse(null);
    }

    /**
     * Un joueur a toutes les cles : il gagne (le premier a les avoir reunies si plusieurs
     * les ont, apres le retrait d'une cle). Le verrou de la prime doit etre tenu.
     */
    private boolean completeIfWon(Long bountyId, Instant now) {
        int total = count("SELECT COUNT(*) FROM bounty_keys WHERE bounty_id = ?", bountyId);
        if (total == 0) {
            return false;
        }
        List<Long> candidates = jdbc.query("""
                SELECT f.user_id FROM bounty_key_finds f
                WHERE f.bounty_id = ?
                GROUP BY f.user_id
                HAVING COUNT(*) = ?
                ORDER BY MAX(f.found_at) ASC, f.user_id ASC
                """, (rs, row) -> rs.getLong("user_id"), bountyId, total);
        // Mode abonnement : les cles d'un joueur sans abonnement sont en pause, il ne peut
        // pas gagner tant qu'il n'est pas reabonne (SubscriptionActivatedEvent).
        boolean subscriptionMode = subscriptionService.enabled();
        Long winnerId = candidates.stream()
                .filter(id -> !subscriptionMode || subscriptionService.currentPlan(id).bounty())
                .findFirst().orElse(null);
        if (winnerId == null) {
            return false;
        }
        jdbc.update("""
                UPDATE bounties SET status = 'WON', winner_user_id = ?, finished_at = ?, payout_status = 'PENDING',
                       updated_at = ?
                WHERE id = ? AND status = 'RUNNING'
                """, winnerId, Timestamp.from(now), Timestamp.from(now), bountyId);
        long amount = jdbc.queryForObject("SELECT amount_htg FROM bounties WHERE id = ?", Long.class, bountyId);
        String winnerName = maskedName(winnerId);
        log.info("Chasse aux cles : prime {} gagnee par le joueur {} ({} HTG)", bountyId, winnerId, amount);
        auditService.record(null, "BOUNTY_WON", "Bounty", String.valueOf(bountyId), null,
                "joueur " + winnerId + ", " + amount + " HTG");
        publishNews("🏆 " + config().name() + " est terminée !",
                "Gagnant : " + winnerName + ", premier joueur à réunir toutes les clés (" + total + "). Prime : " + amount
                        + " HTG. Bravo !");
        notificationService.notifyUser(winnerId, NotificationMessages.bountyWon(config().name(), bountyId, amount));
        if (config().autoPayout()) {
            payLocked(null, bountyId);
        }
        return true;
    }

    /** Une chasse est-elle en cours ? (invitation a s'abonner apres un sans-faute gratuit) */
    @Transactional(readOnly = true)
    public boolean running() {
        return count("SELECT COUNT(*) FROM bounties WHERE status = 'RUNNING'") > 0;
    }

    /**
     * Un joueur reprend un plan qui donne droit a la chasse : s'il avait deja toutes les
     * cles (en pause), il peut gagner maintenant. Apres le commit de l'abonnement, dans sa
     * propre transaction : jamais sous les verrous du portefeuille.
     */
    @TransactionalEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onSubscriptionActivated(SubscriptionActivatedEvent event) {
        List<Long> running = jdbc.query("SELECT id FROM bounties WHERE status = 'RUNNING' FOR UPDATE",
                (rs, row) -> rs.getLong("id"));
        for (Long id : running) {
            completeIfWon(id, Instant.now());
        }
    }

    // =================================================================================
    // App joueur
    // =================================================================================

    @Transactional(readOnly = true)
    public HuntResponse hunt(Long viewerId) {
        Config config = config();
        // La prime en cours, sinon la derniere gagnee : elle reste affichee jusqu'a la suivante.
        List<Long> shown = jdbc.query("""
                SELECT id FROM bounties WHERE status IN ('RUNNING', 'WON')
                ORDER BY (status = 'RUNNING') DESC, started_at DESC, id DESC LIMIT 1
                """, (rs, row) -> rs.getLong("id"));
        PlayerBounty bounty = null;
        List<LeaderboardEntry> top = List.of();
        LeaderboardEntry me = null;
        if (!shown.isEmpty()) {
            Long id = shown.get(0);
            List<LeaderboardEntry> ranked = leaderboard(id, viewerId);
            top = ranked.stream().filter(e -> e.rank() <= TOP).toList();
            me = ranked.stream().filter(LeaderboardEntry::me).findFirst().orElse(null);
            bounty = playerBounty(id, viewerId);
        }
        return new HuntResponse(config.name(), config.subtitle(), bounty, top, me, hallOfFame());
    }

    private PlayerBounty playerBounty(Long id, Long viewerId) {
        // Mode abonnement : 2e indice pour les abonnes, 3e pour le plan le plus haut. Les
        // indices caches sont seulement comptes (pour inviter a s'abonner).
        boolean subscriptionMode = subscriptionService.enabled();
        int level = !subscriptionMode ? 1 : viewerId == null ? 1 : subscriptionService.currentPlan(viewerId).hintLevel();
        List<PlayerKey> keys = jdbc.query("""
                SELECT k.position, k.name, k.color, k.hint, k.hint2, k.hint3,
                       EXISTS (SELECT 1 FROM bounty_key_finds f WHERE f.key_id = k.id AND f.user_id = ?) AS mine,
                       (SELECT COUNT(*) FROM bounty_key_finds f WHERE f.key_id = k.id) AS found
                FROM bounty_keys k WHERE k.bounty_id = ? ORDER BY k.position
                """, (rs, row) -> {
                    String hint2 = rs.getString("hint2");
                    String hint3 = rs.getString("hint3");
                    int locked = !subscriptionMode ? 0
                            : (hint2 != null && level < 2 ? 1 : 0) + (hint3 != null && level < 3 ? 1 : 0);
                    return new PlayerKey(rs.getInt("position"), rs.getString("name"), rs.getString("color"),
                            rs.getString("hint"), rs.getBoolean("mine"), rs.getInt("found"),
                            subscriptionMode && level >= 2 ? hint2 : null,
                            subscriptionMode && level >= 3 ? hint3 : null, locked);
                }, viewerId, id);
        int myKeys = (int) keys.stream().filter(PlayerKey::foundByMe).count();
        int players = count("SELECT COUNT(DISTINCT user_id) FROM bounty_key_finds WHERE bounty_id = ?", id);
        return jdbc.queryForObject("""
                SELECT b.id, b.amount_htg, b.status, b.in_order, b.started_at, b.finished_at, b.winner_user_id,
                       u.first_name, u.last_name
                FROM bounties b LEFT JOIN users u ON u.id = b.winner_user_id
                WHERE b.id = ?
                """, (rs, row) -> new PlayerBounty(rs.getLong("id"), rs.getLong("amount_htg"), rs.getString("status"),
                rs.getBoolean("in_order"), instant(rs, "started_at"), instant(rs, "finished_at"),
                rs.getObject("winner_user_id") == null ? null
                        : SoloLeaderboardService.mask(rs.getString("first_name"), rs.getString("last_name")),
                players, myKeys, keys), id);
    }

    /** Classement complet d'une prime (les {@value #TOP} premiers et le joueur qui regarde). */
    private List<LeaderboardEntry> leaderboard(Long bountyId, Long viewerId) {
        List<Long> userIds = new ArrayList<>();
        List<LeaderboardEntry> rows = jdbc.query(RANKED + """
                SELECT ranked.* FROM ranked
                WHERE ranked.rk <= ? OR ranked.user_id = ?
                ORDER BY ranked.rk
                """, (rs, row) -> {
                    userIds.add(rs.getLong("user_id"));
                    return new LeaderboardEntry(rs.getInt("rk"),
                            SoloLeaderboardService.mask(rs.getString("first_name"), rs.getString("last_name")),
                            rs.getInt("nb"), positions(rs.getString("positions")), instant(rs, "last_at"),
                            viewerId != null && viewerId == rs.getLong("user_id"), null);
                }, bountyId, TOP, viewerId);
        // Badge du plan payant (mode abonnement) ; un joueur sans abonnement a ses cles en pause.
        Map<Long, String> plans = subscriptionService.paidPlans(userIds);
        List<LeaderboardEntry> entries = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            LeaderboardEntry e = rows.get(i);
            entries.add(new LeaderboardEntry(e.rank(), e.displayName(), e.keys(), e.positions(), e.lastFoundAt(),
                    e.me(), plans.get(userIds.get(i))));
        }
        return entries;
    }

    /** Joueurs d'une prime : nombre de cles, puis le premier a avoir obtenu sa derniere cle. */
    private static final String RANKED = """
            WITH per_player AS (
                SELECT f.user_id, COUNT(*) AS nb, MAX(f.found_at) AS last_at,
                       GROUP_CONCAT(k.position ORDER BY k.position SEPARATOR ',') AS positions
                FROM bounty_key_finds f JOIN bounty_keys k ON k.id = f.key_id
                WHERE f.bounty_id = ?
                GROUP BY f.user_id
            ),
            ranked AS (
                SELECT p.*, u.first_name, u.last_name,
                       ROW_NUMBER() OVER (ORDER BY p.nb DESC, p.last_at ASC, p.user_id ASC) AS rk
                FROM per_player p JOIN users u ON u.id = p.user_id
            )
            """;

    private List<HallOfFameEntry> hallOfFame() {
        return jdbc.query("""
                SELECT b.id, b.amount_htg, b.finished_at, u.first_name, u.last_name,
                       (SELECT COUNT(*) FROM bounty_keys k WHERE k.bounty_id = b.id) AS nb
                FROM bounties b JOIN users u ON u.id = b.winner_user_id
                WHERE b.status = 'WON'
                ORDER BY b.finished_at DESC, b.id DESC
                LIMIT ?
                """, (rs, row) -> new HallOfFameEntry(rs.getLong("id"),
                SoloLeaderboardService.mask(rs.getString("first_name"), rs.getString("last_name")),
                rs.getLong("amount_htg"), rs.getInt("nb"), instant(rs, "finished_at")), HALL_OF_FAME);
    }

    // =================================================================================
    // Back-office : reglages
    // =================================================================================

    @Transactional(readOnly = true)
    public Config config() {
        String name = settingsService.getString(SettingKeys.APP_BOUNTY_NAME, DEFAULT_NAME);
        String subtitle = settingsService.getString(SettingKeys.APP_BOUNTY_SUBTITLE, DEFAULT_SUBTITLE);
        boolean auto = Boolean.parseBoolean(settingsService.getString(SettingKeys.APP_BOUNTY_AUTO_PAYOUT, "false"));
        return new Config(blank(name) ? DEFAULT_NAME : name, blank(subtitle) ? DEFAULT_SUBTITLE : subtitle, auto);
    }

    @Transactional
    public Config setConfig(Long actorId, Config config) {
        Config current = config();
        if (!current.name().equals(config.name().trim())) {
            settingsService.update(actorId, SettingKeys.APP_BOUNTY_NAME, config.name().trim());
        }
        if (!current.subtitle().equals(config.subtitle().trim())) {
            settingsService.update(actorId, SettingKeys.APP_BOUNTY_SUBTITLE, config.subtitle().trim());
        }
        if (current.autoPayout() != config.autoPayout()) {
            settingsService.update(actorId, SettingKeys.APP_BOUNTY_AUTO_PAYOUT, String.valueOf(config.autoPayout()));
        }
        return config();
    }

    // =================================================================================
    // Back-office : primes
    // =================================================================================

    @Transactional(readOnly = true)
    public List<AdminSummary> list() {
        return jdbc.query("""
                SELECT b.*, u.first_name, u.last_name,
                       (SELECT COUNT(*) FROM bounty_keys k WHERE k.bounty_id = b.id) AS nb_keys,
                       (SELECT COUNT(DISTINCT f.user_id) FROM bounty_key_finds f WHERE f.bounty_id = b.id) AS players
                FROM bounties b LEFT JOIN users u ON u.id = b.winner_user_id
                ORDER BY (b.status = 'RUNNING') DESC, b.created_at DESC, b.id DESC
                """, (rs, row) -> new AdminSummary(rs.getLong("id"), rs.getString("title"), rs.getLong("amount_htg"),
                rs.getString("status"), rs.getInt("nb_keys"), rs.getInt("players"), fullName(rs),
                rs.getString("payout_status"), instant(rs, "started_at"), instant(rs, "finished_at"),
                instant(rs, "created_at")));
    }

    @Transactional(readOnly = true)
    public AdminDetail get(Long id) {
        List<AdminKey> keys = jdbc.query("""
                SELECT k.*, q.title AS quiz_title, q.game_mode, q.status, q.hidden, q.is_test,
                       q.close_on_perfect, q.ticket_price_credits,
                       (SELECT COUNT(*) FROM bounty_key_finds f WHERE f.key_id = k.id) AS found,
                       ff.found_at AS first_at, fu.first_name, fu.last_name
                FROM bounty_keys k
                LEFT JOIN quizzes q ON q.id = k.quiz_id
                LEFT JOIN bounty_key_finds ff ON ff.id = (SELECT f.id FROM bounty_key_finds f WHERE f.key_id = k.id
                                                          ORDER BY f.found_at, f.id LIMIT 1)
                LEFT JOIN users fu ON fu.id = ff.user_id
                WHERE k.bounty_id = ?
                ORDER BY k.position
                """, (rs, row) -> new AdminKey(rs.getLong("id"), rs.getInt("position"), rs.getString("name"),
                rs.getString("color"), rs.getString("hint"), rs.getString("hint2"), rs.getString("hint3"),
                rs.getObject("quiz_id", Long.class),
                rs.getString("quiz_title"), instant(rs, "placed_at"), rs.getInt("found"),
                rs.getObject("first_at") == null ? null : join(rs.getString("first_name"), rs.getString("last_name")),
                instant(rs, "first_at"), keyWarnings(rs, subscriptionService.enabled())), id);

        List<AdminLeaderboardEntry> leaderboard = jdbc.query(RANKED + "SELECT * FROM ranked ORDER BY rk LIMIT 200",
                (rs, row) -> new AdminLeaderboardEntry(rs.getInt("rk"), rs.getLong("user_id"),
                        join(rs.getString("first_name"), rs.getString("last_name")), rs.getInt("nb"),
                        positions(rs.getString("positions")), instant(rs, "last_at")), id);

        List<Refusal> refusals = jdbc.query("""
                SELECT e.*, u.first_name, u.last_name, a.first_name AS a_first, a.last_name AS a_last
                FROM bounty_exclusions e JOIN users u ON u.id = e.user_id
                LEFT JOIN users a ON a.id = e.created_by_id
                WHERE e.bounty_id = ? ORDER BY e.created_at
                """, (rs, row) -> new Refusal(rs.getLong("user_id"), join(rs.getString("first_name"),
                rs.getString("last_name")), rs.getString("reason"), rs.getInt("keys_removed"),
                rs.getObject("created_by_id") == null ? null : join(rs.getString("a_first"), rs.getString("a_last")),
                instant(rs, "created_at")), id);

        return jdbc.query("""
                SELECT b.*, u.first_name, u.last_name FROM bounties b LEFT JOIN users u ON u.id = b.winner_user_id
                WHERE b.id = ?
                """, (rs, row) -> new AdminDetail(rs.getLong("id"), rs.getString("title"), rs.getLong("amount_htg"),
                rs.getBoolean("in_order"), rs.getString("status"), instant(rs, "started_at"),
                instant(rs, "finished_at"), rs.getObject("winner_user_id", Long.class), fullName(rs),
                rs.getString("payout_status"), instant(rs, "paid_at"), rs.getString("cancel_reason"),
                instant(rs, "created_at"), keys, leaderboard, refusals), id).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("Prime"));
    }

    /** Quiz solo ou cacher une cle ; les refuses sont listes avec leur raison. */
    @Transactional(readOnly = true)
    public List<QuizOption> quizOptions() {
        return jdbc.query("""
                SELECT q.id, q.title, q.status, q.hidden, q.is_test, q.close_on_perfect, q.ticket_price_credits,
                       q.game_mode
                FROM quizzes q
                WHERE q.game_mode = 'SOLO' AND q.status NOT IN ('CANCELLED', 'FINISHED')
                ORDER BY q.title
                """, (rs, row) -> {
                    String refusal = refusal(rs, subscriptionService.enabled());
                    return new QuizOption(rs.getLong("id"), rs.getString("title"), rs.getString("status"),
                            rs.getBoolean("hidden"), refusal == null, refusal);
                });
    }

    @Transactional
    public AdminDetail create(Long actorId, CreateRequest request) {
        Timestamp now = Timestamp.from(Instant.now());
        GeneratedKeyHolder holder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO bounties (title, amount_htg, in_order, status, created_by_id, created_at, updated_at)
                    VALUES (?, ?, ?, 'DRAFT', ?, ?, ?)
                    """, new String[] {"id"});
            statement.setString(1, request.title().trim());
            statement.setLong(2, request.amountHtg());
            statement.setBoolean(3, request.inOrder());
            statement.setObject(4, actorId);
            statement.setTimestamp(5, now);
            statement.setTimestamp(6, now);
            return statement;
        }, holder);
        Long id = holder.getKey().longValue();
        for (int position = 1; position <= request.keyCount(); position++) {
            insertKey(id, position);
        }
        auditService.record(actorId, "BOUNTY_CREATED", "Bounty", String.valueOf(id), null,
                request.title().trim() + ", " + request.amountHtg() + " HTG, " + request.keyCount() + " cle(s)");
        return get(id);
    }

    /** Titre et montant toujours modifiables (avant la victoire) ; l'ordre, seulement en brouillon. */
    @Transactional
    public AdminDetail update(Long actorId, Long id, UpdateRequest request) {
        Bounty bounty = lock(id);
        bounty.requireEditable();
        if (bounty.inOrder() != request.inOrder() && !"DRAFT".equals(bounty.status())) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "L'ordre des cles ne peut plus changer une fois la prime lancee.");
        }
        jdbc.update("UPDATE bounties SET title = ?, amount_htg = ?, in_order = ?, updated_at = ? WHERE id = ?",
                request.title().trim(), request.amountHtg(), request.inOrder(), Timestamp.from(Instant.now()), id);
        if (bounty.amountHtg() != request.amountHtg()) {
            auditService.record(actorId, "BOUNTY_AMOUNT_CHANGED", "Bounty", String.valueOf(id),
                    bounty.amountHtg() + " HTG", request.amountHtg() + " HTG");
        }
        return get(id);
    }

    /**
     * Nombre de cles : ajoutees ou retirees a la fin. Une cle deja trouvee ne peut pas etre
     * retiree. Retirer des cles d'une prime en cours peut la faire gagner tout de suite.
     */
    @Transactional
    public AdminDetail setKeyCount(Long actorId, Long id, int keyCount) {
        Bounty bounty = lock(id);
        bounty.requireEditable();
        int current = count("SELECT COUNT(*) FROM bounty_keys WHERE bounty_id = ?", id);
        if (keyCount > current) {
            for (int position = current + 1; position <= keyCount; position++) {
                Long keyId = insertKey(id, position);
                if ("RUNNING".equals(bounty.status())) {
                    // Pas encore cachee : introuvable tant qu'aucun quiz n'est choisi.
                    log.info("Chasse aux cles : cle {} ajoutee a la prime en cours {}", keyId, id);
                }
            }
        } else if (keyCount < current) {
            int found = count("""
                    SELECT COUNT(*) FROM bounty_key_finds f JOIN bounty_keys k ON k.id = f.key_id
                    WHERE k.bounty_id = ? AND k.position > ?
                    """, id, keyCount);
            if (found > 0) {
                throw new ApiException(ErrorCode.CONFLICT,
                        "Impossible de retirer une cle deja trouvee par un joueur.");
            }
            jdbc.update("DELETE FROM bounty_keys WHERE bounty_id = ? AND position > ?", id, keyCount);
        }
        jdbc.update("UPDATE bounties SET updated_at = ? WHERE id = ?", Timestamp.from(Instant.now()), id);
        auditService.record(actorId, "BOUNTY_KEYS_CHANGED", "Bounty", String.valueOf(id),
                current + " cle(s)", keyCount + " cle(s)");
        if (keyCount < current && "RUNNING".equals(bounty.status())) {
            completeIfWon(id, Instant.now());
        }
        return get(id);
    }

    /**
     * Nom, couleur, indice et quiz d'une cle. Changer le quiz d'une cle deja trouvee est
     * refuse ; la cacher (ou la deplacer) pendant la prime fait partir son compteur de
     * maintenant : seules les parties lancees ensuite comptent.
     */
    @Transactional
    public AdminDetail updateKey(Long actorId, Long id, Long keyId, KeyRequest request) {
        Bounty bounty = lock(id);
        bounty.requireEditable();
        List<Long> currentQuiz = jdbc.query("SELECT quiz_id FROM bounty_keys WHERE id = ? AND bounty_id = ?",
                (rs, row) -> rs.getObject("quiz_id", Long.class), keyId, id);
        if (currentQuiz.isEmpty()) {
            throw ApiException.notFound("Cle");
        }
        Long before = currentQuiz.get(0);
        Long after = request.quizId();
        boolean moved = before == null ? after != null : !before.equals(after);
        Timestamp now = Timestamp.from(Instant.now());
        if (moved) {
            if (count("SELECT COUNT(*) FROM bounty_key_finds WHERE key_id = ?", keyId) > 0) {
                throw new ApiException(ErrorCode.CONFLICT,
                        "Cette cle a deja ete trouvee : elle ne peut plus changer de quiz.");
            }
            if ("RUNNING".equals(bounty.status()) && bounty.inOrder()) {
                checkNoGap(id, keyId, after != null);
            }
            if (after != null) {
                checkQuiz(after);
                if (count("SELECT COUNT(*) FROM bounty_keys WHERE bounty_id = ? AND quiz_id = ? AND id <> ?",
                        id, after, keyId) > 0) {
                    throw new ApiException(ErrorCode.CONFLICT, "Ce quiz contient deja une cle de cette prime.");
                }
            }
        }
        String hint = request.hint() == null || request.hint().isBlank() ? null : request.hint().trim();
        String hint2 = request.hint2() == null || request.hint2().isBlank() ? null : request.hint2().trim();
        String hint3 = request.hint3() == null || request.hint3().isBlank() ? null : request.hint3().trim();
        jdbc.update("""
                UPDATE bounty_keys SET name = ?, color = ?, hint = ?, hint2 = ?, hint3 = ?, quiz_id = ?,
                       placed_at = CASE WHEN ? THEN ? ELSE placed_at END, updated_at = ?
                WHERE id = ?
                """, request.name().trim(), request.color().toUpperCase(), hint, hint2, hint3, after,
                moved, "RUNNING".equals(bounty.status()) && after != null ? now : null, now, keyId);
        if (moved) {
            auditService.record(actorId, "BOUNTY_KEY_PLACED", "BountyKey", String.valueOf(keyId),
                    before == null ? null : "quiz " + before, after == null ? null : "quiz " + after);
        }
        return get(id);
    }

    /**
     * Ordre impose, prime en cours : les cles cachees sont toujours les premieres (pas de
     * trou). Cacher la cle n demande les cles 1 a n-1 cachees ; retirer la cle n de son
     * quiz demande qu'aucune cle apres elle ne soit cachee.
     */
    private void checkNoGap(Long bountyId, Long keyId, boolean placing) {
        int position = jdbc.queryForObject("SELECT position FROM bounty_keys WHERE id = ?", Integer.class, keyId);
        if (placing && count("SELECT COUNT(*) FROM bounty_keys WHERE bounty_id = ? AND position < ? AND quiz_id IS NULL",
                bountyId, position) > 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR,
                    "Cles dans l'ordre : cachez d'abord les cles precedentes.");
        }
        if (!placing && count("SELECT COUNT(*) FROM bounty_keys WHERE bounty_id = ? AND position > ? AND quiz_id IS NOT NULL",
                bountyId, position) > 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR,
                    "Cles dans l'ordre : une cle suivante est deja cachee, celle-ci doit le rester.");
        }
    }

    /**
     * Lancement : au moins une cle cachee (les autres pourront l'etre ensuite ; dans
     * l'ordre impose, ce sont les premieres), aucune autre prime en cours. Pour gagner,
     * il faut toujours toutes les cles prevues.
     */
    @Transactional
    public AdminDetail start(Long actorId, Long id) {
        // Toutes les primes : deux lancements simultanes ne peuvent pas passer tous les deux.
        jdbc.queryForList("SELECT id FROM bounties ORDER BY id FOR UPDATE", Long.class);
        Bounty bounty = lock(id);
        if (!"DRAFT".equals(bounty.status())) {
            throw new ApiException(ErrorCode.CONFLICT, "Seule une prime en brouillon peut etre lancee.");
        }
        if (count("SELECT COUNT(*) FROM bounties WHERE status = 'RUNNING' AND id <> ?", id) > 0) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Une autre prime est deja en cours : terminez-la ou annulez-la d'abord.");
        }
        int keys = count("SELECT COUNT(*) FROM bounty_keys WHERE bounty_id = ?", id);
        if (keys == 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, "La prime n'a aucune cle.");
        }
        int placed = count("SELECT COUNT(*) FROM bounty_keys WHERE bounty_id = ? AND quiz_id IS NOT NULL", id);
        if (placed == 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR,
                    "Cachez au moins une cle dans un quiz solo avant le lancement.");
        }
        if (bounty.inOrder() && count("SELECT COUNT(*) FROM bounty_keys WHERE bounty_id = ? AND quiz_id IS NOT NULL "
                + "AND position > ?", id, placed) > 0) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR,
                    "Cles dans l'ordre : seules les premieres cles peuvent etre cachees (par exemple 1 et 2, pas 1 et 3).");
        }
        for (Long quizId : jdbc.queryForList("SELECT quiz_id FROM bounty_keys WHERE bounty_id = ? AND quiz_id IS NOT NULL",
                Long.class, id)) {
            checkQuiz(quizId);
        }
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("UPDATE bounty_keys SET placed_at = ?, updated_at = ? WHERE bounty_id = ? AND quiz_id IS NOT NULL",
                now, now, id);
        jdbc.update("UPDATE bounties SET status = 'RUNNING', started_at = ?, updated_at = ? WHERE id = ?", now, now, id);
        auditService.record(actorId, "BOUNTY_STARTED", "Bounty", String.valueOf(id), null,
                bounty.amountHtg() + " HTG, " + keys + " cle(s) dont " + placed + " cachee(s)");
        publishNews("🗝️ " + config().name() + " commence !",
                "Clés cachées dans les quiz solo : " + keys + ". Le premier joueur qui les réunit toutes remporte "
                        + bounty.amountHtg() + " HTG. Indices et classement dans l'Actualité.");
        return get(id);
    }

    /** Annulation : la prime s'arrete sans gagnant ; un brouillon est simplement supprime. */
    @Transactional
    public void cancel(Long actorId, Long id, String reason) {
        Bounty bounty = lock(id);
        if ("DRAFT".equals(bounty.status())) {
            jdbc.update("DELETE FROM bounties WHERE id = ?", id);
            auditService.record(actorId, "BOUNTY_DELETED", "Bounty", String.valueOf(id), null, null);
            return;
        }
        if (!"RUNNING".equals(bounty.status())) {
            throw new ApiException(ErrorCode.CONFLICT, "Seule une prime en cours peut etre annulee.");
        }
        Timestamp now = Timestamp.from(Instant.now());
        String trimmed = reason == null || reason.isBlank() ? null : reason.trim();
        jdbc.update("""
                UPDATE bounties SET status = 'CANCELLED', finished_at = ?, cancel_reason = ?, updated_at = ?
                WHERE id = ?
                """, now, trimmed, now, id);
        auditService.record(actorId, "BOUNTY_CANCELLED", "Bounty", String.valueOf(id), "RUNNING", trimmed);
    }

    /** Versement de la prime au gagnant, sur son solde de gains (retirable). */
    @Transactional
    public AdminDetail pay(Long actorId, Long id) {
        Bounty bounty = lock(id);
        if (!"WON".equals(bounty.status()) || !"PENDING".equals(bounty.payoutStatus())) {
            throw new ApiException(ErrorCode.CONFLICT, "Cette prime n'attend pas de versement.");
        }
        payLocked(actorId, id);
        return get(id);
    }

    /**
     * Refus du gagnant, avant le versement : ses cles de cette prime sont retirees, il ne
     * peut plus en collecter, et la prime reprend pour les autres avec les memes cles.
     */
    @Transactional
    public AdminDetail refuseWinner(Long actorId, Long id, String reason) {
        Bounty bounty = lock(id);
        if (!"WON".equals(bounty.status()) || !"PENDING".equals(bounty.payoutStatus())) {
            throw new ApiException(ErrorCode.CONFLICT,
                    "Seul le gagnant d'une prime pas encore versee peut etre refuse.");
        }
        Long winnerId = jdbc.queryForObject("SELECT winner_user_id FROM bounties WHERE id = ?", Long.class, id);
        Timestamp now = Timestamp.from(Instant.now());
        int removed = jdbc.update("DELETE FROM bounty_key_finds WHERE bounty_id = ? AND user_id = ?", id, winnerId);
        jdbc.update("""
                INSERT INTO bounty_exclusions (bounty_id, user_id, reason, keys_removed, created_by_id, created_at)
                VALUES (?, ?, ?, ?, ?, ?)
                """, id, winnerId, reason.trim(), removed, actorId, now);
        jdbc.update("""
                UPDATE bounties SET status = 'RUNNING', winner_user_id = NULL, finished_at = NULL,
                       payout_status = NULL, updated_at = ?
                WHERE id = ?
                """, now, id);
        auditService.record(actorId, "BOUNTY_WINNER_REFUSED", "Bounty", String.valueOf(id),
                "joueur " + winnerId, reason.trim());
        log.info("Chasse aux cles : gagnant {} de la prime {} refuse, {} cle(s) retiree(s)", winnerId, id, removed);
        publishNews("🗝️ " + config().name() + " continue !",
                "La victoire annoncée n'a pas été validée par l'équipe RAF. La chasse reprend : prime de "
                        + bounty.amountHtg() + " HTG.");
        notificationService.notifyUser(winnerId, NotificationMessages.bountyRefused(config().name(), id));
        return get(id);
    }

    private void payLocked(Long actorId, Long id) {
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT winner_user_id, amount_htg, payout_status FROM bounties WHERE id = ?", id);
        if (!"PENDING".equals(row.get("payout_status"))) {
            return;
        }
        Long winnerId = ((Number) row.get("winner_user_id")).longValue();
        long amount = ((Number) row.get("amount_htg")).longValue();
        WalletTransaction tx = walletService.credit(winnerId, BalanceType.WINNINGS, amount,
                WalletTransactionType.PRIZE, "Bounty", String.valueOf(id), "bounty-prize:" + id,
                config().name() + " : prime remportée");
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("""
                UPDATE bounties SET payout_status = 'PAID', payout_transaction_id = ?, paid_by_id = ?, paid_at = ?,
                       updated_at = ?
                WHERE id = ?
                """, tx.getId(), actorId, now, now, id);
        auditService.record(actorId, "BOUNTY_PAID", "Bounty", String.valueOf(id), null,
                "joueur " + winnerId + ", " + amount + " HTG");
        notificationService.notifyUser(winnerId, NotificationMessages.bountyPaid(config().name(), id, amount));
    }

    // =================================================================================
    // Outils
    // =================================================================================

    private record KeyRow(Long id, Long bountyId, int position, String name, String color, Instant placedAt) {
    }

    private record Bounty(Long id, String status, boolean inOrder, long amountHtg, String payoutStatus) {
        void requireEditable() {
            if (!"DRAFT".equals(status) && !"RUNNING".equals(status)) {
                throw new ApiException(ErrorCode.CONFLICT, "Cette prime est terminee : elle ne peut plus changer.");
            }
        }
    }

    private Bounty lock(Long id) {
        return jdbc.query("SELECT id, status, in_order, amount_htg, payout_status FROM bounties WHERE id = ? FOR UPDATE",
                (rs, row) -> new Bounty(rs.getLong("id"), rs.getString("status"), rs.getBoolean("in_order"),
                        rs.getLong("amount_htg"), rs.getString("payout_status")), id)
                .stream().findFirst().orElseThrow(() -> ApiException.notFound("Prime"));
    }

    private Long insertKey(Long bountyId, int position) {
        String[] preset = DEFAULT_KEYS[(position - 1) % DEFAULT_KEYS.length];
        String name = position <= DEFAULT_KEYS.length ? preset[0] : preset[0] + " " + position;
        Timestamp now = Timestamp.from(Instant.now());
        GeneratedKeyHolder holder = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var statement = connection.prepareStatement("""
                    INSERT INTO bounty_keys (bounty_id, position, name, color, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, new String[] {"id"});
            statement.setLong(1, bountyId);
            statement.setInt(2, position);
            statement.setString(3, name);
            statement.setString(4, preset[1]);
            statement.setTimestamp(5, now);
            statement.setTimestamp(6, now);
            return statement;
        }, holder);
        return holder.getKey().longValue();
    }

    private void checkQuiz(Long quizId) {
        List<String> refusals = jdbc.query("""
                SELECT q.id, q.title, q.status, q.hidden, q.is_test, q.close_on_perfect, q.ticket_price_credits,
                       q.game_mode
                FROM quizzes q WHERE q.id = ?
                """, (rs, row) -> {
                    String refusal = refusal(rs, subscriptionService.enabled());
                    return refusal == null ? "" : refusal;
                }, quizId);
        if (refusals.isEmpty()) {
            throw ApiException.notFound("Quiz");
        }
        if (!refusals.get(0).isEmpty()) {
            throw new ApiException(ErrorCode.VALIDATION_ERROR, refusals.get(0));
        }
    }

    /** Quiz ou une cle ne peut pas etre cachee ; null s'il convient. */
    /**
     * @param subscriptionMode mode abonnement : tous les quiz solo sont gratuits et restent
     *        ouverts apres un sans-faute, ces deux refus ne s'appliquent plus
     */
    private static String refusal(ResultSet rs, boolean subscriptionMode) throws SQLException {
        if (!"SOLO".equals(rs.getString("game_mode"))) {
            return "Une cle ne se cache que dans un quiz solo.";
        }
        if (!subscriptionMode && rs.getBoolean("close_on_perfect")) {
            return "Ce quiz se ferme au premier sans-faute : un seul joueur pourrait y trouver la cle.";
        }
        if (!subscriptionMode && rs.getInt("ticket_price_credits") <= 0) {
            return "Ce quiz est gratuit : seules les parties payantes donnent une cle.";
        }
        String status = rs.getString("status");
        if ("CANCELLED".equals(status) || "FINISHED".equals(status)) {
            return "Ce quiz est termine.";
        }
        return null;
    }

    /** Ce qui rend une cle introuvable aujourd'hui, pour l'ecran du back-office. */
    private static List<String> keyWarnings(ResultSet rs, boolean subscriptionMode) throws SQLException {
        List<String> warnings = new ArrayList<>();
        if (rs.getObject("quiz_id") == null) {
            warnings.add("Pas encore cachee : choisissez un quiz solo.");
            return warnings;
        }
        String refusal = refusal(rs, subscriptionMode);
        if (refusal != null) {
            warnings.add(refusal);
        }
        if (rs.getBoolean("hidden")) {
            warnings.add("Quiz masque (disjoncteur ou back-office) : la cle est introuvable tant qu'il l'est.");
        }
        String status = rs.getString("status");
        if (!"RUNNING".equals(status) && !"CLOSING".equals(status)) {
            warnings.add("Quiz pas ouvert (" + status + ") : personne ne peut y jouer.");
        }
        if (rs.getBoolean("is_test")) {
            warnings.add("Quiz de test : invisible des joueurs.");
        }
        return warnings;
    }

    private boolean isStaffOrTest(Long userId) {
        Boolean excluded = jdbc.queryForObject("SELECT (u.is_test OR " + STAFF.formatted("u.id") + ") FROM users u WHERE u.id = ?",
                Boolean.class, userId);
        return Boolean.TRUE.equals(excluded);
    }

    private String maskedName(Long userId) {
        return jdbc.queryForObject("SELECT first_name, last_name FROM users WHERE id = ?",
                (rs, row) -> SoloLeaderboardService.mask(rs.getString("first_name"), rs.getString("last_name")),
                userId);
    }

    /** Message automatique dans l'Actualite (jamais le quiz d'une cle). */
    private void publishNews(String title, String body) {
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update("""
                INSERT INTO news_posts (title, body, pinned, published, published_at, created_by_id, created_at, updated_at)
                VALUES (?, ?, FALSE, TRUE, ?, NULL, ?, ?)
                """, title, body, now, now, now);
    }

    private int count(String sql, Object... args) {
        Long value = jdbc.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value.intValue();
    }

    private static List<Integer> positions(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }
        return Arrays.stream(csv.split(",")).map(String::trim).map(Integer::valueOf).toList();
    }

    private static String fullName(ResultSet rs) throws SQLException {
        return rs.getObject("winner_user_id") == null ? null
                : join(rs.getString("first_name"), rs.getString("last_name"));
    }

    private static String join(String first, String last) {
        return ((first == null ? "" : first.trim()) + " " + (last == null ? "" : last.trim())).trim();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
