package com.raikiservice.raf.common.settings;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.raikiservice.raf.common.error.ApiException;
import com.raikiservice.raf.common.error.ErrorCode;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Onglets de l'accueil de l'app joueur (Actualite, Entrainement, En groupe, Solo),
 * reglables au back-office (ecran App joueur) et lus sans connexion par l'app
 * ({@code GET /api/public/home-tabs}).
 *
 * <ul>
 *   <li>Nom francais et nom kreyol (vide = nom par defaut et sa traduction).</li>
 *   <li>Affiche ou cache : cacher n'enleve que l'onglet. Ses quiz restent ouverts par
 *       lien, notification ou invitation ; un lien vers l'onglet cache mene a l'onglet
 *       par defaut. Au moins un onglet reste affiche.</li>
 *   <li>Ordre, icone (parmi celles de l'app) et onglet ouvert a l'arrivee (affiche).</li>
 * </ul>
 * Sans reglage, rien ne change. En mode abonnement, l'app cache toujours l'Entrainement.
 */
@Service
@RequiredArgsConstructor
public class HomeTabsService {

    public static final int LABEL_MAX = 20;

    /** Onglets connus, dans l'ordre par defaut : cle (= ?onglet= de l'app), nom, icone. */
    public enum Tab {
        ACTUALITE("actualite", "Actualité", "bell"),
        ENTRAINEMENT("entrainement", "Entraînement", "star"),
        GROUPE("groupe", "En groupe", "users"),
        SOLO("solo", "Solo", "flame");

        final String key;
        final String defaultLabel;
        final String defaultIcon;

        Tab(String key, String defaultLabel, String defaultIcon) {
            this.key = key;
            this.defaultLabel = defaultLabel;
            this.defaultIcon = defaultIcon;
        }
    }

    /** Icones de l'app joueur (ui/icon.component.ts). */
    public static final List<String> ICONS = List.of("coin", "cash", "ticket", "trophy", "crown", "star", "home",
            "chest", "sound", "bell", "heart", "comment", "user", "users", "clock", "question", "gift", "lock",
            "check", "phone", "mail", "key", "device", "shield", "bank", "flame", "vote", "settings", "info",
            "hourglass", "play");

    private final SettingsService settingsService;

    /**
     * Un onglet : labelFr / labelHt null = nom par defaut ; defaultLabel sert d'apercu au
     * back-office et de repli a l'app.
     */
    public record HomeTab(String key, String defaultLabel, String labelFr, String labelHt, String icon,
            String defaultIcon, boolean visible) {
    }

    /** Onglets dans l'ordre d'affichage, et l'onglet ouvert a l'arrivee. */
    public record HomeTabs(List<HomeTab> tabs, String defaultTab, List<String> icons) {
    }

    @Transactional(readOnly = true)
    public HomeTabs get() {
        Map<String, Tab> known = known();
        List<HomeTab> tabs = new ArrayList<>();
        for (String key : order(known)) {
            Tab tab = known.get(key);
            tabs.add(new HomeTab(tab.key, tab.defaultLabel, text(key, "label_fr"), text(key, "label_ht"),
                    icon(tab), tab.defaultIcon, visible(key)));
        }
        String byDefault = Objects.requireNonNullElse(
                settingsService.getString(SettingKeys.APP_HOME_TABS + ".default", Tab.ACTUALITE.key), Tab.ACTUALITE.key);
        String defaultTab = tabs.stream().filter(HomeTab::visible).map(HomeTab::key)
                .filter(byDefault::equals).findFirst()
                .orElse(tabs.stream().filter(HomeTab::visible).map(HomeTab::key).findFirst().orElse(Tab.ACTUALITE.key));
        return new HomeTabs(tabs, defaultTab, ICONS);
    }

    /** Remplace tout le reglage (ordre = ordre de la liste). Chaque valeur changee est tracee. */
    @Transactional
    public HomeTabs update(Long adminId, List<HomeTab> tabs, String defaultTab) {
        Map<String, Tab> known = known();
        if (tabs == null || tabs.size() != known.size()
                || !new HashSet<>(tabs.stream().map(HomeTab::key).toList()).equals(known.keySet())) {
            throw new ApiException(ErrorCode.SETTING_INVALID, "Chaque onglet doit apparaitre une fois.");
        }
        if (tabs.stream().noneMatch(HomeTab::visible)) {
            throw new ApiException(ErrorCode.SETTING_INVALID, "Au moins un onglet doit rester affiche.");
        }
        if (tabs.stream().noneMatch(tab -> tab.visible() && tab.key().equals(defaultTab))) {
            throw new ApiException(ErrorCode.SETTING_INVALID, "L'onglet ouvert a l'arrivee doit etre affiche.");
        }
        for (HomeTab tab : tabs) {
            checkLabel(tab.labelFr());
            checkLabel(tab.labelHt());
            if (tab.icon() != null && !ICONS.contains(tab.icon())) {
                throw new ApiException(ErrorCode.SETTING_INVALID, "Icone inconnue : " + tab.icon() + ".");
            }
        }

        change(adminId, SettingKeys.APP_HOME_TABS + ".order",
                String.join(",", tabs.stream().map(HomeTab::key).toList()));
        change(adminId, SettingKeys.APP_HOME_TABS + ".default", defaultTab);
        for (HomeTab tab : tabs) {
            String prefix = SettingKeys.APP_HOME_TABS + "." + tab.key();
            change(adminId, prefix + ".visible", String.valueOf(tab.visible()));
            change(adminId, prefix + ".label_fr", clean(tab.labelFr()));
            change(adminId, prefix + ".label_ht", clean(tab.labelHt()));
            String icon = tab.icon() == null || tab.icon().equals(known.get(tab.key()).defaultIcon) ? "" : tab.icon();
            change(adminId, prefix + ".icon", icon);
        }
        return get();
    }

    private static Map<String, Tab> known() {
        Map<String, Tab> known = new LinkedHashMap<>();
        for (Tab tab : Tab.values()) {
            known.put(tab.key, tab);
        }
        return known;
    }

    /** Ordre enregistre, onglets inconnus ignores, onglets manquants ajoutes a la fin. */
    private List<String> order(Map<String, Tab> known) {
        String saved = Objects.requireNonNullElse(settingsService.getString(SettingKeys.APP_HOME_TABS + ".order", ""), "");
        List<String> order = new ArrayList<>();
        Arrays.stream(saved.split(",")).map(String::trim).filter(known::containsKey)
                .filter(key -> !order.contains(key)).forEach(order::add);
        known.keySet().stream().filter(key -> !order.contains(key)).forEach(order::add);
        return order;
    }

    private boolean visible(String key) {
        String value = settingsService.getString(SettingKeys.APP_HOME_TABS + "." + key + ".visible", "true");
        return value == null || value.isBlank() || Boolean.parseBoolean(value.trim());
    }

    private String text(String key, String field) {
        String value = settingsService.getString(SettingKeys.APP_HOME_TABS + "." + key + "." + field, "");
        return value == null || value.isBlank() ? null : value.trim();
    }

    private String icon(Tab tab) {
        String value = text(tab.key, "icon");
        return value != null && ICONS.contains(value) ? value : tab.defaultIcon;
    }

    private static void checkLabel(String label) {
        if (label != null && label.trim().length() > LABEL_MAX) {
            throw new ApiException(ErrorCode.SETTING_INVALID,
                    "Un nom d'onglet fait au plus " + LABEL_MAX + " caracteres.");
        }
    }

    private static String clean(String label) {
        return label == null ? "" : label.trim();
    }

    /** N'ecrit (et ne trace) que ce qui change. */
    private void change(Long adminId, String key, String value) {
        String current = settingsService.getString(key, null);
        if (!Objects.equals(current == null ? "" : current, value)) {
            settingsService.update(adminId, key, value);
        }
    }
}
