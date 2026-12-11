package app.signalroom.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.UiModeManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.OperationCanceledException;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

@androidx.media3.common.util.UnstableApi
public final class MainActivity extends Activity {
    private enum Tab {
        LIVE("Live TV", "◉", "Browse channels from your active playlist."),
        MOVIES("Movies", "▶", "Browse on-demand movies."),
        SERIES("Series", "▤", "Browse shows and episodes."),
        FAVORITES("Favorites", "★", "Keep your favorite channels and titles close.");

        final String title, icon, description;
        Tab(String title, String icon, String description) {
            this.title = title;
            this.icon = icon;
            this.description = description;
        }
    }

    private static final int PICK_FILE = 10;
    private static final int PAGE_SIZE = 96;
    private static final String STATE_SETTINGS_OPEN = "settings_open";
    private static final Uri RELEASES = Uri.parse("https://github.com/samcex/samplay/releases");
    private final ArtworkLoader artwork = new ArtworkLoader();
    private final ThreadPoolExecutor detailsWork = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new LinkedBlockingQueue<>());
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Set<String> unlocked = new HashSet<>();
    private final StringBuilder digits = new StringBuilder();
    private final Runnable tuneDigits = this::finishNumber;
    private final int resultListId = View.generateViewId();
    private final Runnable updateSearch = this::refreshSearchResults;
    private Ui ui;
    private Appearance appearance;
    private boolean settingsOpen;
    private LibraryStore store;
    private final PairingRelay pairingRelay = new PairingRelay(BuildConfig.PAIRING_SITE);
    private final Runnable pairingPoll = this::pollPairing;
    private PairingRelay.Session pairingSession;
    private AlertDialog pairingDialog, pairingConfirmation;
    private TextView pairingStatus;
    private int pairingGeneration;
    private Playback playback;
    private CastController cast;
    private final CastController.Listener castListener = this::onCastChanged;
    private CatalogIndex.Row castRow;
    private CatalogIndex.Rows castQueue;
    private ChannelPanel channelPanel;
    private List<PlaylistClient.Source> sources = new ArrayList<>();
    private PlaylistClient.Source active;
    private CatalogIndex library;
    private List<Catalog.Entry> episodes = new ArrayList<>();
    private CatalogIndex.Rows playbackQueue;
    private CatalogIndex.Row playing, previous, next;
    private Catalog.Entry show;
    private PlaylistClient.Details seriesDetails = PlaylistClient.Details.EMPTY;
    private Integer season;
    private Set<String> favorites = new HashSet<>();
    private Set<String> locked = new HashSet<>();
    private String group, query = "";
    private Tab tab = Tab.LIVE;
    private Catalog.Sort sort;
    private boolean tv, wide, dead;
    private AbsListView list;
    private TextView defaultAction, resultCount;
    private LinearLayout resultsPanel;
    private EditText searchInput;
    private CancellationSignal rowsSignal;
    private boolean searchOpen, focusSearchResults;
    private int returnPosition = -1;
    private int renderGeneration;

    @Override protected void attachBaseContext(Context base) {
        appearance = Appearance.load(base);
        super.attachBaseContext(appearance.applyTo(base));
    }

    @Override protected void onCreate(Bundle state) {
        setTheme(R.style.AppTheme);
        super.onCreate(state);
        settingsOpen = state != null && state.getBoolean(STATE_SETTINGS_OPEN);
        ui = new Ui(this);
        store = new LibraryStore(this);
        sort = store.sort();
        UiModeManager modes = (UiModeManager) getSystemService(UI_MODE_SERVICE);
        tv = modes.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION;
        // Phones and tablets cast to TVs; the TV build plays everything itself.
        cast = tv ? null : CastController.get(this);
        if (cast != null) cast.setListener(castListener);
        playback = new Playback(this, ui, cast);
        sources = store.sources();
        render();
        PlaylistClient.Source selected = findSource(store.selected());
        if (selected == null && !sources.isEmpty()) selected = sources.get(0);
        if (selected != null) select(selected);
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean(STATE_SETTINGS_OPEN, settingsOpen);
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (!playback.isOpen()) render();
    }

    private void render() {
        clearChannelPanel();
        int generation = ++renderGeneration;
        int position = returnPosition;
        returnPosition = -1;
        wide = tv || getResources().getConfiguration().screenWidthDp >= 760;
        screenBars(tv);
        cancelRows();
        list = null;
        searchInput = null;
        resultsPanel = null;
        defaultAction = null;
        if (settingsOpen) {
            renderSettings();
            return;
        }
        LinearLayout shell = wide ? ui.row() : ui.column();
        shell.setGravity(Gravity.TOP);
        shell.setBackground(ui.backdrop());
        setContentView(shell);
        if (wide) {
            shell.addView(sidebar(), ui.size(224, -1));
            shell.addView(ui.divider(), new LinearLayout.LayoutParams(ui.dp(1), -1));
        }
        LinearLayout content = ui.column();
        if (wide) shell.addView(content, new LinearLayout.LayoutParams(0, -1, 1));
        else shell.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        int inset = wide ? 32 : 16;
        content.setPadding(ui.dp(inset), ui.dp(wide ? 24 : 12), ui.dp(inset), ui.dp(wide ? 16 : 0));
        if (!wide) {
            LinearLayout brand = ui.row();
            brand.addView(wordmark(), new LinearLayout.LayoutParams(0, -2, 1));
            brand.addView(ui.chip("Playlists", false, this::playlistManager), ui.size(-2, -2));
            TextView settings = ui.chip(getString(R.string.settings), false, this::openSettings);
            LinearLayout.LayoutParams settingsLayout = ui.size(-2, -2);
            settingsLayout.setMarginStart(ui.dp(8));
            brand.addView(settings, settingsLayout);
            content.addView(brand, ui.size(-1, -2));
            ui.gap(content, 14);
        }
        if (cast != null && cast.isCasting()) {
            content.addView(castBanner(), ui.size(-1, -2));
            ui.gap(content, 12);
        }
        if (active == null) {
            addEmptyLibrary(content);
            if (tv && defaultAction != null) defaultAction.requestFocus();
        } else {
            renderLibrary(content, generation, position);
        }
        if (!wide) {
            LinearLayout dock = ui.row();
            dock.setBackground(ui.liquidDock());
            ui.pad(dock, 6, 5);
            dock.addView(tabs(false), ui.size(-1, -2));
            LinearLayout.LayoutParams dockLayout = ui.size(-1, -2);
            dockLayout.setMargins(ui.dp(14), ui.dp(6), ui.dp(14), ui.dp(10));
            shell.addView(dock, dockLayout);
            LiquidMotion.sweep(dock, 160);
        }
    }

    private LinearLayout castBanner() {
        LinearLayout banner = ui.row();
        banner.setBackground(ui.liquidGlass(18, true));
        ui.pad(banner, 14, 9);
        String title = cast.title();
        TextView label = ui.text("●  " + getString(R.string.cast_playing_on, cast.deviceName())
                + (title.isEmpty() ? "" : "  ·  " + title), 13, ui.text, true);
        label.setMaxLines(2);
        label.setEllipsize(TextUtils.TruncateAt.END);
        banner.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        if (castRow != null && castQueue != null) {
            CatalogIndex.Row row = castRow;
            CatalogIndex.Rows queue = castQueue;
            LinearLayout.LayoutParams layout = ui.size(-2, -2);
            layout.setMarginStart(ui.dp(8));
            banner.addView(ui.chip("Controls", true, () -> open(row, queue)), layout);
        }
        LinearLayout.LayoutParams stopLayout = ui.size(-2, -2);
        stopLayout.setMarginStart(ui.dp(6));
        banner.addView(ui.chip("Stop", false, cast::disconnect), stopLayout);
        LiquidMotion.glassIn(banner, 0);
        LiquidMotion.sweep(banner, 220);
        return banner;
    }

    private void onCastChanged(boolean connectionChanged) {
        if (dead) return;
        if (playback.isOpen()) {
            playback.onCastChanged();
            return;
        }
        if (!connectionChanged) return;
        if (!cast.isCasting()) {
            castRow = null;
            castQueue = null;
        }
        if (!settingsOpen) render();
    }

    private LinearLayout sidebar() {
        LinearLayout rail = ui.column();
        rail.setBackgroundColor(ui.rail);
        rail.setPadding(ui.dp(18), ui.dp(24), ui.dp(18), ui.dp(20));
        rail.addView(wordmark(), ui.size(-1, -2));
        if (active != null) {
            ui.gap(rail, 6);
            TextView source = ui.text(active.name(), 12, ui.muted, false);
            source.setSingleLine(true);
            source.setEllipsize(TextUtils.TruncateAt.END);
            rail.addView(source, ui.size(-1, -2));
        }
        ui.gap(rail, 28);
        rail.addView(ui.label("LIBRARY"), ui.size(-1, -2));
        ui.gap(rail, 8);
        rail.addView(tabs(true), ui.size(-1, -2));
        rail.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
        rail.addView(ui.button("Playlists", false, this::playlistManager), ui.size(-1, -2));
        ui.gap(rail, 8);
        rail.addView(ui.button(getString(R.string.settings), false, this::openSettings), ui.size(-1, -2));
        return rail;
    }

    private void openSettings() {
        hideKeyboard();
        settingsOpen = true;
        render();
    }

    private void closeSettings() {
        settingsOpen = false;
        render();
    }

    private void renderSettings() {
        ScrollView screen = new ScrollView(this);
        screen.setFillViewport(true);
        screen.setBackground(ui.backdrop());
        LinearLayout content = ui.column();
        int inset = wide ? 32 : 18;
        content.setPadding(ui.dp(inset), ui.dp(wide ? 24 : 14), ui.dp(inset), ui.dp(22));
        int width = Math.min(760, getResources().getConfiguration().screenWidthDp);
        FrameLayout.LayoutParams page = new FrameLayout.LayoutParams(ui.dp(width), -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        screen.addView(content, page);
        setContentView(screen);

        LinearLayout heading = ui.row();
        TextView title = ui.text(getString(R.string.settings), wide ? 37 : 31, ui.text, true);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        heading.addView(ui.button(getString(R.string.settings_back), false, this::closeSettings), ui.size(-2, -2));
        content.addView(heading, ui.size(-1, -2));
        ui.gap(content, 18);

        LinearLayout display = settingsSection(content, R.string.settings_appearance);
        LinearLayout choices = ui.row();
        for (Appearance choice : Appearance.values()) {
            TextView control = ui.button(getString(choice.label), choice == appearance, () -> {
                if (choice == appearance) return;
                choice.save(this);
                recreate();
            });
            LinearLayout.LayoutParams choiceLayout = new LinearLayout.LayoutParams(0, -2, 1);
            if (choice == Appearance.LIGHT) choiceLayout.setMarginStart(ui.dp(10));
            choices.addView(control, choiceLayout);
            if (tv && choice == appearance) control.requestFocus();
        }
        display.addView(choices, ui.size(-1, -2));
        if (tv) {
            LinearLayout upload = settingsSection(content, R.string.settings_tv_upload);
            upload.addView(ui.text(getString(R.string.pair_mac, store.uploadAddress()), 16, ui.accent, true),
                    ui.size(-1, -2));
            ui.gap(upload, 12);
            upload.addView(ui.button(getString(R.string.pair_with_phone), false, this::pairWithPhone), ui.size(-1, -2));
        }

        LinearLayout about = settingsSection(content, R.string.settings_about);
        about.addView(ui.text(getString(R.string.settings_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                16, ui.text, false), ui.size(-1, -2));
        ui.gap(about, 12);
        about.addView(ui.button(getString(R.string.settings_releases), false, this::openReleases), ui.size(-1, -2));
    }

    private LinearLayout settingsSection(LinearLayout content, int label) {
        LinearLayout panel = ui.column();
        panel.setBackground(ui.card(16));
        ui.pad(panel, 18, 16);
        TextView heading = ui.text(getString(label), 16, ui.text, true);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        panel.addView(heading, ui.size(-1, -2));
        ui.gap(panel, 12);
        content.addView(panel, ui.size(-1, -2));
        ui.gap(content, 12);
        LiquidMotion.glassIn(panel, 30);
        LiquidMotion.sweep(panel, 220);
        return panel;
    }

    private void openReleases() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, RELEASES));
        } catch (ActivityNotFoundException unavailable) {
            toast(getString(R.string.settings_releases_fallback));
        }
    }

    private TextView wordmark() {
        TextView brand = ui.text(getString(R.string.app_name), wide ? 23 : 22, ui.text, true);
        brand.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.signal_mark, 0, 0, 0);
        brand.setCompoundDrawablePadding(ui.dp(7));
        brand.setSingleLine();
        return brand;
    }

    private LinearLayout tabs(boolean vertical) {
        LinearLayout tabs = vertical ? ui.column() : ui.row();
        for (Tab item : Tab.values()) {
            View button = ui.navItem(item.title, item.icon, item == tab && show == null, vertical, () -> {
                tab = item;
                resetFilter();
                render();
            });
            LinearLayout.LayoutParams layout = vertical ? ui.size(-1, -2) : new LinearLayout.LayoutParams(0, -2, 1);
            if (vertical) layout.bottomMargin = ui.dp(4);
            tabs.addView(button, layout);
        }
        return tabs;
    }

    private void addEmptyLibrary(LinearLayout content) {
        if (tv) {
            TextView address = ui.text(getString(R.string.pair_mac, store.uploadAddress()), 20, ui.accent, true);
            content.addView(address, ui.size(-1, -2));
            ui.gap(content, 12);
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        LinearLayout inside = ui.column();
        inside.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(inside);
        content.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout card = ui.column();
        card.setBackground(ui.gradient(new int[]{getColor(R.color.app_welcome_start),
                getColor(R.color.app_welcome_mid), getColor(R.color.app_welcome_end)}, 24, ui.glassRim));
        ui.pad(card, wide ? 38 : 23, wide ? 33 : 25);
        inside.addView(card, ui.size(-1, -2));
        card.addView(ui.label("IPTV PLAYER"), ui.size(-1, -2));
        ui.gap(card, 13);
        card.addView(ui.text("Your channels.\nOne place.", wide ? 48 : 34, ui.text, true), ui.size(-1, -2));
        ui.gap(card, 13);
        TextView description = ui.text("Add an M3U playlist or sign in with Xtream Codes to start watching.", 16, ui.muted, false);
        description.setLineSpacing(ui.dp(4), 1);
        card.addView(description, ui.size(-1, -2));
        ui.gap(card, 24);
        defaultAction = ui.button("Add playlist   +", true, this::chooseSourceType);
        card.addView(defaultAction, ui.size(wide ? 175 : -1, -2));
        ui.gap(inside, 14);
        TextView formats = ui.text("M3U link  ·  M3U file  ·  Xtream Codes", 13, ui.muted, false);
        formats.setGravity(Gravity.CENTER);
        inside.addView(formats, ui.size(-1, -2));
    }

    private void renderLibrary(LinearLayout content, int generation, int position) {
        LinearLayout heading = ui.row();
        TextView title = ui.text(show == null ? tab.title : Catalog.displayLabel(show.title()), wide ? 30 : 24, ui.text, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        heading.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        if (show != null) {
            heading.addView(ui.chip("‹ Back", false, () -> {
                resetFilter();
                render();
            }), ui.size(-2, -2));
        } else if (!wide && active != null) {
            TextView source = ui.text(active.name(), 12, ui.muted, false);
            source.setSingleLine(true);
            source.setEllipsize(TextUtils.TruncateAt.END);
            source.setMaxWidth(ui.dp(150));
            heading.addView(source, ui.size(-2, -2));
        }
        content.addView(heading, ui.size(-1, -2));
        LiquidMotion.glassIn(title, 0);
        ui.gap(content, wide ? 12 : 10);
        if (show == null) {
            if (wide) {
                content.addView(toolsRow(), ui.size(-1, -2));
            } else {
                HorizontalScrollView scroller = new HorizontalScrollView(this);
                scroller.setHorizontalScrollBarEnabled(false);
                scroller.addView(toolsRow(), new ViewGroup.LayoutParams(-2, -2));
                content.addView(scroller, ui.size(-1, -2));
            }
        } else {
            LinearLayout controls = ui.row();
            controls.addView(ui.chip(season == null ? "All seasons" : "Season " + season, season != null,
                    this::chooseSeason), ui.size(-2, -2));
            if (!seriesDetails.equals(PlaylistClient.Details.EMPTY)) {
                TextView about = ui.chip("Series details", false, this::showSeriesDetails);
                LinearLayout.LayoutParams spacing = ui.size(-2, -2);
                spacing.leftMargin = ui.dp(8);
                controls.addView(about, spacing);
            }
            content.addView(controls, ui.size(-1, -2));
        }
        ui.gap(content, 10);
        if (searchOpen && show == null) addSearchField(content);
        resultsPanel = ui.column();
        content.addView(resultsPanel, new LinearLayout.LayoutParams(-1, 0, 1));
        if (tv && !searchOpen && defaultAction != null) defaultAction.requestFocus();
        loadRows(resultsPanel, generation, position);
    }

    private void refreshSearchResults() {
        if (searchInput != null && resultsPanel != null) loadRows(resultsPanel, ++renderGeneration, 0);
    }

    private void cancelRows() {
        handler.removeCallbacks(updateSearch);
        if (rowsSignal != null) rowsSignal.cancel();
    }

    private void loadRows(LinearLayout content, int generation, int position) {
        cancelRows();
        CancellationSignal signal = new CancellationSignal();
        rowsSignal = signal;
        Set<String> hiddenGroups = new HashSet<>(locked);
        hiddenGroups.removeAll(unlocked);
        CatalogIndex.Rows rows = show == null
                ? library.rows(tabKind(), favorites, group, query, hiddenGroups, sort)
                : new EpisodeRows(seasonEpisodes());
        boolean showMatchesFirst = searchOpen && !query.isEmpty() && position <= 0;
        if (content.getChildCount() == 0) {
            content.addView(ui.text("Loading titles…", 16, ui.muted, false), ui.size(-1, -2));
        }
        work.execute(() -> {
            try {
                signal.throwIfCanceled();
                if (showMatchesFirst) {
                    List<CatalogIndex.Row> first = rows.page(0, PAGE_SIZE, signal);
                    boolean hasMore = first.size() == PAGE_SIZE;
                    displayRows(content, generation, rows, first.size(), 0, 0, first, hasMore);
                    if (hasMore) {
                        int actualCount = rows.size(signal);
                        runOnUiThread(() -> {
                            if (dead || generation != renderGeneration || list == null || playback.isOpen()) return;
                            EntriesAdapter adapter = (EntriesAdapter) list.getAdapter();
                            adapter.count = actualCount;
                            adapter.notifyDataSetChanged();
                            resultCount.setText(resultsLabel(actualCount, false));
                        });
                    }
                } else {
                    int count = rows.size(signal);
                    int selected = count == 0 ? 0 : Math.max(0, Math.min(position, count - 1));
                    int offset = selected / PAGE_SIZE * PAGE_SIZE;
                    List<CatalogIndex.Row> first = count == 0 ? Collections.emptyList()
                            : rows.page(offset, PAGE_SIZE, signal);
                    displayRows(content, generation, rows, count, selected, offset, first, false);
                }
            } catch (OperationCanceledException ignored) {
                // A newer query owns the results.
            } catch (RuntimeException error) {
                runOnUiThread(() -> {
                    if (dead || generation != renderGeneration || playback.isOpen()) return;
                    clearChannelPanel();
                    content.removeAllViews();
                    list = null;
                    content.addView(ui.text(safeError(error), 16, ui.muted, false), ui.size(-1, -2));
                });
            }
        });
    }

    private void displayRows(LinearLayout content, int generation, CatalogIndex.Rows rows, int count,
                             int selected, int pageOffset, List<CatalogIndex.Row> first, boolean counting) {
        runOnUiThread(() -> {
            if (dead || generation != renderGeneration || playback.isOpen()) return;
            clearChannelPanel();
            content.removeAllViews();
            list = null;
            showRows(content, rows, count, selected, pageOffset, first, counting);
        });
    }

    private String resultsLabel(int count, boolean counting) {
        String results = counting ? getString(R.string.search_matches)
                : getResources().getQuantityString(R.plurals.catalog_items, count, count);
        if (!query.isEmpty()) results += "  ·  “" + query + "”";
        if (group != null) results += "  ·  " + Catalog.displayLabel(group) + (isLocked(group) ? "  ·  Locked" : "");
        return results;
    }

    private void showRows(LinearLayout content, CatalogIndex.Rows rows, int count, int selected,
                          int pageOffset, List<CatalogIndex.Row> first, boolean counting) {
        resultCount = ui.label(resultsLabel(count, counting));
        resultCount.setSingleLine();
        resultCount.setEllipsize(TextUtils.TruncateAt.END);
        content.addView(resultCount, ui.size(-1, -2));
        ui.gap(content, 8);
        if (count == 0) {
            String message;
            if (!query.isEmpty()) message = "No titles match your search.";
            else if (tab == Tab.FAVORITES) message = "Open a title’s options to add it to Favorites.";
            else message = "This playlist has no " + tab.title.toLowerCase(Locale.ROOT) + " entries.";
            TextView empty = ui.text(message, 16, ui.muted, false);
            ui.pad(empty, 16, 20);
            empty.setBackground(ui.glass(14));
            content.addView(empty, ui.size(-1, -2));
            return;
        }
        boolean posters = show == null && (tab == Tab.MOVIES || tab == Tab.SERIES);
        if (posters) {
            GridView grid = new GridView(this);
            grid.setNumColumns(GridView.AUTO_FIT);
            grid.setColumnWidth(ui.dp(wide ? 152 : 114));
            grid.setHorizontalSpacing(ui.dp(12));
            grid.setVerticalSpacing(ui.dp(16));
            grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
            list = grid;
        } else {
            ListView rowsView = new ListView(this);
            rowsView.setDivider(null);
            rowsView.setDividerHeight(ui.dp(8));
            list = rowsView;
        }
        list.setId(resultListId);
        if (tv) list.setFocusableInTouchMode(true);
        list.setSelector(ui.rowSelector());
        list.setDrawSelectorOnTop(true);
        list.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, ui.dp(6));
        EntriesAdapter adapter = new EntriesAdapter(rows, count, pageOffset, first, posters);
        if (list instanceof GridView) ((GridView) list).setAdapter(adapter);
        else ((ListView) list).setAdapter(adapter);
        list.setOnItemClickListener((parent, row, position, id) -> {
            CatalogIndex.Row item = adapter.getItem(position);
            if (item == null) return;
            returnPosition = position;
            if (item.entry().kind() == Catalog.Kind.MOVIE) {
                withUnlocked(item.entry().group(), () -> showMovieDetails(item, rows));
            } else {
                open(item, rows);
            }
        });
        list.setOnItemLongClickListener((parent, row, position, id) -> {
            optionsAt(position);
            return true;
        });
        if (tv && tab == Tab.LIVE && show == null) {
            LinearLayout split = ui.row();
            split.addView(list, new LinearLayout.LayoutParams(0, -1, 3));
            channelPanel = new ChannelPanel(this, ui, detailsWork);
            channelPanel.linkTo(list);
            LinearLayout.LayoutParams panelLayout = new LinearLayout.LayoutParams(0, -1, 2);
            panelLayout.leftMargin = ui.dp(14);
            split.addView(channelPanel.view(), panelLayout);
            content.addView(split, new LinearLayout.LayoutParams(-1, 0, 1));
            list.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
                @Override public void onItemSelected(AdapterView<?> parent, View row, int position, long id) {
                    if (parent == list) updateChannelPanel(adapter.getItem(position));
                }

                @Override public void onNothingSelected(AdapterView<?> parent) {
                    if (parent == list) updateChannelPanel(null);
                }
            });
            if (selected >= 0) updateChannelPanel(adapter.getItem(selected));
        } else {
            content.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        }
        if (focusSearchResults || tv && (searchInput == null || !searchInput.hasFocus())) list.requestFocus();
        focusSearchResults = false;
        list.setSelection(selected);
        LiquidMotion.glassIn(list, 20);
    }

    private void updateChannelPanel(CatalogIndex.Row item) {
        if (channelPanel == null || active == null) return;
        Catalog.Entry entry = item == null ? null : item.entry();
        channelPanel.select(active, entry == null || isLocked(entry.group()) ? null : entry);
        detailsWork.purge();
    }

    private void clearChannelPanel() {
        if (channelPanel != null) channelPanel.stop();
        channelPanel = null;
        detailsWork.purge();
    }

    private List<Catalog.Entry> seasonEpisodes() {
        if (season == null) return episodes;
        List<Catalog.Entry> filtered = new ArrayList<>();
        for (Catalog.Entry episode : episodes) {
            if (episode.season() == season) filtered.add(episode);
        }
        return filtered;
    }

    private void chooseSeason() {
        Set<Integer> numbers = new TreeSet<>();
        for (Catalog.Entry entry : episodes) numbers.add(entry.season());
        List<Integer> choices = new ArrayList<>();
        choices.add(null);
        choices.addAll(numbers);
        String[] labels = new String[choices.size()];
        labels[0] = "All seasons";
        for (int i = 1; i < labels.length; i++) labels[i] = "Season " + choices.get(i);
        new AlertDialog.Builder(this).setTitle("Choose a season")
                .setSingleChoiceItems(labels, choices.indexOf(season), (dialog, index) -> {
                    season = choices.get(index);
                    dialog.dismiss();
                    render();
                }).setNegativeButton("Cancel", null).show();
    }

    private LinearLayout toolsRow() {
        LinearLayout tools = ui.row();
        String categoryLabel = group == null ? "Categories" : Catalog.displayLabel(group);
        if (categoryLabel.length() > 18) categoryLabel = categoryLabel.substring(0, 17) + "…";
        TextView categories = ui.chip(categoryLabel + " ▾", group != null, this::categories);
        defaultAction = categories;
        tools.addView(categories, ui.size(-2, -2));
        TextView search = ui.chip(searchOpen ? "Close search" : "Search", searchOpen || !query.isEmpty(), this::search);
        TextView order = ui.chip(sort == Catalog.Sort.ASCENDING ? "A–Z"
                : sort == Catalog.Sort.DESCENDING ? "Z–A" : "Sort", sort != Catalog.Sort.PLAYLIST, this::sort);
        TextView options = ui.chip("Options", false, this::currentOptions);
        for (TextView button : new TextView[]{search, order, options}) {
            LinearLayout.LayoutParams layout = ui.size(-2, -2);
            layout.leftMargin = ui.dp(8);
            tools.addView(button, layout);
        }
        return tools;
    }

    private Catalog.Kind tabKind() {
        return switch (tab) {
            case LIVE -> Catalog.Kind.LIVE;
            case MOVIES -> Catalog.Kind.MOVIE;
            case SERIES -> Catalog.Kind.SERIES;
            case FAVORITES -> null;
        };
    }

    private record EpisodeRows(List<Catalog.Entry> entries) implements CatalogIndex.Rows {
        @Override public int size() { return entries.size(); }

        @Override public List<CatalogIndex.Row> page(int offset, int limit) {
            List<CatalogIndex.Row> rows = new ArrayList<>();
            for (int i = offset; i < entries.size() && i - offset < limit; i++) {
                rows.add(new CatalogIndex.Row(i, entries.get(i)));
            }
            return rows;
        }

        @Override public CatalogIndex.Row adjacent(CatalogIndex.Row current, int direction) {
            int position = (int) current.sequence() + direction;
            return position >= 0 && position < entries.size()
                    ? new CatalogIndex.Row(position, entries.get(position)) : null;
        }
    }

    private final class EntriesAdapter extends BaseAdapter {
        private final CatalogIndex.Rows rows;
        private int count;
        private final boolean posters;
        private final LruCache<Integer, List<CatalogIndex.Row>> pages = new LruCache<>(5);
        private final Set<Integer> pending = new HashSet<>();

        EntriesAdapter(CatalogIndex.Rows rows, int count, int pageOffset, List<CatalogIndex.Row> first, boolean posters) {
            this.posters = posters;
            this.rows = rows;
            this.count = count;
            pages.put(pageOffset, first);
        }

        @Override public int getCount() { return count; }

        @Override public CatalogIndex.Row getItem(int position) {
            int offset = position / PAGE_SIZE * PAGE_SIZE;
            List<CatalogIndex.Row> page = pages.get(offset);
            if (page != null) {
                int index = position - offset;
                return index < page.size() ? page.get(index) : null;
            }
            if (pending.add(offset)) {
                work.execute(() -> {
                    List<CatalogIndex.Row> result;
                    try {
                        result = rows.page(offset, PAGE_SIZE);
                    } catch (RuntimeException error) {
                        runOnUiThread(() -> {
                            if (!dead && list != null && list.getAdapter() == this) toast(safeError(error));
                        });
                        return;
                    }
                    runOnUiThread(() -> {
                        if (dead || list == null || list.getAdapter() != this) return;
                        pending.remove(offset);
                        pages.put(offset, result);
                        notifyDataSetChanged();
                    });
                });
            }
            return null;
        }

        @Override public long getItemId(int position) { return position; }

        @Override public View getView(int position, View previous, ViewGroup parent) {
            CatalogIndex.Row item = getItem(position);
            Catalog.Entry entry = item == null ? null : item.entry();
            if (posters) {
                PosterCard card = previous instanceof PosterCard ? (PosterCard) previous : new PosterCard();
                card.bind(entry);
                return card;
            }
            EntryRow row = previous instanceof EntryRow ? (EntryRow) previous : new EntryRow();
            row.bind(entry);
            return row;
        }
    }

    private final class PosterCard extends LinearLayout {
        private final ImageView image;
        private final TextView placeholder, title, category;

        PosterCard() {
            super(MainActivity.this);
            setOrientation(VERTICAL);
            ui.pad(this, 2, 2);
            FrameLayout cover = new FrameLayout(MainActivity.this);
            cover.setBackground(ui.shape(ui.surfaceHighlight, 12, ui.outline));
            cover.setClipToOutline(true);
            placeholder = ui.text("", 32, ui.accent, true);
            placeholder.setGravity(Gravity.CENTER);
            cover.addView(placeholder, new FrameLayout.LayoutParams(-1, -1));
            image = new ImageView(MainActivity.this);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            cover.addView(image, new FrameLayout.LayoutParams(-1, -1));
            addView(cover, ui.size(-1, wide ? 204 : 172));
            ui.gap(this, 7);
            title = ui.text("", 13.5f, ui.text, true);
            title.setLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            addView(title, ui.size(-1, -2));
            ui.gap(this, 2);
            category = ui.text("", 11.5f, ui.muted, false);
            category.setSingleLine(true);
            category.setEllipsize(TextUtils.TruncateAt.END);
            addView(category, ui.size(-1, -2));
        }

        void bind(Catalog.Entry entry) {
            boolean hidden = entry != null && isLocked(entry.group());
            String name = entry == null ? getString(R.string.loading_row)
                    : hidden ? "Locked title" : Catalog.displayLabel(entry.title());
            placeholder.setText(entry == null || hidden ? "—"
                    : name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(Locale.ROOT));
            title.setText(name);
            category.setText(entry == null ? "" : Catalog.displayLabel(entry.group()));
            artwork.bind(image, entry == null || hidden ? "" : entry.artwork(), placeholder);
        }
    }

    private final class EntryRow extends LinearLayout {
        private final TextView tile, name, category, star;
        private final ImageView logo;

        EntryRow() {
            super(MainActivity.this);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(ui.dp(wide ? 66 : 62));
            ui.pad(this, 12, 9);
            setBackground(ui.card(14));
            FrameLayout badge = new FrameLayout(MainActivity.this);
            badge.setBackground(ui.shape(ui.surfaceHighlight, 10, ui.outline));
            badge.setClipToOutline(true);
            tile = ui.text("", 13, ui.accent, true);
            tile.setGravity(Gravity.CENTER);
            badge.addView(tile, new FrameLayout.LayoutParams(-1, -1));
            logo = new ImageView(MainActivity.this);
            logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
            ui.pad(logo, 4, 4);
            logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            badge.addView(logo, new FrameLayout.LayoutParams(-1, -1));
            addView(badge, ui.size(wide ? 50 : 44, wide ? 50 : 44));
            LinearLayout labels = ui.column();
            labels.setPadding(ui.dp(13), 0, ui.dp(8), 0);
            name = ui.text("", 15.5f, ui.text, true);
            category = ui.text("", 12.5f, ui.muted, false);
            for (TextView text : new TextView[]{name, category}) {
                text.setSingleLine();
                text.setEllipsize(TextUtils.TruncateAt.END);
                labels.addView(text, ui.size(-1, -2));
            }
            addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            star = ui.text("", 18, ui.muted, true);
            star.setGravity(Gravity.CENTER);
            addView(star, ui.size(28, -2));
        }

        void bind(Catalog.Entry entry) {
            if (entry == null) {
                tile.setText("");
                artwork.bind(logo, "", tile);
                name.setText(R.string.loading_row);
                category.setText("");
                star.setText("");
                return;
            }
            boolean hidden = isLocked(entry.group()) && show == null;
            String monogram = entry.title().substring(0, entry.title().offsetByCodePoints(0, 1)).toUpperCase(Locale.ROOT);
            tile.setText(entry.number() > 0 ? String.format(Locale.ROOT, "%02d", entry.number()) : hidden ? "—" : monogram);
            artwork.bind(logo, hidden ? "" : entry.artwork(), tile);
            name.setText(hidden ? "Locked title" : Catalog.displayLabel(entry.title()));
            String subtitle = entry.number() > 0 && !hidden
                    ? "Ch " + entry.number() + "  ·  " + Catalog.displayLabel(entry.group())
                    : Catalog.displayLabel(entry.group());
            category.setText(subtitle);
            boolean starred = favorites.contains(entry.id()) && !hidden;
            star.setText(starred ? "★" : "›");
            star.setTextColor(starred ? ui.accent : ui.muted);
        }
    }

    private void categories() {
        CatalogIndex index = library;
        Catalog.Kind kind = tabKind();
        Set<String> saved = new HashSet<>(favorites);
        runTask("Loading categories…", () -> index.categories(kind, saved), this::showCategories);
    }

    private void showCategories(List<String> groups) {
        String[] choices = new String[groups.size() + 1];
        choices[0] = "All categories";
        for (int i = 0; i < groups.size(); i++) {
            String category = groups.get(i);
            choices[i + 1] = Catalog.displayLabel(category) + (isLocked(category) ? "  ·  Locked" : "");
        }
        new AlertDialog.Builder(this).setTitle("Categories")
                .setSingleChoiceItems(choices, group == null ? 0 : groups.indexOf(group) + 1, (dialog, which) -> {
                    dialog.dismiss();
                    String target = which == 0 ? null : groups.get(which - 1);
                    Runnable apply = () -> {
                        group = target;
                        render();
                    };
                    if (target == null) apply.run();
                    else withUnlocked(target, apply);
                }).setNegativeButton("Cancel", null).show();
    }

    private void search() {
        if (searchOpen) {
            hideKeyboard();
            searchOpen = false;
            query = "";
            render();
            return;
        }
        searchOpen = true;
        render();
        if (searchInput != null) {
            EditText input = searchInput;
            input.requestFocus();
            input.post(() -> {
                if (input == searchInput && input.hasFocus()) {
                    getSystemService(InputMethodManager.class).showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
                }
            });
        }
    }

    private void addSearchField(LinearLayout content) {
        searchInput = field(getString(R.string.search_hint), InputType.TYPE_CLASS_TEXT);
        searchInput.setBackground(ui.shape(ui.surface, 14, ui.outline));
        ui.pad(searchInput, 14, 10);
        searchInput.setMinHeight(ui.dp(44));
        searchInput.setTextSize(15);
        searchInput.setText(query);
        searchInput.setSelection(searchInput.length());
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        searchInput.setNextFocusDownId(resultListId);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                String nextQuery = text.toString().trim();
                if (nextQuery.equals(query)) return;
                query = nextQuery;
                ++renderGeneration;
                cancelRows();
                handler.postDelayed(updateSearch, 150);
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        searchInput.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            hideKeyboard();
            focusSearchResults = true;
            refreshSearchResults();
            return true;
        });
        content.addView(searchInput, ui.size(-1, -2));
        ui.gap(content, 8);
    }

    private void hideKeyboard() {
        if (searchInput != null) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(searchInput.getWindowToken(), 0);
        }
    }

    private void sort() {
        new AlertDialog.Builder(this).setTitle("Sort by")
                .setSingleChoiceItems(new String[]{"Playlist order", "Name A–Z", "Name Z–A"}, sort.ordinal(), (dialog, which) -> {
                    sort = Catalog.Sort.values()[which];
                    store.sort(sort);
                    dialog.dismiss();
                    render();
                }).setNegativeButton("Cancel", null).show();
    }

    private void currentOptions() {
        if (list == null || list.getCount() == 0) {
            if (group != null) toggleCategory(group);
            else toast("Select a title to see its options.");
            return;
        }
        int position = list.getSelectedItemPosition();
        if (position < 0) position = list.getFirstVisiblePosition();
        optionsAt(position);
    }

    private void optionsAt(int position) {
        if (list == null || position < 0 || position >= list.getCount()) return;
        EntriesAdapter adapter = (EntriesAdapter) list.getAdapter();
        CatalogIndex.Row item = adapter.getItem(position);
        if (item == null) return;
        returnPosition = position;
        entryOptions(item, adapter.rows);
    }

    private void entryOptions(CatalogIndex.Row item, CatalogIndex.Rows queue) {
        Catalog.Entry entry = item.entry();
        if (isLocked(entry.group()) && show == null) {
            withUnlocked(entry.group(), () -> {
                render();
                entryOptions(item, queue);
            });
            return;
        }
        boolean starred = favorites.contains(entry.id());
        boolean episode = entry.kind() == Catalog.Kind.EPISODE;
        boolean isShow = entry.kind() == Catalog.Kind.SERIES && !entry.seriesId().isEmpty();
        List<String> options = new ArrayList<>();
        options.add(isShow ? "View episodes" : "Play");
        if (!episode) {
            options.add(starred ? "Remove favorite" : "Add to favorites");
            int categoryAction = locked.contains(entry.group()) ? R.string.unlock_category : R.string.lock_category;
            options.add(getString(categoryAction, Catalog.displayLabel(entry.group())));
        }
        new AlertDialog.Builder(this).setTitle(Catalog.displayLabel(entry.title()))
                .setItems(options.toArray(new String[0]), (dialog, which) -> {
                    if (which == 0) open(item, queue);
                    if (which == 1) {
                        if (starred) favorites.remove(entry.id());
                        else favorites.add(entry.id());
                        store.favorites(active.id(), favorites);
                        render();
                    }
                    if (which == 2) toggleCategory(entry.group());
                }).setNegativeButton("Cancel", null).show();
    }

    private boolean isLocked(String category) {
        return locked.contains(category) && !unlocked.contains(category);
    }

    private void withUnlocked(String category, Runnable after) {
        if (!isLocked(category)) {
            after.run();
            return;
        }
        requestPin(false, () -> {
            unlocked.add(category);
            after.run();
        });
    }

    private void toggleCategory(String category) {
        boolean remove = locked.contains(category);
        requestPin(!store.hasPin(), () -> {
            if (remove) locked.remove(category);
            else locked.add(category);
            unlocked.remove(category);
            store.locked(active.id(), locked);
            render();
        });
    }

    private void requestPin(boolean create, Runnable after) {
        EditText pin = field("4–8 digit PIN", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(create ? "Set parental PIN" : "Enter parental PIN")
                .setView(wrap(pin)).setPositiveButton(create ? "Set PIN" : "Unlock", null)
                .setNegativeButton("Cancel", null).create();
        showInput(dialog, pin);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            String value = pin.getText().toString();
            if (!value.matches("[0-9]{4,8}")) {
                pin.setError("Enter 4–8 digits.");
                return;
            }
            if (!create && !store.acceptsPin(value)) {
                pin.setError("Incorrect PIN.");
                return;
            }
            if (create) store.createPin(value);
            dialog.dismiss();
            after.run();
        });
    }

    private void playlistManager() {
        if (sources.isEmpty()) {
            chooseSourceType();
            return;
        }
        String[] choices = new String[sources.size() + 1];
        for (int i = 0; i < sources.size(); i++) {
            PlaylistClient.Source source = sources.get(i);
            choices[i] = source.name() + (source.equals(active) ? "  ·  Active" : "");
        }
        choices[choices.length - 1] = "Add another playlist";
        new AlertDialog.Builder(this).setTitle("Playlists").setItems(choices, (dialog, which) -> {
            if (which == sources.size()) chooseSourceType();
            else sourceActions(sources.get(which));
        }).setNegativeButton("Close", null).show();
    }

    private void sourceActions(PlaylistClient.Source source) {
        String action = source.equals(active) ? "Return to playlist" : "Open playlist";
        new AlertDialog.Builder(this).setTitle(source.name())
                .setItems(new String[]{action, "Refresh channels", "Remove playlist"}, (dialog, which) -> {
                    if (which == 0 && !source.equals(active)) select(source);
                    if (which == 1) importSource(source, false);
                    if (which == 2) removeSource(source);
                }).setNegativeButton("Back", (dialog, which) -> playlistManager()).show();
    }

    private void removeSource(PlaylistClient.Source source) {
        new AlertDialog.Builder(this).setTitle("Remove playlist?")
                .setMessage(source.name() + " and its favorites will be removed from this device.")
                .setPositiveButton("Remove", (dialog, which) -> {
                    List<PlaylistClient.Source> remaining = new ArrayList<>(sources);
                    remaining.remove(source);
                    PlaylistClient.Source next = source.equals(active) ? (remaining.isEmpty() ? null : remaining.get(0)) : active;
                    if (!store.updateSources(remaining, next == null ? "" : next.id())) {
                        toast("Could not update the playlist library.");
                        return;
                    }
                    sources = remaining;
                    store.remove(source.id());
                    if (source.address().startsWith("content:") && remaining.stream()
                            .noneMatch(other -> other.address().equals(source.address()))) {
                        try {
                            getContentResolver().releasePersistableUriPermission(Uri.parse(source.address()),
                                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        } catch (SecurityException ignored) {
                        }
                    }
                    if (next == null) applyPlaylist(null, null);
                    else if (!next.equals(active)) {
                        applyPlaylist(null, null);
                        select(next);
                    }
                }).setNegativeButton("Cancel", null).show();
    }

    private void chooseSourceType() {
        new AlertDialog.Builder(this).setTitle("Add playlist")
                .setItems(new String[]{"M3U link", "Xtream Codes", "M3U file", getString(R.string.pair_with_phone)}, (dialog, which) -> {
                    if (which == 3) {
                        pairWithPhone();
                    } else if (which == 2) {
                        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                        try {
                            startActivityForResult(picker, PICK_FILE);
                        } catch (android.content.ActivityNotFoundException unavailable) {
                            toast("This device has no file picker. Use an M3U link.");
                        }
                    } else sourceForm(which == 1);
                }).setNegativeButton("Cancel", null).show();
    }

    private void pairWithPhone() {
        String mac = store.uploadAddress();
        int generation = ++pairingGeneration;
        runTask(getString(R.string.pair_starting), () -> pairingRelay.start(mac), session -> {
            if (generation != pairingGeneration) {
                work.execute(() -> pairingRelay.cancel(session));
                return;
            }
            showPairing(mac, session);
        });
    }

    private void showPairing(String mac, PairingRelay.Session session) {
        String url = Uri.parse(BuildConfig.PAIRING_SITE).buildUpon().appendQueryParameter("mac", mac).build().toString();
        LinearLayout panel = ui.column();
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView instructions = ui.text(getString(R.string.pair_instructions), 16, ui.text, false);
        instructions.setGravity(Gravity.CENTER);
        panel.addView(instructions, ui.size(-1, -2));
        ui.gap(panel, 10);
        addPairingQr(panel, url);
        TextView site = ui.text(BuildConfig.PAIRING_SITE, 15, ui.text, true);
        site.setGravity(Gravity.CENTER);
        panel.addView(site, ui.size(-1, -2));
        ui.gap(panel, 12);
        TextView address = ui.text(getString(R.string.pair_mac, mac), 19, ui.text, true);
        address.setGravity(Gravity.CENTER);
        panel.addView(address, ui.size(-1, -2));
        ui.gap(panel, 4);
        TextView code = ui.text(getString(R.string.pair_code_description, session.code()), 20, ui.accent, true);
        code.setGravity(Gravity.CENTER);
        panel.addView(code, ui.size(-1, -2));
        ui.gap(panel, 10);
        pairingStatus = ui.text(getString(R.string.pair_waiting), 14, ui.muted, false);
        pairingStatus.setGravity(Gravity.CENTER);
        panel.addView(pairingStatus, ui.size(-1, -2));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(wrap(panel));
        pairingSession = session;
        pairingDialog = new AlertDialog.Builder(this).setTitle(R.string.pair_with_phone)
                .setView(scroll).setNegativeButton(android.R.string.cancel, null).create();
        pairingDialog.setOnDismissListener(dialog -> {
            handler.removeCallbacks(pairingPoll);
            if (pairingSession == session) {
                pairingSession = null;
                if (!dead) work.execute(() -> pairingRelay.cancel(session));
            }
            pairingDialog = null;
            pairingStatus = null;
        });
        pairingDialog.show();
        handler.post(pairingPoll);
    }

    private void pollPairing() {
        PairingRelay.Session session = pairingSession;
        if (session == null || dead) return;
        work.execute(() -> {
            try {
                PlaylistClient.Source source = pairingRelay.poll(session);
                runOnUiThread(() -> {
                    if (pairingSession != session || dead) return;
                    if (source == null) {
                        pairingStatus.setText(R.string.pair_waiting);
                        handler.postDelayed(pairingPoll, 2500);
                        return;
                    }
                    pairingSession = null;
                    pairingDialog.dismiss();
                    confirmPairing(source);
                    work.execute(() -> pairingRelay.cancel(session));
                });
            } catch (PairingRelay.Ended expired) {
                runOnUiThread(() -> finishPairing(session, R.string.pair_ended));
            } catch (IOException unavailable) {
                runOnUiThread(() -> {
                    if (pairingSession != session || dead) return;
                    pairingStatus.setText(R.string.pair_reconnecting);
                    handler.postDelayed(pairingPoll, 4000);
                });
            } catch (Exception invalid) {
                runOnUiThread(() -> finishPairing(session, R.string.pair_invalid));
            }
        });
    }

    private void finishPairing(PairingRelay.Session session, int message) {
        if (pairingSession != session || dead) return;
        pairingDialog.dismiss();
        toast(getString(message));
    }

    private void confirmPairing(PlaylistClient.Source source) {
        String host = Uri.parse(source.address()).getHost();
        pairingConfirmation = new AlertDialog.Builder(this).setTitle(R.string.pair_confirm_title)
                .setMessage(getString(R.string.pair_confirm_host, host))
                .setPositiveButton(R.string.pair_import, (dialog, which) -> importSource(source, true))
                .setNegativeButton(android.R.string.cancel, null).create();
        pairingConfirmation.setOnDismissListener(dialog -> pairingConfirmation = null);
        pairingConfirmation.show();
    }

    private void addPairingQr(LinearLayout panel, String address) {
        int size = ui.dp(160);
        try {
            BitMatrix matrix = new QRCodeWriter().encode(address, BarcodeFormat.QR_CODE, size, size);
            int[] pixels = new int[size * size];
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) pixels[y * size + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
            }
            ImageView qr = new ImageView(this);
            qr.setImageBitmap(Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888));
            qr.setContentDescription(getString(R.string.pair_qr_description));
            panel.addView(qr, ui.size(160, 160));
            ui.gap(panel, 10);
        } catch (WriterException unavailable) {
            // The address can still be entered on the phone.
        }
    }

    private void sourceForm(boolean xtream) {
        LinearLayout fields = ui.column();
        EditText name = field("Playlist name (optional)", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        EditText address = field(xtream ? "Server URL" : "M3U playlist URL",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            address.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        }
        EditText username = field("Username", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        EditText password = field("Password", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        fields.addView(address);
        fields.addView(name);
        if (xtream) {
            fields.addView(username);
            fields.addView(password);
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(wrap(fields));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(xtream ? "Xtream Codes" : "M3U link")
                .setView(scroll).setPositiveButton("Add playlist", null).setNegativeButton("Cancel", null).create();
        showInput(dialog, address);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button -> {
            try {
                PlaylistClient.Source source = PlaylistClient.Source.create(name.getText().toString(),
                        address.getText().toString(), username.getText().toString(), password.getText().toString(), xtream);
                dialog.dismiss();
                importSource(source, true);
            } catch (IOException invalid) {
                address.setError(invalid.getMessage());
            }
        });
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_FILE || result != RESULT_OK || data == null || data.getData() == null) return;
        Uri uri = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException unavailable) {
            toast("This file provider cannot grant access for future refreshes.");
            return;
        }
        String name = "Local playlist";
        try (android.database.Cursor cursor = getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) name = Catalog.first(cursor.getString(0), name);
        } catch (RuntimeException ignored) {
        }
        importSource(new PlaylistClient.Source(java.util.UUID.randomUUID().toString(), name,
                uri.toString(), "", "", false), true);
    }

    private void importSource(PlaylistClient.Source source, boolean fresh) {
        List<PlaylistClient.Source> updated = new ArrayList<>(sources);
        if (fresh) updated.add(source);
        String message = fresh ? "Importing playlist…" : "Refreshing playlist…";
        runTask(message, progress -> {
            CatalogIndex index = store.replaceCatalog(source.id(), entries -> {
                long[] total = {0};
                Catalog.EntrySink reporting = entry -> {
                    entries.add(entry);
                    if (++total[0] % 10_000 == 0) {
                        progress.accept(message + "\n" + String.format(Locale.getDefault(), "%,d titles", total[0]));
                    }
                };
                Catalog.Entry manifest;
                if (!source.address().startsWith("content:")) {
                    manifest = PlaylistClient.load(source, reporting);
                } else {
                    InputStream file = getContentResolver().openInputStream(Uri.parse(source.address()));
                    if (file == null) throw new IOException("Could not open the selected file.");
                    manifest = PlaylistClient.readM3u(file, null, reporting);
                }
                progress.accept("Preparing titles…");
                return manifest;
            });
            if (!store.updateSources(updated, source.id())) {
                if (fresh) index.remove();
                throw new IOException("Could not save the playlist library.");
            }
            return new ActiveCatalog(index, index.firstKind());
        }, result -> {
            sources = updated;
            applyPlaylist(source, result);
        });
    }

    private void select(PlaylistClient.Source source) {
        List<PlaylistClient.Source> currentSources = new ArrayList<>(sources);
        runTask("Opening playlist…", () -> {
            CatalogIndex result = store.openCatalog(source.id());
            if (result == null) return null;
            if (!store.updateSources(currentSources, source.id())) {
                throw new IOException("Could not save the active playlist.");
            }
            return new ActiveCatalog(result, result.firstKind());
        }, result -> {
            if (result == null) importSource(source, false);
            else applyPlaylist(source, result);
        });
    }

    private record ActiveCatalog(CatalogIndex index, Catalog.Kind firstKind) {}

    private void applyPlaylist(PlaylistClient.Source source, ActiveCatalog catalog) {
        active = source;
        library = catalog == null ? null : catalog.index();
        favorites = source == null ? new HashSet<>() : store.favorites(source.id());
        locked = source == null ? new HashSet<>() : store.locked(source.id());
        unlocked.clear();
        Catalog.Kind first = catalog == null ? Catalog.Kind.LIVE : catalog.firstKind();
        tab = switch (first) {
            case MOVIE -> Tab.MOVIES;
            case SERIES -> Tab.SERIES;
            default -> Tab.LIVE;
        };
        resetFilter();
        render();
    }

    private PlaylistClient.Source findSource(String id) {
        for (PlaylistClient.Source source : sources) if (source.id().equals(id)) return source;
        return null;
    }

    private void resetFilter() {
        group = null;
        query = "";
        searchOpen = false;
        focusSearchResults = false;
        show = null;
        season = null;
        seriesDetails = PlaylistClient.Details.EMPTY;
        episodes = new ArrayList<>();
        returnPosition = -1;
    }

    private void open(CatalogIndex.Row item, CatalogIndex.Rows queue) {
        Catalog.Entry entry = item.entry();
        Runnable action = () -> {
            if (entry.kind() == Catalog.Kind.SERIES && !entry.seriesId().isEmpty()) {
                PlaylistClient.Source source = active;
                runTask("Loading episodes…", () -> PlaylistClient.series(source, entry), result -> {
                    resetFilter();
                    episodes = result.episodes();
                    seriesDetails = result.details();
                    show = entry;
                    render();
                });
            } else {
                preparePlayback(item, queue);
            }
        };
        if (show == null) withUnlocked(entry.group(), action);
        else action.run();
    }

    private void showMovieDetails(CatalogIndex.Row item, CatalogIndex.Rows queue) {
        Catalog.Entry entry = item.entry();
        PlaylistClient.Source provider = active;
        LinearLayout body = detailBody(entry);
        LinearLayout details = ui.column();
        body.addView(details, ui.size(-1, -2));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(Catalog.displayLabel(entry.title()))
                .setView(detailScroll(body)).setPositiveButton("Play", (ignored, which) -> open(item, queue))
                .setNegativeButton("Back", null).create();
        if (provider.xtream()) {
            details.addView(ui.text("Loading details…", 14, ui.muted, false));
            Future<?> request = detailsWork.submit(() -> {
                PlaylistClient.Details result;
                try {
                    result = PlaylistClient.movieDetails(provider, entry);
                } catch (Exception unavailable) {
                    result = PlaylistClient.Details.EMPTY;
                }
                PlaylistClient.Details finished = result;
                runOnUiThread(() -> {
                    if (!dead && dialog.isShowing()) addDetails(details, finished);
                });
            });
            dialog.setOnDismissListener(ignored -> {
                request.cancel(true);
                detailsWork.purge();
            });
        }
        dialog.show();
    }

    private void showSeriesDetails() {
        LinearLayout body = detailBody(show);
        LinearLayout details = ui.column();
        body.addView(details, ui.size(-1, -2));
        addDetails(details, seriesDetails);
        new AlertDialog.Builder(this).setTitle(Catalog.displayLabel(show.title()))
                .setView(detailScroll(body)).setPositiveButton("Close", null).show();
    }

    private LinearLayout detailBody(Catalog.Entry entry) {
        LinearLayout body = ui.column();
        ui.pad(body, 22, 12);
        if (!entry.artwork().isEmpty()) {
            ImageView image = new ImageView(this);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            body.addView(image, ui.size(-1, 148));
            artwork.bind(image, entry.artwork());
        }
        body.addView(ui.text(Catalog.displayLabel(entry.group()), 14, ui.muted, false), ui.size(-1, -2));
        ui.gap(body, 8);
        return body;
    }

    private ScrollView detailScroll(LinearLayout body) {
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        return scroll;
    }

    private void addDetails(LinearLayout container, PlaylistClient.Details details) {
        container.removeAllViews();
        if (details.equals(PlaylistClient.Details.EMPTY)) {
            container.addView(ui.text("No additional details from this provider.", 14, ui.muted, false));
            return;
        }
        for (String field : new String[]{details.genre(), details.year(), details.rating(),
                details.description(), details.cast()}) {
            if (field.isEmpty()) continue;
            TextView line = ui.text(field, 15, ui.text, false);
            ui.pad(line, 0, 4);
            container.addView(line, ui.size(-1, -2));
        }
    }

    private void preparePlayback(CatalogIndex.Row item, CatalogIndex.Rows queue) {
        clearChannelPanel();
        hideKeyboard();
        cancelRows();
        playing = item;
        playbackQueue = queue;
        previous = next = null;
        Catalog.Entry entry = item.entry();
        screenBars(true);
        playback.open(entry, active.xtream(), this::closePlayback,
                () -> changeChannel(-1), () -> changeChannel(1),
                entry.kind() == Catalog.Kind.EPISODE ? null : () -> {
                    boolean added = favorites.add(entry.id());
                    if (!added) favorites.remove(entry.id());
                    store.favorites(active.id(), favorites);
                    return added;
                }, favorites.contains(entry.id()));
        work.execute(() -> {
            try {
                CatalogIndex.Row before = queue.adjacent(item, -1);
                CatalogIndex.Row after = queue.adjacent(item, 1);
                runOnUiThread(() -> {
                    if (dead || playing != item || !playback.isOpen()) return;
                    previous = before;
                    next = after;
                    playback.setNavigation(before != null, after != null);
                });
            } catch (RuntimeException error) {
                // Navigation is optional and must not interrupt a playable stream.
            }
        });
    }

    private void changeChannel(int amount) {
        CatalogIndex.Row target = amount < 0 ? previous : next;
        if (target == null || playbackQueue == null) return;
        open(target, playbackQueue);
    }

    private void closePlayback() {
        if (cast != null && cast.isCasting()) {
            // Casting continues while browsing; the banner leads back to the controls.
            castRow = playing;
            castQueue = playbackQueue;
        }
        playback.close();
        digits.setLength(0);
        handler.removeCallbacks(tuneDigits);
        playbackQueue = null;
        playing = previous = next = null;
        render();
    }

    private void finishNumber() {
        if (digits.length() == 0 || library == null) return;
        long number = Long.parseLong(digits.toString());
        digits.setLength(0);
        CatalogIndex index = library;
        runTask("Finding channel…", () -> index.channel(number), target -> {
            if (target == null) {
                toast("Channel " + number + " is unavailable.");
                return;
            }
            if (show != null) resetFilter();
            open(target, index.rows(Catalog.Kind.LIVE, Collections.emptySet(), null, "",
                    Collections.emptySet(), Catalog.Sort.PLAYLIST));
        });
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (playback != null && playback.isOpen() && event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            playback.onTouchDown();
        }
        return super.dispatchTouchEvent(event);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int pressed = event.getKeyCode();
        if (cast != null && cast.isCasting() && cast.hasVolume()
                && (pressed == KeyEvent.KEYCODE_VOLUME_UP || pressed == KeyEvent.KEYCODE_VOLUME_DOWN)) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) cast.volume(pressed == KeyEvent.KEYCODE_VOLUME_UP);
            return true;
        }
        if (!settingsOpen && active != null && event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            int key = event.getKeyCode();
            if (tv && !(getCurrentFocus() instanceof EditText)
                    && key >= KeyEvent.KEYCODE_0 && key <= KeyEvent.KEYCODE_9) {
                if (digits.length() == 10) digits.setLength(0);
                digits.append(key - KeyEvent.KEYCODE_0);
                handler.removeCallbacks(tuneDigits);
                handler.postDelayed(tuneDigits, 900);
                return true;
            }
            if (playback.isOpen()) {
                if (key == KeyEvent.KEYCODE_CHANNEL_UP || key == KeyEvent.KEYCODE_CHANNEL_DOWN) {
                    changeChannel(key == KeyEvent.KEYCODE_CHANNEL_UP ? 1 : -1);
                    return true;
                }
            } else if (key == KeyEvent.KEYCODE_MENU && list != null) {
                currentOptions();
                return true;
            }
        }
        if (playback != null && playback.isOpen() && playback.handleNavigationKey(event)) return true;
        return super.dispatchKeyEvent(event);
    }

    @Override public void onBackPressed() {
        if (playback.isOpen()) closePlayback();
        else if (settingsOpen) closeSettings();
        else if (searchOpen) search();
        else if (show != null || group != null || !query.isEmpty()) {
            resetFilter();
            render();
        } else super.onBackPressed();
    }

    @Override protected void onStart() {
        super.onStart();
        if (playback != null) playback.resume();
        if (channelPanel != null && list != null && list.getAdapter() instanceof EntriesAdapter) {
            int position = Math.max(list.getFirstVisiblePosition(), list.getSelectedItemPosition());
            updateChannelPanel(((EntriesAdapter) list.getAdapter()).getItem(position));
        }
    }

    @Override protected void onStop() {
        super.onStop();
        pairingGeneration++;
        if (pairingDialog != null) pairingDialog.dismiss();
        if (pairingConfirmation != null) pairingConfirmation.dismiss();
        playback.suspend();
        if (channelPanel != null) channelPanel.stop();
        handler.removeCallbacks(tuneDigits);
        digits.setLength(0);
        if (!unlocked.isEmpty()) {
            boolean protectedPlayback = playback.isOpen() && (show != null && locked.contains(show.group())
                    || playing != null && locked.contains(playing.entry().group()));
            boolean protectedSeries = show != null && locked.contains(show.group());
            unlocked.clear();
            if (protectedSeries) resetFilter();
            if (protectedPlayback) closePlayback();
            else if (!playback.isOpen()) render();
        }
    }

    @Override protected void onDestroy() {
        dead = true;
        cancelRows();
        handler.removeCallbacksAndMessages(null);
        clearChannelPanel();
        artwork.close();
        detailsWork.shutdownNow();
        work.shutdownNow();
        playback.close();
        // Casting keeps going in the background; the notification can stop it.
        if (cast != null) cast.clearListener(castListener);
        super.onDestroy();
    }

    private interface Task<T> { T run() throws Exception; }
    private interface Done<T> { void apply(T result); }
    private interface ProgressTask<T> { T run(Consumer<String> progress) throws Exception; }

    private <T> void runTask(String message, Task<T> task, Done<T> done) {
        runTask(message, ignored -> task.run(), done);
    }

    private <T> void runTask(String message, ProgressTask<T> task, Done<T> done) {
        LinearLayout progress = ui.row();
        ui.pad(progress, 23, 22);
        progress.addView(new ProgressBar(this), ui.size(37, 37));
        TextView text = ui.text(message, 17, ui.text, true);
        text.setPadding(ui.dp(15), 0, 0, 0);
        progress.addView(text);
        AlertDialog dialog = new AlertDialog.Builder(this).setView(progress).setCancelable(false).show();
        work.execute(() -> {
            try {
                T result = task.run(update -> runOnUiThread(() -> {
                    if (!dead && dialog.isShowing()) text.setText(update);
                }));
                runOnUiThread(() -> {
                    if (dead || isFinishing()) return;
                    dialog.dismiss();
                    done.apply(result);
                });
            } catch (Exception error) {
                String explanation = safeError(error);
                runOnUiThread(() -> {
                    if (dead || isFinishing()) return;
                    dialog.dismiss();
                    new AlertDialog.Builder(this).setTitle("Could not load content")
                            .setMessage(explanation).setPositiveButton("OK", null).show();
                });
            }
        });
    }

    private static String safeError(Exception error) {
        if (error instanceof java.net.UnknownHostException || error instanceof java.net.SocketTimeoutException
                || error instanceof java.net.ConnectException) {
            return "Could not reach the source. Check the address and your connection.";
        }
        String message = error.getMessage();
        if (error instanceof IOException && message != null
                && (message.startsWith("The ") || message.startsWith("This ")
                || message.startsWith("Enter ") || message.startsWith("Could not "))) return message;
        return "Check the source address, account details, or playlist format and try again.";
    }

    private void screenBars(boolean hide) {
        Window window = getWindow();
        int flags = 0;
        if (hide) {
            flags = View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY;
        } else if (appearance == Appearance.LIGHT) {
            flags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (Build.VERSION.SDK_INT >= 26) flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        window.getDecorView().setSystemUiVisibility(flags);
    }

    private EditText field(String hint, int type) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setInputType(type);
        field.setHint(hint);
        field.setTextSize(16);
        field.setMinHeight(ui.dp(56));
        field.setTextColor(ui.text);
        field.setHintTextColor(ui.muted);
        return field;
    }

    private LinearLayout wrap(View child) {
        LinearLayout panel = ui.column();
        panel.setPadding(ui.dp(23), 0, ui.dp(23), ui.dp(10));
        panel.addView(child, ui.size(-1, -2));
        return panel;
    }

    private void showInput(AlertDialog dialog, EditText field) {
        dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(tv
                ? WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                : WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        field.requestFocus();
    }

    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
}
