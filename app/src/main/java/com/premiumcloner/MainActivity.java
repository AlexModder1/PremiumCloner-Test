package com.google.metaglobalxianesp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.documentfile.provider.DocumentFile;

import net.lingala.zip4j.ZipFile;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.env.BEnvironment;
import top.niunaijun.blackbox.core.system.user.BUserHandle;
import top.niunaijun.blackbox.entity.pm.InstallResult;

public class MainActivity extends Activity {

    // Dark Cyber / Gaming Pro Palette
    private static final int BG_DEEP = 0xFF070910;
    private static final int CARD_BG = 0xFF101524;
    private static final int CARD_BG_ALT = 0xFF161D31;
    private static final int BORDER_SUBTLE = 0xFF232C47;
    private static final int ACCENT_INDIGO = 0xFF635BFF;
    private static final int ACCENT_VIOLET = 0xFF8B5CF6;
    private static final int ACCENT_CYAN = 0xFF00D4FF;
    private static final int ACCENT_EMERALD = 0xFF10B981;
    private static final int ACCENT_AMBER = 0xFFF59E0B;
    private static final int ACCENT_ROSE = 0xFFF43F5E;
    private static final int TEXT_PRIMARY = 0xFFF3F6FF;
    private static final int TEXT_MUTED = 0xFF8B97B8;

    private static final int REQ_STORAGE = 9101;
    private static final int REQ_OBB_TREE = 7102;
    private static final int REQ_APK_FILE = 7103;
    private static final int REQ_LOADER_ZIP = 7104;

    private final List<ApplicationInfo> hostApps = new ArrayList<>();
    private final Set<String> clonedPackages = new HashSet<>();

    private PackageManager pm;
    private EditText search;
    private String obbPackagePending;
    private boolean pickerOpen = false;
    private boolean showSystemApps = false;
    private boolean allFilesPromptedThisSession = false;

