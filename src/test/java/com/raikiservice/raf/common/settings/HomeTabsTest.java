package com.raikiservice.raf.common.settings;

import java.util.ArrayList;
import java.util.List;

import com.raikiservice.raf.common.error.ErrorCode;
import com.raikiservice.raf.common.settings.HomeTabsService.HomeTab;
import com.raikiservice.raf.common.settings.HomeTabsService.HomeTabs;
import com.raikiservice.raf.support.IntegrationTest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

/** Onglets de l'accueil : noms, icones, ordre, affiches ou caches, onglet d'arrivee. */
class HomeTabsTest extends IntegrationTest {

    @Autowired private HomeTabsService homeTabs;

    private List<HomeTab> defaults() {
        return homeTabs.get().tabs().stream()
                .map(t -> new HomeTab(t.key(), t.defaultLabel(), null, null, null, t.defaultIcon(), true))
                .sorted((a, b) -> Integer.compare(index(a.key()), index(b.key())))
                .toList();
    }

    private static int index(String key) {
        return List.of("actualite", "entrainement", "groupe", "solo").indexOf(key);
    }

    @AfterEach
    void reset() {
        homeTabs.update(null, defaults(), "actualite");
    }

    @Test
    void withoutSettingsNothingChanges() {
        homeTabs.update(null, defaults(), "actualite");
        HomeTabs tabs = homeTabs.get();
        assertThat(tabs.tabs()).extracting(HomeTab::key).containsExactly("actualite", "entrainement", "groupe", "solo");
        assertThat(tabs.tabs()).allMatch(HomeTab::visible);
        assertThat(tabs.tabs()).allMatch(t -> t.labelFr() == null && t.labelHt() == null);
        assertThat(tabs.tabs()).extracting(HomeTab::icon).containsExactly("bell", "star", "users", "flame");
        assertThat(tabs.defaultTab()).isEqualTo("actualite");
    }

    @Test
    void renameHideReorderAndChooseTheDefault() {
        List<HomeTab> tabs = new ArrayList<>(defaults());
        HomeTab solo = tabs.remove(3);
        tabs.add(0, new HomeTab("solo", null, "Défis", "Defi", "trophy", null, true));
        tabs.set(3, new HomeTab("groupe", null, null, null, null, null, false));

        HomeTabs saved = homeTabs.update(null, tabs, "solo");

        assertThat(saved.tabs()).extracting(HomeTab::key).containsExactly("solo", "actualite", "entrainement", "groupe");
        HomeTab first = saved.tabs().get(0);
        assertThat(first.labelFr()).isEqualTo("Défis");
        assertThat(first.labelHt()).isEqualTo("Defi");
        assertThat(first.icon()).isEqualTo("trophy");
        assertThat(first.defaultLabel()).isEqualTo(solo.defaultLabel());
        assertThat(saved.tabs().get(3).visible()).isFalse();
        assertThat(saved.defaultTab()).isEqualTo("solo");
    }

    @Test
    void settingsAreChecked() {
        List<HomeTab> hidden = defaults().stream()
                .map(t -> new HomeTab(t.key(), null, null, null, null, null, false)).toList();
        assertApiError(ErrorCode.SETTING_INVALID, () -> homeTabs.update(null, hidden, "actualite"));

        List<HomeTab> tabs = new ArrayList<>(defaults());
        tabs.set(0, new HomeTab("actualite", null, null, null, null, null, false));
        assertApiError(ErrorCode.SETTING_INVALID, () -> homeTabs.update(null, tabs, "actualite"));

        List<HomeTab> tooLong = new ArrayList<>(defaults());
        tooLong.set(0, new HomeTab("actualite", null, "Un nom beaucoup trop long", null, null, null, true));
        assertApiError(ErrorCode.SETTING_INVALID, () -> homeTabs.update(null, tooLong, "actualite"));

        List<HomeTab> icon = new ArrayList<>(defaults());
        icon.set(0, new HomeTab("actualite", null, null, null, "inconnue", null, true));
        assertApiError(ErrorCode.SETTING_INVALID, () -> homeTabs.update(null, icon, "actualite"));

        assertApiError(ErrorCode.SETTING_INVALID, () -> homeTabs.update(null, defaults().subList(0, 3), "actualite"));
    }
}
