package com.google.metaglobalxianesp;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.Settings;
import androidx.documentfile.provider.DocumentFile;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.core.system.user.BUserHandle;
import top.niunaijun.blackbox.entity.pm.InstallResult;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import net.lingala.zip4j.ZipFile;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.HashSet;

public class MainActivity extends Activity {
    private final int purple = Color.rgb(103, 80, 240);
    private final int ink = Color.rgb(29, 31, 48);
    private LinearLayout list;
    private EditText search;
    private final List<ApplicationInfo> hostApps = new ArrayList<>();
    private PackageManager pm;
    private String obbPackagePending;
    private boolean pickerOpen = false;
    private LinearLayout homeGrid;
    private final Set<String> clonedPackages = new HashSet<>();

    // ✅ Storage-permission state — declared at class scope (fixes the
    //    "cannot find symbol: allFilesPromptedThisSession" compile error)
    private boolean allFilesPromptedThisSession = false;
    private static final int REQ_STORAGE = 9101;

    private LinearLayout page;
    private LinearLayout appGrid;
    private TextView tabInstalled, tabSystem;
    private boolean showSystemApps = false;
    private int blue = Color.rgb(48, 101, 235);
    private int muted = Color.rgb(105, 119, 143);
    private int bg = Color.rgb(241, 245, 252);

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        pm = getPackageManager();
        clonedPackages.addAll(getPreferences(MODE_PRIVATE).getStringSet("cloned_packages", new HashSet<String>()));
        makeHomeUi();
        loadHostApps();
        ensureAllFilesAccess();
    }

    @Override protected void onResume() {
        super.onResume();
        if (pickerOpen && appGrid != null) {
            render(search == null ? "" : search.getText().toString());
        } else if (homeGrid != null) {
            renderHomeApps();
        }
        // Storage state is already probed via Environment.isExternalStorageManager()
        // inside ensureAllFilesAccess() and requestAllFilesAccess(); no extra
        // bookkeeping is required here.
    }

    // ------------------------------------------------------------------
    // Storage permissions
    // ------------------------------------------------------------------

    private void ensureAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                new AlertDialog.Builder(this)
                        .setTitle("Storage permission required")
                        .setMessage("PremiumCloner needs full read/write access to your files so it can import APKs, copy OBB data and manage cloned apps.\n\n" +
                                "On the next screen, enable \"Allow management of all files\" for PremiumCloner.")
                        .setCancelable(false)
                        .setNegativeButton("Not now", (d, w) -> {
                            allFilesPromptedThisSession = true;
                            showMessage("Limited mode",
                                    "Without All Files Access, cloning and OBB import may fail. You can enable it later from Settings → Apps → PremiumCloner → Special access → All files access.");
                        })
                        .setPositiveButton("Grant access", (d, w) -> {
                            allFilesPromptedThisSession = true;
                            launchAllFilesAccessIntent();
                        })
                        .show();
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
        // Android < 6 : permissions granted at install time, nothing to do.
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
                showMessage("Unable to open settings",
                        "Please enable All files access manually from Settings → Apps → PremiumCloner → Special access.");
            }
        }
    }

    private void requestAllFilesAccess() {
        if (Build.VERSION.SDK_INT >= 30) {
            if (Environment.isExternalStorageManager()) {
                showMessage("Permission active", "All files access is already enabled.");
                return;
            }
            launchAllFilesAccessIntent();
        } else {
            ensureAllFilesAccess();
        }
    }

    // ------------------------------------------------------------------
    // Home screen
    // ------------------------------------------------------------------

    private void makeHomeUi() {
        pickerOpen = false;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(18), dp(20), dp(10));
        root.setBackgroundColor(bg);
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("PremiumCloner"); title.setTextSize(26); title.setTextColor(ink);
        title.setTypeface(null, Typeface.BOLD);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView settings = new TextView(this); settings.setText("⚙"); settings.setTextSize(25);
        settings.setTextColor(ink); settings.setGravity(Gravity.CENTER);
        settings.setOnClickListener(v -> showSettings());
        top.addView(settings, new LinearLayout.LayoutParams(dp(44), dp(48)));
        root.addView(top);
        TextView subtitle = new TextView(this); subtitle.setText("YOUR CLONED APPS");
        subtitle.setTextColor(muted); subtitle.setTextSize(11); subtitle.setLetterSpacing(.12f);
        subtitle.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams sub = new LinearLayout.LayoutParams(-1, -2); sub.topMargin = dp(8); root.addView(subtitle, sub);
        TextView add = new TextView(this); add.setText("＋"); add.setTextSize(38); add.setTextColor(Color.WHITE);
        add.setGravity(Gravity.CENTER); add.setBackground(gradient(new int[]{blue, purple}, 22));
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(-1, dp(108)); addLp.topMargin = dp(22); root.addView(add, addLp);
        add.setOnClickListener(v -> openAppPicker());
        TextView hint = new TextView(this); hint.setText("Add an app to your private space"); hint.setTextColor(muted);
        hint.setTextSize(13); hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(-1, -2); hintLp.topMargin = dp(8); root.addView(hint, hintLp);
        TextView gmsPill = new TextView(this);
        boolean gmsReady = BlackBoxCore.get().isInstalledGoogleService(BUserHandle.USER_OWNER);
        gmsPill.setText(gmsReady ? "Google Services (GMS): Installed ✓" : "Install Google Services (GMS) for Google Login");
        gmsPill.setTextColor(gmsReady ? Color.rgb(34, 139, 84) : blue);
        gmsPill.setTextSize(12);
        gmsPill.setTypeface(null, Typeface.BOLD);
        gmsPill.setGravity(Gravity.CENTER);
        gmsPill.setPadding(dp(12), dp(8), dp(12), dp(8));
        gmsPill.setBackground(roundRect(Color.WHITE, 14, Color.rgb(225, 232, 245)));
        gmsPill.setOnClickListener(v -> manageGms());
        LinearLayout.LayoutParams gmsLp = new LinearLayout.LayoutParams(-1, -2);
        gmsLp.topMargin = dp(12);
        root.addView(gmsPill, gmsLp);
        ScrollView scroll = new ScrollView(this); homeGrid = new LinearLayout(this); homeGrid.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams gridLp = new LinearLayout.LayoutParams(-1, 0, 1); gridLp.topMargin = dp(20);
        scroll.addView(homeGrid); root.addView(scroll, gridLp);
        TextView foot = new TextView(this); foot.setText("PREMIUMCLONER  •  POWERED BY BlackBoxCore");
        foot.setGravity(Gravity.CENTER); foot.setTextSize(9); foot.setTextColor(Color.rgb(145,155,173));
        root.addView(foot, new LinearLayout.LayoutParams(-1, dp(28)));
        setContentView(root); renderHomeApps();
    }

    private void openAppPicker() {
        pickerOpen = true;
        makePickerUi();
        loadHostApps();
    }

    private void renderHomeApps() {
        if (homeGrid == null) return;
        homeGrid.removeAllViews();
        List<String> valid = new ArrayList<>();
        valid.addAll(clonedPackages);
        Collections.sort(valid, String.CASE_INSENSITIVE_ORDER);
        if (valid.isEmpty()) {
            TextView empty = new TextView(this); empty.setText("No cloned apps yet.\nTap + to choose an app.");
            empty.setGravity(Gravity.CENTER); empty.setTextColor(muted); empty.setTextSize(15);
            empty.setPadding(dp(18), dp(38), dp(18), dp(38)); homeGrid.addView(empty); return;
        }
        for (int i=0; i<valid.size(); i+=4) {
            LinearLayout row = new LinearLayout(this); row.setGravity(Gravity.TOP);
            LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2); rp.bottomMargin=dp(18); homeGrid.addView(row,rp);
            for (int j=i; j<Math.min(i+4,valid.size()); j++) {
                String pkg=valid.get(j); LinearLayout item=new LinearLayout(this); item.setOrientation(LinearLayout.VERTICAL); item.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams ip=new LinearLayout.LayoutParams(0,-2,1); row.addView(item,ip);
                ImageView icon=new ImageView(this); TextView name=new TextView(this);
                try { ApplicationInfo ai=pm.getApplicationInfo(pkg,0); icon.setImageDrawable(pm.getApplicationIcon(ai)); name.setText(pm.getApplicationLabel(ai)); }
                catch(Exception e) { name.setText(pkg); }
                item.addView(icon,new LinearLayout.LayoutParams(dp(52),dp(52)));
                name.setTextColor(ink); name.setTextSize(11); name.setGravity(Gravity.CENTER); name.setMaxLines(2);
                LinearLayout.LayoutParams np=new LinearLayout.LayoutParams(-1,-2); np.topMargin=dp(6); item.addView(name,np);
                item.setOnClickListener(v -> launchVirtual(pkg));
                item.setOnLongClickListener(v -> { new AlertDialog.Builder(this).setTitle("Remove shortcut?").setMessage("Remove this app from the homepage? The virtual app data may remain in BlackBoxCore.").setNegativeButton("Cancel",null).setPositiveButton("Remove",(d,w)->{clonedPackages.remove(pkg); saveClonedPackages(); renderHomeApps();}).show(); return true; });
            }
            for(int j=valid.size()-i;j<4;j++){ if(j<0)continue; View spacer=new View(this); row.addView(spacer,new LinearLayout.LayoutParams(0,dp(1),1)); }
        }
    }

    private void saveClonedPackages() {
        getPreferences(MODE_PRIVATE).edit().putStringSet("cloned_packages", new HashSet<>(clonedPackages)).apply();
    }

    @Override public void onBackPressed() {
        if (pickerOpen) { makeHomeUi(); } else { super.onBackPressed(); }
    }

    // ------------------------------------------------------------------
    // Picker screen
    // ------------------------------------------------------------------

    private void makePickerUi() {
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(18), dp(14), dp(18), dp(8));
        page.setBackgroundColor(bg);

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("PremiumCloner");
        title.setTextSize(25);
        title.setTextColor(ink);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        TextView back = new TextView(this); back.setText("‹"); back.setTextSize(32); back.setTextColor(ink); back.setGravity(Gravity.CENTER);
        back.setOnClickListener(v -> makeHomeUi());
        top.addView(back, new LinearLayout.LayoutParams(dp(32), dp(42)));
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        top.addView(topAction("⌕", "Search", v -> {
            if (search != null) {
                search.requestFocus();
                ((android.view.inputmethod.InputMethodManager)getSystemService(INPUT_METHOD_SERVICE))
                        .showSoftInput(search, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            }
        }));
        top.addView(topAction("▦", "Grid view", v -> showMessage("App view", "Premium grid layout is active.")));
        top.addView(topAction("⚙", "Settings", v -> showSettings()));
        page.addView(top);

        TextView subtitle = new TextView(this);
        subtitle.setText("YOUR PRIVATE APP SPACE");
        subtitle.setTextSize(10);
        subtitle.setLetterSpacing(0.12f);
        subtitle.setTextColor(muted);
        subtitle.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-1, -2);
        subLp.topMargin = dp(3);
        page.addView(subtitle, subLp);

        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(dp(18), dp(17), dp(18), dp(17));
        hero.setBackground(gradient(new int[]{Color.rgb(44, 102, 237), Color.rgb(112, 91, 246)}, 22));
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(-1, -2);
        heroLp.topMargin = dp(18);
        page.addView(hero, heroLp);

        LinearLayout heroTop = new LinearLayout(this);
        heroTop.setGravity(Gravity.CENTER_VERTICAL);
        TextView heroTitle = new TextView(this);
        heroTitle.setText("Virtual app workspace");
        heroTitle.setTextColor(Color.WHITE);
        heroTitle.setTextSize(19);
        heroTitle.setTypeface(null, Typeface.BOLD);
        heroTop.addView(heroTitle, new LinearLayout.LayoutParams(0, -2, 1));
        TextView pill = new TextView(this);
        pill.setText("BlackBoxCore");
        pill.setTextSize(9);
        pill.setTextColor(Color.WHITE);
        pill.setPadding(dp(9), dp(5), dp(9), dp(5));
        pill.setBackground(round(Color.rgb(75, 89, 223), 30));
        heroTop.addView(pill);
        hero.addView(heroTop);

        TextView desc = new TextView(this);
        desc.setText("Import apps into your virtual workspace and launch them from one place.");
        desc.setTextColor(Color.rgb(235, 240, 255));
        desc.setTextSize(12);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(-1, -2);
        descLp.topMargin = dp(7);
        hero.addView(desc, descLp);

        LinearLayout metrics = new LinearLayout(this);
        metrics.setGravity(Gravity.CENTER_VERTICAL);
        TextView countLabel = new TextView(this);
        countLabel.setText("Installed apps");
        countLabel.setTextColor(Color.rgb(231, 236, 255));
        countLabel.setTextSize(11);
        metrics.addView(countLabel, new LinearLayout.LayoutParams(0, -2, 1));
        TextView refresh = new TextView(this);
        refresh.setText("↻  REFRESH");
        refresh.setTextColor(Color.WHITE);
        refresh.setTextSize(11);
        refresh.setTypeface(null, Typeface.BOLD);
        refresh.setPadding(dp(12), dp(8), dp(12), dp(8));
        refresh.setBackground(round(Color.rgb(73, 87, 219), 18));
        refresh.setOnClickListener(v -> loadHostApps());
        metrics.addView(refresh);
        LinearLayout.LayoutParams metricsLp = new LinearLayout.LayoutParams(-1, -2);
        metricsLp.topMargin = dp(12);
        hero.addView(metrics, metricsLp);

        search = new EditText(this);
        search.setSingleLine(true);
        search.setHint("Search apps or package name");
        search.setTextSize(14);
        search.setTextColor(ink);
        search.setHintTextColor(Color.rgb(143, 153, 171));
        search.setPadding(dp(14), 0, dp(14), 0);
        search.setBackground(round(Color.WHITE, 17));
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(-1, dp(52));
        searchLp.topMargin = dp(16);
        page.addView(search, searchLp);
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) { render(s.toString()); }
            public void afterTextChanged(android.text.Editable s) {}
        });

        LinearLayout tabs = new LinearLayout(this);
        tabs.setGravity(Gravity.CENTER_VERTICAL);
        tabs.setPadding(dp(2), dp(4), dp(2), dp(4));
        tabInstalled = tab("INSTALLED APPS", true);
        tabSystem = tab("SYSTEM APPS", false);
        tabs.addView(tabInstalled, new LinearLayout.LayoutParams(0, dp(43), 1));
        tabs.addView(tabSystem, new LinearLayout.LayoutParams(0, dp(43), 1));
        LinearLayout.LayoutParams tabsLp = new LinearLayout.LayoutParams(-1, -2);
        tabsLp.topMargin = dp(8);
        page.addView(tabs, tabsLp);

        LinearLayout importRow = new LinearLayout(this);
        importRow.setGravity(Gravity.CENTER_VERTICAL);
        importRow.setPadding(dp(12), dp(10), dp(12), dp(10));
        importRow.setBackground(round(Color.WHITE, 15));
        LinearLayout.LayoutParams importLp = new LinearLayout.LayoutParams(-1, dp(52));
        importLp.topMargin = dp(8);
        page.addView(importRow, importLp);
        TextView folder = new TextView(this);
        folder.setText("▣");
        folder.setTextColor(blue);
        folder.setTextSize(23);
        importRow.addView(folder);
        TextView importText = new TextView(this);
        importText.setText("Import APK from file");
        importText.setTextColor(ink);
        importText.setTextSize(14);
        importText.setTypeface(null, Typeface.BOLD);
        importText.setPadding(dp(12), 0, 0, 0);
        importRow.addView(importText, new LinearLayout.LayoutParams(0, -2, 1));
        TextView arrow = new TextView(this);
        arrow.setText("›");
        arrow.setTextColor(muted);
        arrow.setTextSize(25);
        importRow.addView(arrow);
        importRow.setOnClickListener(v -> importApkFile());

        TextView section = new TextView(this);
        section.setText("YOUR APPS");
        section.setTextColor(muted);
        section.setTextSize(10);
        section.setLetterSpacing(0.12f);
        section.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams secLp = new LinearLayout.LayoutParams(-1, -2);
        secLp.topMargin = dp(15);
        secLp.bottomMargin = dp(8);
        page.addView(section, secLp);

        ScrollView scroller = new ScrollView(this);
        scroller.setFillViewport(true);
        appGrid = new LinearLayout(this);
        appGrid.setOrientation(LinearLayout.VERTICAL);
        scroller.addView(appGrid);
        page.addView(scroller, new LinearLayout.LayoutParams(-1, 0, 1));

        TextView foot = new TextView(this);
        foot.setText("PREMIUMCLONER  •  POWERED BY BlackBoxCore");
        foot.setGravity(Gravity.CENTER);
        foot.setTextSize(9);
        foot.setLetterSpacing(0.06f);
        foot.setTextColor(Color.rgb(145, 155, 173));
        page.addView(foot, new LinearLayout.LayoutParams(-1, dp(26)));
        setContentView(page);
    }

    private TextView topAction(String glyph, String label, View.OnClickListener listener) {
        TextView v = new TextView(this);
        v.setText(glyph);
        v.setTextSize(25);
        v.setGravity(Gravity.CENTER);
        v.setTextColor(ink);
        v.setContentDescription(label);
        v.setOnClickListener(listener);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(38), dp(42)));
        return v;
    }

    private TextView tab(String label, boolean active) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setTextSize(11);
        t.setTypeface(null, Typeface.BOLD);
        t.setTextColor(active ? blue : muted);
        t.setBackground(round(active ? Color.rgb(226, 235, 255) : Color.TRANSPARENT, 12));
        t.setOnClickListener(v -> {
            showSystemApps = label.equals("SYSTEM APPS");
            tabInstalled.setTextColor(showSystemApps ? muted : blue);
            tabSystem.setTextColor(showSystemApps ? blue : muted);
            tabInstalled.setBackground(round(showSystemApps ? Color.TRANSPARENT : Color.rgb(226, 235, 255), 12));
            tabSystem.setBackground(round(showSystemApps ? Color.rgb(226, 235, 255) : Color.TRANSPARENT, 12));
            render(search == null ? "" : search.getText().toString());
        });
        return t;
    }

    private void loadHostApps() {
        hostApps.clear();
        for (ApplicationInfo info : pm.getInstalledApplications(PackageManager.GET_META_DATA)) {
            if (pm.getLaunchIntentForPackage(info.packageName) != null && !getPackageName().equals(info.packageName)) hostApps.add(info);
        }
        Collections.sort(hostApps, new Comparator<ApplicationInfo>() {
            @Override public int compare(ApplicationInfo a, ApplicationInfo b) {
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
            if (name.toLowerCase().contains(q) || info.packageName.toLowerCase().contains(q)) filtered.add(info);
        }
        if (filtered.isEmpty()) {
            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(20), dp(38), dp(20), dp(38));
            empty.setBackground(round(Color.WHITE, 22));
            TextView plus = new TextView(this);
            plus.setText("＋");
            plus.setTextSize(34);
            plus.setGravity(Gravity.CENTER);
            plus.setTextColor(Color.WHITE);
            plus.setBackground(round(blue, 40));
            empty.addView(plus, new LinearLayout.LayoutParams(dp(58), dp(58)));
            TextView title = new TextView(this);
            title.setText(q.isEmpty() ? "No apps in this view" : "No matching apps");
            title.setTextSize(18);
            title.setTextColor(ink);
            title.setTypeface(null, Typeface.BOLD);
            LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(-2, -2);
            titleLp.topMargin = dp(15);
            empty.addView(title, titleLp);
            TextView message = new TextView(this);
            message.setText("Switch tabs or search for another app.");
            message.setTextSize(12);
            message.setTextColor(muted);
            LinearLayout.LayoutParams msgLp = new LinearLayout.LayoutParams(-2, -2);
            msgLp.topMargin = dp(5);
            empty.addView(message, msgLp);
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
        tile.setPadding(dp(10), dp(13), dp(10), dp(10));
        tile.setBackground(round(Color.WHITE, 20));
        LinearLayout.LayoutParams tileLp = new LinearLayout.LayoutParams(0, dp(158), 1);
        if (!first) tileLp.leftMargin = dp(9);
        row.addView(tile, tileLp);

        ImageView icon = new ImageView(this);
        try { icon.setImageDrawable(pm.getApplicationIcon(info)); } catch (Exception ignored) {}
        tile.addView(icon, new LinearLayout.LayoutParams(dp(54), dp(54)));

        TextView name = new TextView(this);
        name.setText(pm.getApplicationLabel(info).toString());
        name.setTextColor(ink);
        name.setTextSize(12);
        name.setTypeface(null, Typeface.BOLD);
        name.setGravity(Gravity.CENTER);
        name.setMaxLines(1);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(-1, -2);
        nameLp.topMargin = dp(8);
        tile.addView(name, nameLp);

        TextView packageName = new TextView(this);
        packageName.setText(info.packageName);
        packageName.setTextColor(muted);
        packageName.setTextSize(8);
        packageName.setGravity(Gravity.CENTER);
        packageName.setMaxLines(1);
        packageName.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams packageLp = new LinearLayout.LayoutParams(-1, -2);
        packageLp.topMargin = dp(2);
        tile.addView(packageName, packageLp);

        TextView clone = new TextView(this);
        clone.setText("＋  CLONE");
        clone.setTextColor(blue);
        clone.setTextSize(10);
        clone.setTypeface(null, Typeface.BOLD);
        clone.setGravity(Gravity.CENTER);
        clone.setBackground(round(Color.rgb(232, 239, 255), 12));
        LinearLayout.LayoutParams cloneLp = new LinearLayout.LayoutParams(-1, dp(30));
        cloneLp.topMargin = dp(8);
        tile.addView(clone, cloneLp);
        clone.setOnClickListener(v -> cloneApp(info));
        tile.setOnClickListener(v -> cloneApp(info));
        tile.setOnLongClickListener(v -> { launchVirtual(info.packageName); return true; });
    }

    // ------------------------------------------------------------------
    // Actions
    // ------------------------------------------------------------------

    private void showSettings() {
        String gmsLabel = BlackBoxCore.get().isInstalledGoogleService(BUserHandle.USER_OWNER)
                ? "Google Services (GMS): Installed"
                : "Install Google Services (GMS)";
        String[] choices = {"All files access", "Refresh installed apps", gmsLabel, "Import loader ZIP", loaderStatusText(), "Clear loader files (A/B test)", "About PremiumCloner"};
        new AlertDialog.Builder(this).setTitle("PremiumCloner settings").setItems(choices, (dialog, which) -> {
            if (which == 0) requestAllFilesAccess();
            else if (which == 1) loadHostApps();
            else if (which == 2) manageGms();
            else if (which == 3) openLoaderZipPicker();
            else if (which == 4) showMessage("Loader status", loaderStatusText()
                    + "\n\nPath:\n" + new File(getFilesDir(), "loader").getAbsolutePath()
                    + "\n\nVNative loads " + top.niunaijun.blackbox.core.RNative.libtarget
                    + " from this folder into every virtual game process.");
            else if (which == 5) confirmClearLoader();
            else showMessage("PremiumCloner", "Virtual app workspace powered by BlackBoxCore.");
        }).show();
    }

    private void manageGms() {
        boolean installed = BlackBoxCore.get().isInstalledGoogleService(BUserHandle.USER_OWNER);
        if (installed) {
            new AlertDialog.Builder(this)
                    .setTitle("Google Services (GMS)")
                    .setMessage("Google Play Services is already installed in the virtual space. Reinstall or uninstall?")
                    .setNegativeButton("Close", null)
                    .setNeutralButton("Uninstall", (d, w) -> {
                        BlackBoxCore.get().uninstallGApps(BUserHandle.USER_OWNER);
                        makeHomeUi();
                        showMessage("GMS uninstalled", "Google Services removed from virtual space.");
                    })
                    .setPositiveButton("Reinstall", (d, w) -> installGmsAsync())
                    .show();
            return;
        }
        if (!BlackBoxCore.get().isSupportGms()) {
            showMessage("GMS not found", "Google Play Services (com.google.android.gms) is not installed on this device.");
            return;
        }
        installGmsAsync();
    }

    private void installGmsAsync() {
        AlertDialog progress = new AlertDialog.Builder(this)
                .setTitle("Installing Google Services")
                .setMessage("Setting up GMS / Play Games inside virtual space, please wait...")
                .setCancelable(false)
                .create();
        progress.show();
        new Thread(() -> {
            InstallResult result = null;
            Throwable error = null;
            try {
                result = BlackBoxCore.get().installGApps(BUserHandle.USER_OWNER);
            } catch (Throwable t) {
                error = t;
            }
            final InstallResult finalResult = result;
            final Throwable finalError = error;
            runOnUiThread(() -> {
                if (!isFinishing()) progress.dismiss();
                if (finalError != null) {
                    showMessage("GMS install failed", safeMessage(finalError));
                } else if (finalResult != null && finalResult.success) {
                    makeHomeUi();
                    showMessage("GMS installed", "Google Play Services is now installed in the virtual space. Launch the game and test Google login.");
                } else {
                    String msg = finalResult != null && finalResult.msg != null ? finalResult.msg : "Unknown error installing GMS.";
                    showMessage("GMS install failed", msg);
                }
            });
        }, "gms-install").start();
    }

    private String loaderStatusText() {
        File lib = new File(getFilesDir(), "loader/" + top.niunaijun.blackbox.core.RNative.libtarget);
        if (!lib.exists()) {
            return "Loader: not present (off)";
        }
        return "Loader: " + top.niunaijun.blackbox.core.RNative.libtarget + " " + (lib.length() / 1024) + " KB";
    }

    private void confirmClearLoader() {
        new AlertDialog.Builder(this)
                .setTitle("Clear loader files?")
                .setMessage("This deletes everything inside:\n" + new File(getFilesDir(), "loader").getAbsolutePath()
                        + "\n\nUse this to test whether the loader lib is causing the game to hang. Force-stop PremiumCloner afterwards, then launch the game again.")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear", (d, w) -> {
                    try {
                        deleteRecursively(new File(getFilesDir(), "loader"));
                        showMessage("Loader cleared", "Loader folder is now empty.\nForce-stop PremiumCloner and launch the game again.");
                    } catch (Exception e) {
                        showMessage("Could not clear loader", safeMessage(e));
                    }
                }).show();
    }

    // Select a ZIP archive and extract its contents exactly like Downtwo:
    // <app files directory>/loader/
    private static final int REQ_LOADER_ZIP = 7104;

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
                // Match the supplied Downtwo flow: clear loader, then recreate it.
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

                runOnUiThread(() -> showMessage("Loader files imported",
                        "ZIP extracted into:\n" + loaderDir.getAbsolutePath()
                        + "\n\nFor VNative to load libbgmi.so, that file must be directly inside loader."));
            } catch (Exception e) {
                stagedZip.delete();
                runOnUiThread(() -> showMessage("Loader import failed",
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
        startActivityForResult(intent, 7103);
    }

    private void cloneApp(ApplicationInfo info) {
        new AlertDialog.Builder(this).setTitle("Clone " + pm.getApplicationLabel(info))
                .setMessage("Import this installed app into the BlackBoxCore virtual user? App compatibility depends on Android version and the virtual engine.")
                .setNegativeButton("Cancel", null).setPositiveButton("Clone", (d, w) -> {
                    try {
                        InstallResult result = BlackBoxCore.get().installPackageAsUser(info.packageName, BUserHandle.USER_OWNER);
                        if (result != null && result.success) {
                            clonedPackages.add(info.packageName); saveClonedPackages();
                            new AlertDialog.Builder(this).setMessage("App imported into virtual space.").setPositiveButton("Launch", (dd, ww) -> { makeHomeUi(); launchVirtual(info.packageName); }).setNegativeButton("OK", (dd, ww) -> makeHomeUi()).show();
                        } else {
                            String msg = result == null ? "Engine returned no result." : result.msg;
                            showMessage("Clone not completed", msg == null ? "BlackBoxCore did not complete the import. Activation/engine setup may be required." : msg);
                        }
                    } catch (Throwable t) { showMessage("Clone failed", safeMessage(t)); }
                }).show();
    }

    private void launchVirtual(String packageName) {
        try {
            boolean ok = BlackBoxCore.get().launchApk(packageName, BUserHandle.USER_OWNER);
            if (!ok) showMessage("Unable to launch", "The app may not be imported into the virtual space, or the engine may need its activation/setup completed.");
        } catch (Throwable t) { showMessage("Launch failed", safeMessage(t)); }
    }

    private void chooseObbSource(String packageName) {
        if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
            showMessage("Permission required", "Enable All files access first, then choose the folder containing this app's OBB files.");
            requestAllFilesAccess();
            return;
        }
        obbPackagePending = packageName;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, 7102);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LOADER_ZIP && resultCode == RESULT_OK && data != null && data.getData() != null) {
            importLoaderZip(data.getData());
            return;
        }
        if (requestCode == 7103 && resultCode == RESULT_OK && data != null && data.getData() != null) {
            showMessage("APK selected", "APK file selected. Importing arbitrary APK files into BlackBoxCore is not wired in this build yet; use Clone on an installed app.");
            return;
        }
        if (requestCode != 7102 || resultCode != RESULT_OK || data == null || data.getData() == null || obbPackagePending == null) return;
        Uri treeUri = data.getData();
        try {
            getContentResolver().takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            File target = new File(Environment.getExternalStorageDirectory(), "Android/obb/" + obbPackagePending);
            if (!target.exists() && !target.mkdirs()) throw new Exception("Could not create OBB destination: " + target);
            DocumentFile source = DocumentFile.fromTreeUri(this, treeUri);
            if (source == null) throw new Exception("Selected folder could not be opened.");
            int copied = copyDocumentTree(source, target);
            showMessage("OBB copy finished", copied + " file(s) copied to " + target.getAbsolutePath() + ". The virtual engine may require an app restart.");
        } catch (Throwable t) {
            showMessage("OBB copy failed", safeMessage(t));
        } finally { obbPackagePending = null; }
    }

    private int copyDocumentTree(DocumentFile source, File target) throws Exception {
        int copied = 0;
        if (source.isDirectory()) {
            if (!target.exists() && !target.mkdirs()) throw new Exception("Cannot create " + target);
            DocumentFile[] children = source.listFiles();
            for (DocumentFile child : children) copied += copyDocumentTree(child, new File(target, child.getName() == null ? "obb-file" : child.getName()));
        } else if (source.isFile()) {
            try (java.io.InputStream in = getContentResolver().openInputStream(source.getUri());
                 FileOutputStream out = new FileOutputStream(target)) {
                if (in == null) throw new Exception("Could not read selected file.");
                byte[] buffer = new byte[8192]; int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            }
            copied++;
        }
        return copied;
    }

    private void showMessage(String title, String message) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("OK", null).show();
    }
    private String safeMessage(Throwable t) { return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage(); }
    private GradientDrawable gradient(int[] colors, int radius) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, colors);
        d.setCornerRadius(dp(radius));
        return d;
    }
    private GradientDrawable round(int color, int radius) { GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius)); return d; }
    private int dp(int n) { return (int)(n * getResources().getDisplayMetrics().density + 0.5f); }
}