    private LinearLayout homeGrid;
    private LinearLayout appGrid;
    private TextView tabInstalled, tabSystem;
    private TextView gmsStatusValue, storageStatusValue, loaderStatusValue;
    private TextView clonedCountBadge;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        applySystemBarsTheme();
        pm = getPackageManager();
        clonedPackages.addAll(getPreferences(MODE_PRIVATE).getStringSet("cloned_packages", new HashSet<String>()));
        makeHomeUi();
        loadHostApps();
        ensureAllFilesAccess();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pickerOpen && appGrid != null) {
            render(search == null ? "" : search.getText().toString());
        } else if (homeGrid != null) {
            refreshDashboardPills();
            renderHomeApps();
        }
    }

    private void applySystemBarsTheme() {
        try {
            Window w = getWindow();
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                w.setStatusBarColor(BG_DEEP);
                w.setNavigationBarColor(BG_DEEP);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                View decor = w.getDecorView();
                int flags = decor.getSystemUiVisibility();
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                decor.setSystemUiVisibility(flags);
            }
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // Storage permissions
    // ------------------------------------------------------------------

    private void ensureAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager() && !allFilesPromptedThisSession) {
                showDarkConfirm(
                        "Storage Permission Required",
                        "PremiumCloner needs All Files Access to import APKs, manage OBB data, and keep game resources persistent.",
                        "Grant Access",
                        "Later",
                        () -> {
                            allFilesPromptedThisSession = true;
                            launchAllFilesAccessIntent();
                        },
                        () -> {
                            allFilesPromptedThisSession = true;
                            refreshDashboardPills();
                        }
                );
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            if (checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{
                        android.Manifest.permission.READ_EXTERNAL_STORAGE,
                        android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                }, REQ_STORAGE);
            }
        }
    }

    private void launchAllFilesAccessIntent() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return;
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (Exception e2) {
                showMessage("Unable to Open Settings",
                        "Enable All files access manually from Settings -> Apps -> PremiumCloner -> Special access.");
            }
        }
    }

    private void requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            if (Environment.isExternalStorageManager()) {
                showMessage("Storage Access Active", "All files access is granted and ready.");
                return;
            }
            launchAllFilesAccessIntent();
        } else {
            ensureAllFilesAccess();
        }
    }

    // ------------------------------------------------------------------
    // Home Screen (Dark Cyber / Gaming Pro)
    // ------------------------------------------------------------------

    private void makeHomeUi() {
        pickerOpen = false;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(18), dp(16), dp(18), dp(10));
        root.setBackgroundColor(BG_DEEP);

        // Top Bar
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titleWrap = new LinearLayout(this);
        titleWrap.setOrientation(LinearLayout.HORIZONTAL);
        titleWrap.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(this);
        title.setText("PremiumCloner");
        title.setTextSize(23);
        title.setTextColor(TEXT_PRIMARY);
        title.setTypeface(null, Typeface.BOLD);
        titleWrap.addView(title);

        TextView proBadge = new TextView(this);
        proBadge.setText("PRO");
        proBadge.setTextSize(9);
        proBadge.setTypeface(null, Typeface.BOLD);
        proBadge.setTextColor(ACCENT_CYAN);
        proBadge.setPadding(dp(7), dp(3), dp(7), dp(3));
        proBadge.setBackground(borderedRound(0xFF0E2239, 0xFF1D4E78, 8));
        LinearLayout.LayoutParams proLp = new LinearLayout.LayoutParams(-2, -2);
        proLp.leftMargin = dp(8);
        titleWrap.addView(proBadge, proLp);

        top.addView(titleWrap, new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(iconButton("＋", v -> openAppPicker()));
        View gap = new View(this);
        top.addView(gap, new LinearLayout.LayoutParams(dp(8), dp(1)));
        top.addView(iconButton("⚙", v -> showSettings()));
        root.addView(top);

        // Status Dashboard Card (GMS / Storage / Loader)
        LinearLayout dash = new LinearLayout(this);
        dash.setOrientation(LinearLayout.HORIZONTAL);
        dash.setPadding(dp(10), dp(10), dp(10), dp(10));
        dash.setBackground(borderedRound(CARD_BG, BORDER_SUBTLE, 16));
        LinearLayout.LayoutParams dashLp = new LinearLayout.LayoutParams(-1, -2);
        dashLp.topMargin = dp(14);
        root.addView(dash, dashLp);

        gmsStatusValue = new TextView(this);
        storageStatusValue = new TextView(this);
        loaderStatusValue = new TextView(this);

        dash.addView(makeDashTile("GMS CORE", gmsStatusValue, v -> manageGms()), new LinearLayout.LayoutParams(0, -2, 1));
        dash.addView(verticalDivider(), new LinearLayout.LayoutParams(dp(1), dp(32)));
        dash.addView(makeDashTile("STORAGE", storageStatusValue, v -> requestAllFilesAccess()), new LinearLayout.LayoutParams(0, -2, 1));
        dash.addView(verticalDivider(), new LinearLayout.LayoutParams(dp(1), dp(32)));
        dash.addView(makeDashTile("LOADER", loaderStatusValue, v -> showLoaderManager()), new LinearLayout.LayoutParams(0, -2, 1));
        refreshDashboardPills();

        // Hero CTA Banner
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setPadding(dp(18), dp(16), dp(18), dp(16));
        hero.setBackground(gradient(new int[]{0xFF4F46E5, 0xFF7C3AED, 0xFF0284C7}, 20));
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(-1, -2);
        heroLp.topMargin = dp(14);
        root.addView(hero, heroLp);

        LinearLayout heroText = new LinearLayout(this);
        heroText.setOrientation(LinearLayout.VERTICAL);
        TextView heroTitle = new TextView(this);
        heroTitle.setText("Add App to Private Space");
        heroTitle.setTextColor(Color.WHITE);
        heroTitle.setTextSize(16);
        heroTitle.setTypeface(null, Typeface.BOLD);
        heroText.addView(heroTitle);

        TextView heroSub = new TextView(this);
        heroSub.setText("Clone installed apps or import APK with GMS & OBB support");
        heroSub.setTextColor(0xFFE0E7FF);
        heroSub.setTextSize(11);
        LinearLayout.LayoutParams heroSubLp = new LinearLayout.LayoutParams(-1, -2);
        heroSubLp.topMargin = dp(3);
        heroText.addView(heroSub, heroSubLp);
        hero.addView(heroText, new LinearLayout.LayoutParams(0, -2, 1));

        TextView heroPlus = new TextView(this);
        heroPlus.setText("＋");
        heroPlus.setTextSize(24);
        heroPlus.setTextColor(Color.WHITE);
        heroPlus.setGravity(Gravity.CENTER);
        heroPlus.setBackground(round(0x33FFFFFF, 14));
        hero.addView(heroPlus, new LinearLayout.LayoutParams(dp(42), dp(42)));
        hero.setOnClickListener(v -> openAppPicker());

        // Section header
        LinearLayout secRow = new LinearLayout(this);
        secRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams secRowLp = new LinearLayout.LayoutParams(-1, -2);
        secRowLp.topMargin = dp(18);
        secRowLp.bottomMargin = dp(10);
        root.addView(secRow, secRowLp);

        TextView subtitle = new TextView(this);
        subtitle.setText("YOUR CLONED APPS");
        subtitle.setTextColor(TEXT_MUTED);
        subtitle.setTextSize(11);
        subtitle.setLetterSpacing(0.12f);
        subtitle.setTypeface(null, Typeface.BOLD);
        secRow.addView(subtitle, new LinearLayout.LayoutParams(0, -2, 1));

        clonedCountBadge = new TextView(this);
        clonedCountBadge.setTextSize(10);
        clonedCountBadge.setTypeface(null, Typeface.BOLD);
        clonedCountBadge.setTextColor(ACCENT_CYAN);
        clonedCountBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
        clonedCountBadge.setBackground(borderedRound(CARD_BG, BORDER_SUBTLE, 10));
        secRow.addView(clonedCountBadge);

        // Scrollable grid of cloned apps
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        homeGrid = new LinearLayout(this);
        homeGrid.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(homeGrid);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        TextView foot = new TextView(this);
        foot.setText("PREMIUMCLONER  •  BLACKBOXCORE ENGINE");
        foot.setGravity(Gravity.CENTER);
        foot.setTextSize(9);
        foot.setLetterSpacing(0.08f);
        foot.setTextColor(0xFF55607E);
        root.addView(foot, new LinearLayout.LayoutParams(-1, dp(24)));

        setContentView(root);
        renderHomeApps();
    }

    private LinearLayout makeDashTile(String label, TextView valueView, View.OnClickListener onClick) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(4), dp(2), dp(4), dp(2));

        TextView lbl = new TextView(this);
        lbl.setText(label);
        lbl.setTextColor(TEXT_MUTED);
        lbl.setTextSize(9);
        lbl.setLetterSpacing(0.08f);
        lbl.setTypeface(null, Typeface.BOLD);
        tile.addView(lbl);

        valueView.setTextSize(11);
        valueView.setTypeface(null, Typeface.BOLD);
        valueView.setMaxLines(1);
        valueView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(-2, -2);
        vLp.topMargin = dp(3);
        tile.addView(valueView, vLp);

        tile.setOnClickListener(onClick);
        return tile;
    }

    private View verticalDivider() {
        View d = new View(this);
        d.setBackgroundColor(BORDER_SUBTLE);
        return d;
    }

    private void refreshDashboardPills() {
        if (gmsStatusValue != null) {
            boolean gmsReady = BlackBoxCore.get().isInstallGms(BUserHandle.USER_OWNER);
            gmsStatusValue.setText(gmsReady ? "Active ✓" : "Install");
            gmsStatusValue.setTextColor(gmsReady ? ACCENT_EMERALD : ACCENT_AMBER);
        }
        if (storageStatusValue != null) {
            boolean granted = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager();
            storageStatusValue.setText(granted ? "Granted ✓" : "Grant");
            storageStatusValue.setTextColor(granted ? ACCENT_EMERALD : ACCENT_ROSE);
        }
        if (loaderStatusValue != null) {
            File lib = new File(getFilesDir(), "loader/" + top.niunaijun.blackbox.core.RNative.libtarget);
            if (lib.exists()) {
                loaderStatusValue.setText((lib.length() / 1024) + " KB");
                loaderStatusValue.setTextColor(ACCENT_CYAN);
            } else {
                loaderStatusValue.setText("Off");
                loaderStatusValue.setTextColor(TEXT_MUTED);
            }
        }
    }

    private TextView iconButton(String glyph, View.OnClickListener listener) {
        TextView btn = new TextView(this);
        btn.setText(glyph);
        btn.setTextSize(18);
        btn.setTextColor(TEXT_PRIMARY);
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(borderedRound(CARD_BG, BORDER_SUBTLE, 12));
        btn.setOnClickListener(listener);
        btn.setLayoutParams(new LinearLayout.LayoutParams(dp(40), dp(40)));
        return btn;
    }

    private void openAppPicker() {
        pickerOpen = true;
        makePickerUi();
        loadHostApps();
    }

    private void renderHomeApps() {
        if (homeGrid == null) return;
        homeGrid.removeAllViews();
        List<String> valid = new ArrayList<>(clonedPackages);
        Collections.sort(valid, String.CASE_INSENSITIVE_ORDER);

        if (clonedCountBadge != null) {
            clonedCountBadge.setText(valid.size() + (valid.size() == 1 ? " APP" : " APPS"));
        }

        if (valid.isEmpty()) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(24), dp(42), dp(24), dp(42));
            empty.setBackground(borderedRound(CARD_BG, BORDER_SUBTLE, 20));

            TextView icon = new TextView(this);
            icon.setText("＋");
            icon.setTextSize(28);
            icon.setTextColor(ACCENT_CYAN);
            icon.setGravity(Gravity.CENTER);
            icon.setBackground(borderedRound(CARD_BG_ALT, BORDER_SUBTLE, 18));
            empty.addView(icon, new LinearLayout.LayoutParams(dp(56), dp(56)));

            TextView emptyTitle = new TextView(this);
            emptyTitle.setText("Your space is empty");
            emptyTitle.setTextColor(TEXT_PRIMARY);
            emptyTitle.setTextSize(16);
            emptyTitle.setTypeface(null, Typeface.BOLD);
            LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(-2, -2);
            etLp.topMargin = dp(14);
            empty.addView(emptyTitle, etLp);

            TextView emptyDesc = new TextView(this);
            emptyDesc.setText("Tap 'Add App to Private Space' above to clone BGMI or any app.");
            emptyDesc.setGravity(Gravity.CENTER);
            emptyDesc.setTextColor(TEXT_MUTED);
            emptyDesc.setTextSize(12);
            LinearLayout.LayoutParams edLp = new LinearLayout.LayoutParams(-2, -2);
            edLp.topMargin = dp(6);
            empty.addView(emptyDesc, edLp);

            empty.setOnClickListener(v -> openAppPicker());
            homeGrid.addView(empty);
            return;
        }

        for (int i = 0; i < valid.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.TOP);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
            rp.bottomMargin = dp(12);
            homeGrid.addView(row, rp);

            addHomeAppCard(row, valid.get(i), true);
            if (i + 1 < valid.size()) {
                addHomeAppCard(row, valid.get(i + 1), false);
            } else {
                View spacer = new View(this);
                row.addView(spacer, new LinearLayout.LayoutParams(0, dp(1), 1));
            }
        }
    }

    private void addHomeAppCard(LinearLayout row, final String pkg, boolean first) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(12), dp(12), dp(12));
        card.setBackground(borderedRound(CARD_BG, BORDER_SUBTLE, 18));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(0, -2, 1);
        if (!first) cardLp.leftMargin = dp(10);
        row.addView(card, cardLp);

        // Top row: Icon + 3-dot menu
        LinearLayout topRow = new LinearLayout(this);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        ImageView icon = new ImageView(this);
        String appLabel = pkg;
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            Drawable d = pm.getApplicationIcon(ai);
            icon.setImageDrawable(d);
            appLabel = pm.getApplicationLabel(ai).toString();
        } catch (Exception ignored) {
        }
        topRow.addView(icon, new LinearLayout.LayoutParams(dp(46), dp(46)));
        topRow.addView(new View(this), new LinearLayout.LayoutParams(0, dp(1), 1));

        TextView menuBtn = new TextView(this);
        menuBtn.setText("⋮");
        menuBtn.setTextSize(20);
        menuBtn.setTypeface(null, Typeface.BOLD);
        menuBtn.setTextColor(TEXT_MUTED);
        menuBtn.setGravity(Gravity.CENTER);
        menuBtn.setBackground(borderedRound(CARD_BG_ALT, BORDER_SUBTLE, 10));
        menuBtn.setOnClickListener(v -> showAppActionsDialog(pkg));
        topRow.addView(menuBtn, new LinearLayout.LayoutParams(dp(34), dp(34)));
        card.addView(topRow);

        // App name & package
        TextView name = new TextView(this);
        name.setText(appLabel);
        name.setTextColor(TEXT_PRIMARY);
        name.setTextSize(14);
        name.setTypeface(null, Typeface.BOLD);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(-1, -2);
        nameLp.topMargin = dp(10);
        card.addView(name, nameLp);

        TextView pkgView = new TextView(this);
        pkgView.setText(pkg);
        pkgView.setTextColor(TEXT_MUTED);
        pkgView.setTextSize(10);
        pkgView.setMaxLines(1);
        pkgView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams pkgLp = new LinearLayout.LayoutParams(-1, -2);
        pkgLp.topMargin = dp(2);
        card.addView(pkgView, pkgLp);

        // Launch button
        TextView launchBtn = new TextView(this);
        launchBtn.setText("▶  LAUNCH");
        launchBtn.setTextColor(Color.WHITE);
        launchBtn.setTextSize(11);
        launchBtn.setTypeface(null, Typeface.BOLD);
        launchBtn.setGravity(Gravity.CENTER);
        launchBtn.setBackground(gradient(new int[]{ACCENT_INDIGO, ACCENT_VIOLET}, 12));
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(-1, dp(34));
        lLp.topMargin = dp(12);
        card.addView(launchBtn, lLp);

        launchBtn.setOnClickListener(v -> launchVirtual(pkg));
        card.setOnClickListener(v -> launchVirtual(pkg));
        card.setOnLongClickListener(v -> {
            showAppActionsDialog(pkg);
            return true;
        });
    }

    private void showAppActionsDialog(final String pkg) {
        String appLabel = pkg;
        Drawable appIcon = null;
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            appLabel = pm.getApplicationLabel(ai).toString();
            appIcon = pm.getApplicationIcon(ai);
        } catch (Exception ignored) {
        }

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(18), dp(18), dp(18), dp(14));
        sheet.setBackground(borderedRound(CARD_BG, BORDER_SUBTLE, 20));

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView iconView = new ImageView(this);
        if (appIcon != null) iconView.setImageDrawable(appIcon);
        header.addView(iconView, new LinearLayout.LayoutParams(dp(44), dp(44)));

        LinearLayout hText = new LinearLayout(this);
        hText.setOrientation(LinearLayout.VERTICAL);
        hText.setPadding(dp(12), 0, 0, 0);
        TextView hTitle = new TextView(this);
        hTitle.setText(appLabel);
        hTitle.setTextColor(TEXT_PRIMARY);
        hTitle.setTextSize(16);
        hTitle.setTypeface(null, Typeface.BOLD);
        hText.addView(hTitle);

        TextView hPkg = new TextView(this);
        hPkg.setText(pkg);
        hPkg.setTextColor(TEXT_MUTED);
        hPkg.setTextSize(11);
        hText.addView(hPkg);
        header.addView(hText, new LinearLayout.LayoutParams(0, -2, 1));
        sheet.addView(header);

        View div = new View(this);
        div.setBackgroundColor(BORDER_SUBTLE);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(-1, dp(1));
        divLp.topMargin = dp(14);
        divLp.bottomMargin = dp(8);
        sheet.addView(div, divLp);

        final AlertDialog dialog = new AlertDialog.Builder(this).setView(sheet).create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }

        sheet.addView(actionSheetRow("▶", "Launch App", "Open inside virtual workspace", ACCENT_CYAN, v -> {
            dialog.dismiss();
            launchVirtual(pkg);
        }));
        sheet.addView(actionSheetRow("⏹", "Force Stop", "Kill running virtual process", ACCENT_AMBER, v -> {
            dialog.dismiss();
            try {
                BlackBoxCore.get().stopPackage(pkg, BUserHandle.USER_OWNER);
                Toast.makeText(this, "Stopped " + pkg, Toast.LENGTH_SHORT).show();
            } catch (Throwable t) {
                showMessage("Force Stop Failed", safeMessage(t));
            }
        }));
        sheet.addView(actionSheetRow("🔄", "Reset Guest Account", "Wipe guest login, device_id.xml, android_id & tracking cache", ACCENT_CYAN, v -> {
            dialog.dismiss();
            showDarkConfirm(
                    "Reset Guest Account?",
                    "Force-stop " + pkg + ", wipe shared_prefs/databases/login-identifier, rotate device_id.xml & android_id, and block tracking cache?",
                    "Reset Guest",
                    "Cancel",
                    () -> resetGuestAccount(pkg),
                    null
            );
        }));
        sheet.addView(actionSheetRow("🧹", "Clear Virtual Data", "Reset app login/cache in BlackBox", ACCENT_AMBER, v -> {
            dialog.dismiss();
            showDarkConfirm(
                    "Clear App Data?",
                    "Clear internal virtual data for " + pkg + "? (External OBB/SdCard files stay intact.)",
                    "Clear Data",
                    "Cancel",
                    () -> {
                        try {
                            BlackBoxCore.get().clearPackage(pkg, BUserHandle.USER_OWNER);
                            Toast.makeText(this, "Cleared data for " + pkg, Toast.LENGTH_SHORT).show();
                        } catch (Throwable t) {
                            showMessage("Clear Data Failed", safeMessage(t));
                        }
                    },
                    null
            );
        }));
        sheet.addView(actionSheetRow("📦", "OBB Manager", "Check or import .obb files for this app", ACCENT_INDIGO, v -> {
            dialog.dismiss();
            showObbManagerForApp(pkg);
        }));
        sheet.addView(actionSheetRow("ℹ", "App Info & Sandbox Paths", "Inspect install state & storage paths", TEXT_PRIMARY, v -> {
            dialog.dismiss();
            showAppInfoDialog(pkg);
        }));
        sheet.addView(actionSheetRow("🗑", "Uninstall from Space", "Remove app from PremiumCloner", ACCENT_ROSE, v -> {
            dialog.dismiss();
            showDarkConfirm(
                    "Uninstall " + pkg + "?",
                    "Remove this app from BlackBoxCore virtual space and homepage?",
                    "Uninstall",
                    "Cancel",
                    () -> {
                        try {
                            BlackBoxCore.get().stopPackage(pkg, BUserHandle.USER_OWNER);
                            BlackBoxCore.get().uninstallPackageAsUser(pkg, BUserHandle.USER_OWNER);
                        } catch (Throwable ignored) {
                        }
                        clonedPackages.remove(pkg);
                        saveClonedPackages();
                        renderHomeApps();
                        Toast.makeText(this, "Uninstalled " + pkg, Toast.LENGTH_SHORT).show();
                    },
                    null
            );
        }));

        dialog.show();
    }

    private void resetGuestAccount(final String pkg) {
        new Thread(() -> {
            try {
                try {
                    BlackBoxCore.get().stopPackage(pkg, BUserHandle.USER_OWNER);
                } catch (Throwable ignored) {
                }

                File dataDir = BEnvironment.getDataDir(pkg, BUserHandle.USER_OWNER);
                if (dataDir != null) {
                    if (!dataDir.exists()) dataDir.mkdirs();

                    // 1. Clean & recreate shared_prefs with fresh device_id.xml
                    File sharedPrefs = new File(dataDir, "shared_prefs");
                    deleteRecursive(sharedPrefs);
                    sharedPrefs.mkdirs();

                    String freshUuid = UUID.randomUUID().toString();
                    String xml = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n"
                            + "<map>\n"
                            + "    <string name=\"random\"></string>\n"
                            + "    <string name=\"install\"></string>\n"
                            + "    <string name=\"uuid\">" + freshUuid + "</string>\n"
                            + "</map>\n";
                    File guestXml = new File(sharedPrefs, "device_id.xml");
                    try (FileOutputStream fos = new FileOutputStream(guestXml, false)) {
                        fos.write(xml.getBytes("UTF-8"));
                    }

                    // 2. Clear databases
                    deleteRecursive(new File(dataDir, "databases"));

                    // 3. Rotate virtual android_id
                    String newAndroidId = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
                    File aidFile = new File(dataDir, ".virtual_android_id");
                    try (FileOutputStream fos = new FileOutputStream(aidFile, false)) {
                        fos.write(newAndroidId.getBytes("UTF-8"));
                    }
                }

                // 4. Clean virtual SdCard/Android/data/<pkg>/files & block tracking folders
                File extDataDir = BEnvironment.getExternalDataDir(pkg);
                if (extDataDir != null) {
                    File extFiles = new File(extDataDir, "files");
                    if (!extFiles.exists()) extFiles.mkdirs();

                    deleteRecursive(new File(extFiles, "login-identifier.txt"));
                    replaceWithBlockingFile(new File(extFiles, "UE4Game/ShadowTrackerExtra/ShadowTrackerExtra/Intermediate"));
                    replaceWithBlockingFile(new File(extFiles, "TGPA"));
                    replaceWithBlockingFile(new File(extFiles, "ProgramBinaryCache"));
                }

                // Also clean real /sdcard/Android/data/<pkg>/files/login-identifier.txt if accessible
                File realLoginId = new File(Environment.getExternalStorageDirectory(),
                        "Android/data/" + pkg + "/files/login-identifier.txt");
                if (realLoginId.exists()) {
                    realLoginId.delete();
                }

                runOnUiThread(() -> showMessage("Guest Reset Complete",
                        "Guest account data wiped & new Device ID + Android ID generated for " + pkg + ".\n\nLaunch the game for a fresh guest login."));
            } catch (Throwable t) {
                runOnUiThread(() -> showMessage("Guest Reset Failed", safeMessage(t)));
            }
        }).start();
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteRecursive(c);
                }
            }
        }
        f.delete();
    }

    private static void replaceWithBlockingFile(File target) {
        if (target == null) return;
        deleteRecursive(target);
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try {
            target.createNewFile();
        } catch (IOException ignored) {
        }
    }

    private LinearLayout actionSheetRow(String icon, String title, String subtitle, int accentColor, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(11), dp(12), dp(11));
        row.setBackground(borderedRound(CARD_BG_ALT, BORDER_SUBTLE, 14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(8);
        row.setLayoutParams(lp);

        TextView ic = new TextView(this);
        ic.setText(icon);
        ic.setTextSize(16);
        ic.setTextColor(accentColor);
        ic.setGravity(Gravity.CENTER);
        row.addView(ic, new LinearLayout.LayoutParams(dp(30), dp(30)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(10), 0, 0, 0);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(accentColor == ACCENT_ROSE ? ACCENT_ROSE : TEXT_PRIMARY);
        t.setTextSize(14);
        t.setTypeface(null, Typeface.BOLD);
        texts.addView(t);

        TextView sub = new TextView(this);
        sub.setText(subtitle);
        sub.setTextColor(TEXT_MUTED);
        sub.setTextSize(11);
        texts.addView(sub);

        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        row.setOnClickListener(onClick);
        return row;
    }

    private void showObbManagerForApp(final String pkg) {
        File sandboxObb = BEnvironment.getExternalObbDir(pkg);
        File[] files = sandboxObb.listFiles();
        StringBuilder sb = new StringBuilder();
        sb.append("OBB Folder:\n").append(sandboxObb.getAbsolutePath()).append("\n\n");
        if (files == null || files.length == 0) {
            sb.append("Status: No OBB files found.");
        } else {
            sb.append("Files (").append(files.length).append("):\n");
            for (File f : files) {
                long mb = f.length() / (1024L * 1024L);
                sb.append("• ").append(f.getName()).append(" (").append(mb).append(" MB)\n");
            }
        }
        showDarkConfirm(
                "OBB Manager",
                sb.toString().trim(),
                "Import OBB Folder",
                "Close",
                () -> chooseObbSource(pkg),
                null
        );
    }

    private void showAppInfoDialog(String pkg) {
        boolean installed = false;
        try {
            installed = BlackBoxCore.get().isInstalled(pkg, BUserHandle.USER_OWNER);
        } catch (Throwable ignored) {
        }
        File dataDir = BEnvironment.getExternalDataDir(pkg);
        File obbDir = BEnvironment.getExternalObbDir(pkg);
        String msg = "Package: " + pkg
                + "\nVirtual Status: " + (installed ? "Installed" : "Not Installed")
                + "\n\nExternal Data Path:\n" + dataDir.getAbsolutePath()
                + "\n\nExternal OBB Path:\n" + obbDir.getAbsolutePath();
        showMessage("App Info", msg);
    }

    private void saveClonedPackages() {
        getPreferences(MODE_PRIVATE).edit().putStringSet("cloned_packages", new HashSet<>(clonedPackages)).apply();
    }

    @Override
    public void onBackPressed() {
        if (pickerOpen) {
            makeHomeUi();
        } else {
            super.onBackPressed();
        }
    }

    // ------------------------------------------------------------------
    // Picker Screen (Dark Cyber / Gaming Pro)
    // ------------------------------------------------------------------

    private void makePickerUi() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(18), dp(14), dp(18), dp(8));
        page.setBackgroundColor(BG_DEEP);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);

        top.addView(iconButton("‹", v -> makeHomeUi()));

        TextView title = new TextView(this);
        title.setText("Add to Space");
        title.setTextSize(21);
        title.setTextColor(TEXT_PRIMARY);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(dp(12), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

        top.addView(iconButton("↻", v -> loadHostApps()));
        View gap = new View(this);
        top.addView(gap, new LinearLayout.LayoutParams(dp(8), dp(1)));
        top.addView(iconButton("⚙", v -> showSettings()));
        page.addView(top);

        search = new EditText(this);
        search.setSingleLine(true);
        search.setHint("Search apps or package name...");
        search.setTextSize(14);
        search.setTextColor(TEXT_PRIMARY);
        search.setHintTextColor(TEXT_MUTED);
        search.setPadding(dp(16), 0, dp(16), 0);
        search.setBackground(borderedRound(CARD_BG, BORDER_SUBTLE, 14));
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(-1, dp(48));
        searchLp.topMargin = dp(14);
        page.addView(search, searchLp);
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { render(s.toString()); }
            public void afterTextChanged(Editable s) {}
        });

        LinearLayout tabs = new LinearLayout(this);
        tabs.setGravity(Gravity.CENTER_VERTICAL);
        tabs.setPadding(dp(4), dp(4), dp(4), dp(4));
        tabs.setBackground(borderedRound(CARD_BG, BORDER_SUBTLE, 14));
        tabInstalled = tab("INSTALLED APPS", !showSystemApps);
        tabSystem = tab("SYSTEM APPS", showSystemApps);
        tabs.addView(tabInstalled, new LinearLayout.LayoutParams(0, dp(38), 1));
        tabs.addView(tabSystem, new LinearLayout.LayoutParams(0, dp(38), 1));
        LinearLayout.LayoutParams tabsLp = new LinearLayout.LayoutParams(-1, -2);
        tabsLp.topMargin = dp(10);
        page.addView(tabs, tabsLp);

        LinearLayout importRow = new LinearLayout(this);
        importRow.setGravity(Gravity.CENTER_VERTICAL);
        importRow.setPadding(dp(14), dp(12), dp(14), dp(12));
        importRow.setBackground(borderedRound(CARD_BG_ALT, BORDER_SUBTLE, 14));
        LinearLayout.LayoutParams importLp = new LinearLayout.LayoutParams(-1, -2);
        importLp.topMargin = dp(10);
        page.addView(importRow, importLp);

        TextView folder = new TextView(this);
        folder.setText("📦");
        folder.setTextSize(18);
        importRow.addView(folder);

        TextView importText = new TextView(this);
        importText.setText("Import APK from Storage");
        importText.setTextColor(TEXT_PRIMARY);
        importText.setTextSize(14);
        importText.setTypeface(null, Typeface.BOLD);
        importText.setPadding(dp(10), 0, 0, 0);
        importRow.addView(importText, new LinearLayout.LayoutParams(0, -2, 1));

        TextView arrow = new TextView(this);
        arrow.setText("›");
        arrow.setTextColor(ACCENT_CYAN);
        arrow.setTextSize(22);
        importRow.addView(arrow);
        importRow.setOnClickListener(v -> importApkFile());

        TextView section = new TextView(this);
        section.setText("SELECT APP TO CLONE");
        section.setTextColor(TEXT_MUTED);
        section.setTextSize(10);
        section.setLetterSpacing(0.12f);
        section.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams secLp = new LinearLayout.LayoutParams(-1, -2);
        secLp.topMargin = dp(14);
        secLp.bottomMargin = dp(8);
        page.addView(section, secLp);

        ScrollView scroller = new ScrollView(this);
        scroller.setFillViewport(true);
        appGrid = new LinearLayout(this);
        appGrid.setOrientation(LinearLayout.VERTICAL);
        scroller.addView(appGrid);
        page.addView(scroller, new LinearLayout.LayoutParams(-1, 0, 1));

        setContentView(page);
    }

    private TextView tab(String label, boolean active) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(11);
        t.setTypeface(null, Typeface.BOLD);
        t.setTextColor(active ? Color.WHITE : TEXT_MUTED);
        t.setBackground(active ? gradient(new int[]{ACCENT_INDIGO, ACCENT_VIOLET}, 10) : round(Color.TRANSPARENT, 10));
        t.setOnClickListener(v -> {
            showSystemApps = label.equals("SYSTEM APPS");
            tabInstalled.setTextColor(showSystemApps ? TEXT_MUTED : Color.WHITE);
            tabSystem.setTextColor(showSystemApps ? Color.WHITE : TEXT_MUTED);
            tabInstalled.setBackground(showSystemApps ? round(Color.TRANSPARENT, 10) : gradient(new int[]{ACCENT_INDIGO, ACCENT_VIOLET}, 10));
            tabSystem.setBackground(showSystemApps ? gradient(new int[]{ACCENT_INDIGO, ACCENT_VIOLET}, 10) : round(Color.TRANSPARENT, 10));
            render(search == null ? "" : search.getText().toString());
        });
        return t;
    }

    private void loadHostApps() {
        hostApps.clear();
        for (ApplicationInfo info : pm.getInstalledApplications(PackageManager.GET_META_DATA)) {
            if (pm.getLaunchIntentForPackage(info.packageName) != null && !getPackageName().equals(info.packageName)) {
                hostApps.add(info);
            }
        }
        Collections.sort(hostApps, new Comparator<ApplicationInfo>() {
            @Override
            public int compare(ApplicationInfo a, ApplicationInfo b) {
                return pm.getApplicationLabel(a).toString().compareToIgnoreCase(pm.getApplicationLabel(b).toString());
            }
        });
        render(search == null ? "" : search.getText().toString());
    }

    private void render(String query) {
        if (!pickerOpen || appGrid == null) return;
        appGrid.removeAllViews();
        String q = query == null ? "" : query.trim().toLowerCase();
        List<ApplicationInfo> filtered = new ArrayList<>();
        for (ApplicationInfo info : hostApps) {
            boolean system = (info.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            if (system != showSystemApps) continue;
            String name = pm.getApplicationLabel(info).toString();
            if (name.toLowerCase().contains(q) || info.packageName.toLowerCase().contains(q)) {
                filtered.add(info);
            }
        }
        if (filtered.isEmpty()) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(20), dp(36), dp(20), dp(36));
            empty.setBackground(borderedRound(CARD_BG, BORDER_SUBTLE, 18));

            TextView title = new TextView(this);
            title.setText(q.isEmpty() ? "No apps in this tab" : "No matching apps");
            title.setTextSize(16);
            title.setTextColor(TEXT_PRIMARY);
            title.setTypeface(null, Typeface.BOLD);
            empty.addView(title);

            TextView msg = new TextView(this);
            msg.setText("Try another search or switch Installed / System tabs.");
            msg.setTextSize(12);
            msg.setTextColor(TEXT_MUTED);
            LinearLayout.LayoutParams msgLp = new LinearLayout.LayoutParams(-2, -2);
            msgLp.topMargin = dp(6);
            empty.addView(msg, msgLp);

            appGrid.addView(empty);
            return;
        }
        for (int i = 0; i < filtered.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.TOP);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            rowLp.bottomMargin = dp(10);
            appGrid.addView(row, rowLp);
            addAppTile(row, filtered.get(i), true);
            if (i + 1 < filtered.size()) addAppTile(row, filtered.get(i + 1), false);
            else {
                View spacer = new View(this);
                row.addView(spacer, new LinearLayout.LayoutParams(0, dp(1), 1));
            }
        }
    }

    private void addAppTile(LinearLayout row, final ApplicationInfo info, boolean first) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER_HORIZONTAL);
        tile.setPadding(dp(12), dp(14), dp(12), dp(12));
        tile.setBackground(borderedRound(CARD_BG, BORDER_SUBTLE, 18));
        LinearLayout.LayoutParams tileLp = new LinearLayout.LayoutParams(0, dp(164), 1);
        if (!first) tileLp.leftMargin = dp(10);
        row.addView(tile, tileLp);

        ImageView icon = new ImageView(this);
        try {
            icon.setImageDrawable(pm.getApplicationIcon(info));
        } catch (Exception ignored) {
        }
        tile.addView(icon, new LinearLayout.LayoutParams(dp(50), dp(50)));

        TextView name = new TextView(this);
        name.setText(pm.getApplicationLabel(info).toString());
        name.setTextColor(TEXT_PRIMARY);
        name.setTextSize(13);
        name.setTypeface(null, Typeface.BOLD);
        name.setGravity(Gravity.CENTER);
        name.setMaxLines(1);
        name.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(-1, -2);
        nameLp.topMargin = dp(8);
        tile.addView(name, nameLp);

        TextView pkgView = new TextView(this);
        pkgView.setText(info.packageName);
        pkgView.setTextColor(TEXT_MUTED);
        pkgView.setTextSize(9);
        pkgView.setGravity(Gravity.CENTER);
        pkgView.setMaxLines(1);
        pkgView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams packageLp = new LinearLayout.LayoutParams(-1, -2);
        packageLp.topMargin = dp(2);
        tile.addView(pkgView, packageLp);

        boolean alreadyCloned = clonedPackages.contains(info.packageName);
        TextView clone = new TextView(this);
        clone.setText(alreadyCloned ? "✓  CLONED" : "＋  CLONE");
        clone.setTextColor(alreadyCloned ? ACCENT_EMERALD : Color.WHITE);
        clone.setTextSize(11);
        clone.setTypeface(null, Typeface.BOLD);
        clone.setGravity(Gravity.CENTER);
        clone.setBackground(alreadyCloned
                ? borderedRound(0xFF0E2921, 0xFF1B4D3E, 11)
                : gradient(new int[]{ACCENT_INDIGO, ACCENT_VIOLET}, 11));
        LinearLayout.LayoutParams cloneLp = new LinearLayout.LayoutParams(-1, dp(32));
        cloneLp.topMargin = dp(10);
        tile.addView(clone, cloneLp);

        clone.setOnClickListener(v -> cloneApp(info));
        tile.setOnClickListener(v -> cloneApp(info));
        tile.setOnLongClickListener(v -> {
            launchVirtual(info.packageName);
            return true;
        });
    }

    // ------------------------------------------------------------------
    // Settings & Loader Manager (Dark Cyber Sheets)
    // ------------------------------------------------------------------

    private void showSettings() {
        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(18), dp(18), dp(18), dp(14));
        sheet.setBackground(borderedRound(CARD_BG, BORDER_SUBTLE, 20));

        TextView title = new TextView(this);
        title.setText("PremiumCloner Settings");
        title.setTextColor(TEXT_PRIMARY);
        title.setTextSize(18);
        title.setTypeface(null, Typeface.BOLD);
        sheet.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Engine, GMS, Loader & Storage Controls");
        sub.setTextColor(TEXT_MUTED);
        sub.setTextSize(11);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
        subLp.topMargin = dp(3);
        subLp.bottomMargin = dp(8);
        sheet.addView(sub, subLp);

        final AlertDialog dialog = new AlertDialog.Builder(this).setView(sheet).create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }

        boolean storageOk = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager();
        boolean gmsOk = BlackBoxCore.get().isInstallGms(BUserHandle.USER_OWNER);

        sheet.addView(actionSheetRow("🛡", "All Files Access",
                storageOk ? "Granted ✓" : "Tap to enable special storage permission",
                storageOk ? ACCENT_EMERALD : ACCENT_ROSE, v -> {
                    dialog.dismiss();
                    requestAllFilesAccess();
                }));

        sheet.addView(actionSheetRow("⚡", "Google Services (GMS)",
                gmsOk ? "Installed ✓ (Tap to Reinstall / Remove)" : "Not Installed (Tap to Install for Google Login)",
                gmsOk ? ACCENT_EMERALD : ACCENT_AMBER, v -> {
                    dialog.dismiss();
                    manageGms();
                }));

        sheet.addView(actionSheetRow("🧩", "Loader Manager",
                loaderStatusText(),
                ACCENT_CYAN, v -> {
                    dialog.dismiss();
                    showLoaderManager();
                }));

        sheet.addView(actionSheetRow("↻", "Refresh Installed Apps",
                "Rescan host device packages",
                ACCENT_INDIGO, v -> {
                    dialog.dismiss();
                    loadHostApps();
                    Toast.makeText(this, "Apps refreshed", Toast.LENGTH_SHORT).show();
                }));

        sheet.addView(actionSheetRow("ℹ", "About PremiumCloner",
                "BlackBoxCore Virtual Engine • Persistent /SdCard Data",
                TEXT_PRIMARY, v -> {
                    dialog.dismiss();
                    showMessage("About PremiumCloner",
                            "PremiumCloner PRO\nPowered by BlackBoxCore Engine\n\n"
                                    + "External Sandbox Data:\n" + BEnvironment.getExternalStorageDirectory().getAbsolutePath());
                }));

        dialog.show();
    }

    private void showLoaderManager() {
        File loaderDir = new File(getFilesDir(), "loader");
        File targetLib = new File(loaderDir, top.niunaijun.blackbox.core.RNative.libtarget);

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(18), dp(18), dp(18), dp(14));
        sheet.setBackground(borderedRound(CARD_BG, BORDER_SUBTLE, 20));

        TextView title = new TextView(this);
        title.setText("Loader Manager");
        title.setTextColor(TEXT_PRIMARY);
        title.setTextSize(18);
        title.setTypeface(null, Typeface.BOLD);
        sheet.addView(title);

        TextView info = new TextView(this);
        info.setText(loaderStatusText() + "\nTarget: " + top.niunaijun.blackbox.core.RNative.libtarget
                + "\nPath: " + loaderDir.getAbsolutePath());
        info.setTextColor(TEXT_MUTED);
        info.setTextSize(11);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(-1, -2);
        infoLp.topMargin = dp(6);
        infoLp.bottomMargin = dp(8);
        sheet.addView(info, infoLp);

        final AlertDialog dialog = new AlertDialog.Builder(this).setView(sheet).create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }

        sheet.addView(actionSheetRow("📥", "Import Loader ZIP",
                "Extract .so files into loader directory",
                ACCENT_CYAN, v -> {
                    dialog.dismiss();
                    openLoaderZipPicker();
                }));

        if (targetLib.exists() || loaderDir.exists()) {
            sheet.addView(actionSheetRow("🗑", "Clear Loader Files (A/B Test)",
                    "Remove all files from loader folder",
                    ACCENT_ROSE, v -> {
                        dialog.dismiss();
                        confirmClearLoader();
                    }));
        }

        dialog.show();
    }

    private void manageGms() {
        boolean installed = BlackBoxCore.get().isInstallGms(BUserHandle.USER_OWNER);
        if (installed) {
            showDarkConfirm(
                    "Google Services (GMS)",
                    "Google Play Services is installed in the virtual space. Reinstall or uninstall?",
                    "Reinstall",
                    "Uninstall",
                    this::installGmsAsync,
                    () -> {
                        BlackBoxCore.get().uninstallGms(BUserHandle.USER_OWNER);
                        makeHomeUi();
                        showMessage("GMS Uninstalled", "Google Services removed from virtual space.");
                    }
            );
            return;
        }
        if (!BlackBoxCore.get().isSupportGms()) {
            showMessage("GMS Not Found", "Google Play Services (com.google.android.gms) is not installed on this device.");
            return;
        }
        installGmsAsync();
    }

    private void installGmsAsync() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(20), dp(20), dp(20));
        box.setBackground(borderedRound(CARD_BG, BORDER_SUBTLE, 18));
        TextView t = new TextView(this);
        t.setText("Installing Google Services");
        t.setTextColor(TEXT_PRIMARY);
        t.setTextSize(16);
        t.setTypeface(null, Typeface.BOLD);
        box.addView(t);
        TextView m = new TextView(this);
        m.setText("Setting up GMS / Play Games inside virtual space, please wait...");
        m.setTextColor(TEXT_MUTED);
        m.setTextSize(12);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-1, -2);
        mLp.topMargin = dp(8);
        box.addView(m, mLp);

        AlertDialog progress = new AlertDialog.Builder(this).setView(box).setCancelable(false).create();
        if (progress.getWindow() != null) {
            progress.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }
        progress.show();

        new Thread(() -> {
            InstallResult result = null;
            Throwable error = null;
            try {
                result = BlackBoxCore.get().installGms(BUserHandle.USER_OWNER);
            } catch (Throwable t1) {
                error = t1;
            }
            final InstallResult finalResult = result;
            final Throwable finalError = error;
            runOnUiThread(() -> {
                if (!isFinishing()) progress.dismiss();
                if (finalError != null) {
                    showMessage("GMS Install Failed", safeMessage(finalError));
                } else if (finalResult != null && finalResult.success) {
                    makeHomeUi();
                    showMessage("GMS Installed", "Google Play Services is now installed in the virtual space.");
                } else {
                    String msg = finalResult != null && finalResult.msg != null ? finalResult.msg : "Unknown error installing GMS.";
                    showMessage("GMS Install Failed", msg);
                }
            });
        }, "gms-install").start();
    }

    private String loaderStatusText() {
        File lib = new File(getFilesDir(), "loader/" + top.niunaijun.blackbox.core.RNative.libtarget);
        if (!lib.exists()) {
            return "Not present (off)";
        }
        return top.niunaijun.blackbox.core.RNative.libtarget + " (" + (lib.length() / 1024) + " KB)";
    }

    private void confirmClearLoader() {
        showDarkConfirm(
                "Clear Loader Files?",
                "This deletes everything inside:\n" + new File(getFilesDir(), "loader").getAbsolutePath()
                        + "\n\nForce-stop PremiumCloner afterwards, then launch the game again.",
                "Clear",
                "Cancel",
                () -> {
                    try {
                        deleteRecursively(new File(getFilesDir(), "loader"));
                        refreshDashboardPills();
                        showMessage("Loader Cleared", "Loader folder is now empty.\nForce-stop PremiumCloner and launch the game again.");
                    } catch (Exception e) {
                        showMessage("Could Not Clear Loader", safeMessage(e));
                    }
                },
                null
        );
    }

    private void openLoaderZipPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(intent, REQ_LOADER_ZIP);
    }

    private void importLoaderZip(Uri selectedUri) {
        new Thread(() -> {
            File loaderDir = new File(getFilesDir(), "loader");
            File stagedZip = new File(getCacheDir(), "loader_import.zip");
            try {
                deleteRecursively(loaderDir);
                if (!loaderDir.exists() && !loaderDir.mkdirs()) {
                    throw new IOException("Unable to create: " + loaderDir.getAbsolutePath());
                }

                try (InputStream in = getContentResolver().openInputStream(selectedUri);
                     FileOutputStream out = new FileOutputStream(stagedZip, false)) {
                    if (in == null) throw new IOException("Could not open selected ZIP file.");
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
                    out.flush();
                }

                if (stagedZip.length() < 22) throw new IOException("Selected file is not a valid ZIP archive.");
                new ZipFile(stagedZip).extractAll(loaderDir.getAbsolutePath());
                stagedZip.delete();

                runOnUiThread(() -> {
                    refreshDashboardPills();
                    showMessage("Loader Files Imported",
                            "ZIP extracted into:\n" + loaderDir.getAbsolutePath()
                                    + "\n\nFor VNative to load " + top.niunaijun.blackbox.core.RNative.libtarget
                                    + ", that file must be directly inside loader.");
                });
            } catch (Exception e) {
                stagedZip.delete();
                runOnUiThread(() -> showMessage("Loader Import Failed",
                        e.getMessage() == null ? e.toString() : e.getMessage()));
            }
        }).start();
    }

    private void deleteRecursively(File item) throws IOException {
        if (item == null || !item.exists()) return;
        if (item.isDirectory()) {
            File[] children = item.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursively(child);
            }
        }
        if (!item.delete() && item.exists()) {
            throw new IOException("Could not delete: " + item.getAbsolutePath());
        }
    }

    private void importApkFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivityForResult(intent, REQ_APK_FILE);
    }

    private void importApkFromUri(Uri apkUri) {
        new Thread(() -> {
            InstallResult res = null;
            Throwable err = null;
            try {
                res = BlackBoxCore.get().installPackageAsUser(apkUri, BUserHandle.USER_OWNER);
            } catch (Throwable t) {
                err = t;
            }
            final InstallResult finalRes = res;
            final Throwable finalErr = err;
            runOnUiThread(() -> {
                if (finalErr != null) {
                    showMessage("APK Import Failed", safeMessage(finalErr));
                } else if (finalRes != null && finalRes.success) {
                    if (!TextUtils.isEmpty(finalRes.packageName)) {
                        clonedPackages.add(finalRes.packageName);
                        saveClonedPackages();
                    }
                    makeHomeUi();
                    showMessage("APK Imported", "Installed into virtual space: " + finalRes.packageName);
                } else {
                    showMessage("APK Import Failed", finalRes != null && finalRes.msg != null ? finalRes.msg : "Unknown error.");
                }
            });
        }, "apk-import").start();
    }

    private void cloneApp(final ApplicationInfo info) {
        String label = pm.getApplicationLabel(info).toString();
        showDarkConfirm(
                "Clone " + label + "?",
                "Import " + info.packageName + " into your BlackBoxCore virtual space?",
                "Clone Now",
                "Cancel",
                () -> {
                    try {
                        InstallResult result = BlackBoxCore.get().installPackageAsUser(info.packageName, BUserHandle.USER_OWNER);
                        if (result != null && result.success) {
                            clonedPackages.add(info.packageName);
                            saveClonedPackages();
                            showDarkConfirm(
                                    "Cloned Successfully",
                                    label + " is ready in your private space.",
                                    "Launch",
                                    "Done",
                                    () -> {
                                        makeHomeUi();
                                        launchVirtual(info.packageName);
                                    },
                                    this::makeHomeUi
                            );
                        } else {
                            String msg = result == null ? "Engine returned no result." : result.msg;
                            showMessage("Clone Not Completed", msg == null ? "BlackBoxCore did not complete the import." : msg);
                        }
                    } catch (Throwable t) {
                        showMessage("Clone Failed", safeMessage(t));
                    }
                },
                null
        );
    }

    private void launchVirtual(String packageName) {
        try {
            boolean ok = BlackBoxCore.get().launchApk(packageName, BUserHandle.USER_OWNER);
            if (!ok) {
                showMessage("Unable to Launch", "The app may not be imported into the virtual space yet.");
            }
        } catch (Throwable t) {
            showMessage("Launch Failed", safeMessage(t));
        }
    }

    private void chooseObbSource(String packageName) {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            showMessage("Permission Required", "Enable All files access first, then choose the folder containing this app's OBB files.");
            requestAllFilesAccess();
            return;
        }
        obbPackagePending = packageName;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQ_OBB_TREE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LOADER_ZIP && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importLoaderZip(data.getData());
            return;
        }
        if (requestCode == REQ_APK_FILE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importApkFromUri(data.getData());
            return;
        }
        if (requestCode != REQ_OBB_TREE || resultCode != RESULT_OK || data == null || data.getData() == null || obbPackagePending == null) {
            return;
        }
        Uri treeUri = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            File target = BEnvironment.getExternalObbDir(obbPackagePending);
            if (!target.exists() && !target.mkdirs()) throw new Exception("Could not create OBB destination: " + target);
            DocumentFile source = DocumentFile.fromTreeUri(this, treeUri);
            if (source == null) throw new Exception("Selected folder could not be opened.");
            int copied = copyDocumentTree(source, target);
            showMessage("OBB Copy Finished", copied + " file(s) copied to " + target.getAbsolutePath());
        } catch (Throwable t) {
            showMessage("OBB Copy Failed", safeMessage(t));
        } finally {
            obbPackagePending = null;
        }
    }

    private int copyDocumentTree(DocumentFile source, File target) throws Exception {
        int copied = 0;
        if (source.isDirectory()) {
            if (!target.exists() && !target.mkdirs()) throw new Exception("Cannot create " + target);
            DocumentFile[] children = source.listFiles();
            for (DocumentFile child : children) {
                copied += copyDocumentTree(child, new File(target, child.getName() == null ? "obb-file" : child.getName()));
            }
        } else if (source.isFile()) {
            try (InputStream in = getContentResolver().openInputStream(source.getUri());
                 FileOutputStream out = new FileOutputStream(target)) {
                if (in == null) throw new Exception("Could not read selected file.");
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            }
            copied++;
        }
        return copied;
    }

    // ------------------------------------------------------------------
    // Dark Cyber Dialogs & Drawable Helpers
    // ------------------------------------------------------------------

    private void showMessage(String title, String message) {
        showDarkConfirm(title, message, "OK", null, null, null);
    }

    private void showDarkConfirm(String title, String message, String positiveLabel, String negativeLabel,
                                 Runnable onPositive, Runnable onNegative) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20), dp(20), dp(20), dp(16));
        card.setBackground(borderedRound(CARD_BG, BORDER_SUBTLE, 20));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(TEXT_PRIMARY);
        t.setTextSize(17);
        t.setTypeface(null, Typeface.BOLD);
        card.addView(t);

        TextView m = new TextView(this);
        m.setText(message);
        m.setTextColor(TEXT_MUTED);
        m.setTextSize(13);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(-1, -2);
        mLp.topMargin = dp(10);
        card.addView(m, mLp);

        LinearLayout btns = new LinearLayout(this);
        btns.setGravity(Gravity.END);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-1, -2);
        bLp.topMargin = dp(18);
        card.addView(btns, bLp);

        final AlertDialog dialog = new AlertDialog.Builder(this).setView(card).create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        }

        if (negativeLabel != null) {
            TextView neg = new TextView(this);
            neg.setText(negativeLabel);
            neg.setTextColor(TEXT_MUTED);
            neg.setTextSize(13);
            neg.setTypeface(null, Typeface.BOLD);
            neg.setGravity(Gravity.CENTER);
            neg.setPadding(dp(16), dp(10), dp(16), dp(10));
            neg.setBackground(borderedRound(CARD_BG_ALT, BORDER_SUBTLE, 12));
            neg.setOnClickListener(v -> {
                dialog.dismiss();
                if (onNegative != null) onNegative.run();
            });
            LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-2, -2);
            nl.rightMargin = dp(10);
            btns.addView(neg, nl);
        }

        TextView pos = new TextView(this);
        pos.setText(positiveLabel);
        pos.setTextColor(Color.WHITE);
        pos.setTextSize(13);
        pos.setTypeface(null, Typeface.BOLD);
        pos.setGravity(Gravity.CENTER);
        pos.setPadding(dp(18), dp(10), dp(18), dp(10));
        pos.setBackground(gradient(new int[]{ACCENT_INDIGO, ACCENT_VIOLET}, 12));
        pos.setOnClickListener(v -> {
            dialog.dismiss();
            if (onPositive != null) onPositive.run();
        });
        btns.addView(pos);

        dialog.show();
    }

    private String safeMessage(Throwable t) {
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }

    private GradientDrawable gradient(int[] colors, int radius) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private GradientDrawable borderedRound(int fillColor, int strokeColor, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setStroke(dp(1), strokeColor);
        d.setCornerRadius(dp(radius));
        return d;
    }

    private int dp(int n) {
        return (int) (n * getResources().getDisplayMetrics().density + 0.5f);
    }
}
