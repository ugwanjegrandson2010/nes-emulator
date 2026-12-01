package emu.android;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import emu.CoreRegistry;
import emu.DreamcastHandoff;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;

/** ROM library: a motion-led home screen that opens games with the system file picker. */
public final class MainActivity extends Activity {

    private static final int REQUEST_OPEN = 1001;
    private static final int REQUEST_DS_BIOS = 1002;

    private RomLibrary library;
    private LinearLayout recentList;
    private TextView emptyHint;
    private TextView countLabel;
    private android.animation.ValueAnimator glowAnimator;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        library = new RomLibrary(this);

        int pad = Ui.dp(this, 20);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(pad, pad, pad, Ui.dp(this, 28));

        // ---- brand header --------------------------------------------------
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.HORIZONTAL);
        brand.setGravity(Gravity.CENTER_VERTICAL);

        TextView mark = Ui.text(this, "M", 24, 0xFFFFFFFF, true);
        mark.setGravity(Gravity.CENTER);
        mark.setBackground(Ui.roundedGradient(Ui.ACCENT, Ui.ACCENT_END, Ui.dp(this, 14)));
        brand.addView(mark, new LinearLayout.LayoutParams(Ui.dp(this, 46), Ui.dp(this, 46)));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = Ui.text(this, "MilliEmu", 26, Ui.TEXT, true);
        title.setLetterSpacing(0.01f);
        titles.addView(title);
        TextView subtitle = Ui.text(this,
                coreCount() + " systems · runs entirely on your phone", 12, Ui.TEXT_DIM, false);
        titles.addView(subtitle);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.leftMargin = Ui.dp(this, 12);
        brand.addView(titles, titleParams);

        View dot = new View(this);
        dot.setBackground(Ui.rounded(0xFF57E39B, Ui.dp(this, 4)));
        brand.addView(dot, new LinearLayout.LayoutParams(Ui.dp(this, 8), Ui.dp(this, 8)));
        content.addView(brand);
        Ui.enter(brand, 0);

        content.addView(Ui.spacer(this, 22));

        // ---- hero card -----------------------------------------------------
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(Ui.dp(this, 22), Ui.dp(this, 20), Ui.dp(this, 22), Ui.dp(this, 20));
        hero.setBackground(Ui.rippleGradient(0xFF6D3FE0, Ui.ACCENT_END, Ui.dp(this, 24), 0x33FFFFFF));
        hero.setElevation(Ui.dp(this, 14));
        hero.setClickable(true);
        Ui.pressable(hero);

        TextView eyebrow = Ui.text(this, "READY WHEN YOU ARE", 10, 0xCCFFFFFF, true);
        eyebrow.setLetterSpacing(0.18f);
        hero.addView(eyebrow);

        TextView heroTitle = Ui.text(this, "Open a ROM", 30, 0xFFFFFFFF, true);
        heroTitle.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 2));
        hero.addView(heroTitle);

        TextView heroSub = Ui.text(this,
                "NES, SNES, Game Boy, GBA, DS, Master System, Game Gear, SG-1000, "
                        + "Atari 2600, Virtual Boy and more.",
                12, 0xE6FFFFFF, false);
        heroSub.setLineSpacing(Ui.dp(this, 2), 1f);
        hero.addView(heroSub);

        TextView browse = Ui.text(this, "Browse files  →", 14, 0xFFFFFFFF, true);
        browse.setGravity(Gravity.CENTER);
        browse.setPadding(Ui.dp(this, 16), Ui.dp(this, 10), Ui.dp(this, 16), Ui.dp(this, 10));
        browse.setBackground(Ui.rounded(0x33FFFFFF, Ui.dp(this, 22)));
        LinearLayout.LayoutParams browseParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        browseParams.topMargin = Ui.dp(this, 16);
        hero.addView(browse, browseParams);

        hero.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickFile(REQUEST_OPEN);
            }
        });
        content.addView(hero, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        Ui.enter(hero, 1);

        content.addView(Ui.spacer(this, 18));

        // ---- secondary actions --------------------------------------------
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);

        TextView bios = pill("Import DS BIOS");
        bios.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickFile(REQUEST_DS_BIOS);
            }
        });
        actions.addView(bios, weightedMargin(1f, Ui.dp(this, 6)));

        TextView dreamcast = pill("Dreamcast disc");
        dreamcast.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                pickFile(REQUEST_OPEN);
            }
        });
        actions.addView(dreamcast, weightedMargin(1f, 0));
        content.addView(actions);
        Ui.enter(actions, 2);

        content.addView(Ui.spacer(this, 24));

        // ---- core chips ----------------------------------------------------
        TextView label = Ui.text(this, "SYSTEMS", 10, Ui.TEXT_FAINT, true);
        label.setLetterSpacing(0.2f);
        label.setPadding(Ui.dp(this, 2), 0, 0, Ui.dp(this, 8));
        content.addView(label);

        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        addCoreChips(chips);

        HorizontalScrollView chipScroll = new HorizontalScrollView(this);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setClipToPadding(false);
        chipScroll.addView(chips, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(chipScroll);

        content.addView(Ui.spacer(this, 26));

        // ---- recent --------------------------------------------------------
        LinearLayout recentHeader = new LinearLayout(this);
        recentHeader.setOrientation(LinearLayout.HORIZONTAL);
        recentHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView recentLabel = Ui.text(this, "RECENT", 10, Ui.TEXT_FAINT, true);
        recentLabel.setLetterSpacing(0.2f);
        recentHeader.addView(recentLabel, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        countLabel = Ui.text(this, "", 10, Ui.TEXT_FAINT, false);
        recentHeader.addView(countLabel);
        content.addView(recentHeader, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        content.addView(Ui.spacer(this, 10));

        emptyHint = Ui.text(this, "Nothing here yet.\n\nTap Open a ROM and pick a cartridge or "
                + "disc image. Everything stays on this device — no network, no accounts, no ads.",
                13, Ui.TEXT_DIM, false);
        emptyHint.setLineSpacing(Ui.dp(this, 4), 1f);
        emptyHint.setPadding(Ui.dp(this, 18), Ui.dp(this, 18), Ui.dp(this, 18), Ui.dp(this, 18));
        emptyHint.setBackground(Ui.roundedOutline(Ui.CARD, Ui.dp(this, 18), 0x336F6390,
                Ui.dp(this, 1)));
        content.addView(emptyHint);

        recentList = new LinearLayout(this);
        recentList.setOrientation(LinearLayout.VERTICAL);
        content.addView(recentList);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setBackground(Ui.verticalGradient(Ui.BG_TOP, Ui.BG_BOTTOM));
        scroll.addView(content, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout root = new FrameLayout(this);
        root.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // A slow breathing glow behind the header, so the screen never feels static.
        View glow = new View(this);
        android.graphics.drawable.GradientDrawable radial = new android.graphics.drawable.GradientDrawable();
        radial.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        radial.setGradientType(android.graphics.drawable.GradientDrawable.RADIAL_GRADIENT);
        radial.setColors(new int[]{0x559B6DFF, 0x00000000});
        radial.setGradientRadius(Ui.dp(this, 150));
        glow.setBackground(radial);
        FrameLayout.LayoutParams glowParams = new FrameLayout.LayoutParams(
                Ui.dp(this, 300), Ui.dp(this, 300));
        glowParams.leftMargin = -Ui.dp(this, 70);
        glowParams.topMargin = -Ui.dp(this, 110);
        root.addView(glow, glowParams);
        glow.setAlpha(0.35f);
        breathe(glow);

        setContentView(root);
        refreshRecent();
    }

    private void breathe(final View view) {
        glowAnimator = android.animation.ValueAnimator.ofFloat(0.3f, 0.75f);
        glowAnimator.setDuration(3000);
        glowAnimator.setRepeatMode(android.animation.ValueAnimator.REVERSE);
        glowAnimator.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        glowAnimator.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
        glowAnimator.addUpdateListener(new android.animation.ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(android.animation.ValueAnimator animation) {
                view.setAlpha((Float) animation.getAnimatedValue());
            }
        });
        glowAnimator.start();
    }

    @Override
    protected void onDestroy() {
        if (glowAnimator != null) {
            glowAnimator.cancel();
            glowAnimator = null;
        }
        super.onDestroy();
    }

    private LinearLayout.LayoutParams weightedMargin(float weight, int rightMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, weight);
        params.rightMargin = rightMargin;
        return params;
    }

    private TextView pill(String label) {
        TextView view = Ui.text(this, label, 12, Ui.TEXT, true);
        view.setGravity(Gravity.CENTER);
        view.setPadding(Ui.dp(this, 14), Ui.dp(this, 11), Ui.dp(this, 14), Ui.dp(this, 11));
        view.setBackground(Ui.ripple(Ui.CARD, Ui.dp(this, 16), Ui.RIPPLE));
        view.setClickable(true);
        Ui.pressable(view);
        return view;
    }

    private void addCoreChip(LinearLayout parent, String label, int color) {
        TextView chip = Ui.text(this, label, 11, color, true);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(Ui.dp(this, 11), Ui.dp(this, 6), Ui.dp(this, 11), Ui.dp(this, 6));
        chip.setBackground(Ui.roundedOutline((color & 0x00FFFFFF) | 0x1A000000, Ui.dp(this, 20),
                (color & 0x00FFFFFF) | 0x66000000, Ui.dp(this, 1)));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.rightMargin = Ui.dp(this, 6);
        parent.addView(chip, params);
    }

    private int coreCount() {
        return uniqueCoreNames().size();
    }

    private LinkedHashSet<String> uniqueCoreNames() {
        LinkedHashSet<String> names = new LinkedHashSet<String>();
        for (String extension : CoreRegistry.supportedExtensions()) {
            String name = CoreRegistry.coreNameFor(extension);
            if (name != null) {
                names.add(name);
            }
        }
        return names;
    }

    private void addCoreChips(LinearLayout parent) {
        for (String name : uniqueCoreNames()) {
            addCoreChip(parent, shortName(name), Ui.coreColor(name));
        }
        addCoreChip(parent, "DREAMCAST", Ui.coreColor("dreamcast"));
    }

    private static String shortName(String name) {
        if ("NES / Famicom".equals(name)) return "NES";
        if ("Game Boy".equals(name)) return "GB";
        if ("Game Boy Color".equals(name)) return "GBC";
        if ("Game Boy Advance".equals(name)) return "GBA";
        if ("Super Nintendo".equals(name)) return "SNES";
        if ("Nintendo DS".equals(name)) return "NDS";
        if ("Virtual Boy".equals(name)) return "VB";
        if ("Pokémon Mini".equals(name)) return "POKÉMINI";
        if ("GameMaker 1.x".equals(name)) return "GAMEMAKER";
        if ("Dreamcast".equals(name)) return "DREAMCAST";
        if ("Sega Master System".equals(name)) return "MASTER SYSTEM";
        if ("Sega Game Gear".equals(name)) return "GAME GEAR";
        if ("Sega SG-1000".equals(name)) return "SG-1000";
        if ("Atari 2600".equals(name)) return "ATARI 2600";
        return name.toUpperCase(java.util.Locale.US);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshRecent();
    }

    private String supportedCoreList() {
        StringBuilder sb = new StringBuilder();
        for (String name : uniqueCoreNames()) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(name);
        }
        if (sb.length() > 0) {
            sb.append(", ");
        }
        sb.append(DreamcastHandoff.DISPLAY_NAME).append(" (");
        String[] dreamcastExtensions = DreamcastHandoff.selfContainedExtensions();
        for (int i = 0; i < dreamcastExtensions.length; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append('.').append(dreamcastExtensions[i]);
        }
        sb.append(')');
        return sb.toString();
    }

    private void refreshRecent() {
        recentList.removeAllViews();
        List<File> roms = library.recentRoms();
        emptyHint.setVisibility(roms.isEmpty() ? View.VISIBLE : View.GONE);
        countLabel.setText(roms.isEmpty() ? "NONE YET"
                : roms.size() + (roms.size() == 1 ? " GAME" : " GAMES"));

        int order = 0;
        for (final File rom : roms) {
            String extension = RomLibrary.extensionOf(rom.getName());
            String coreName = CoreRegistry.coreNameFor(extension);
            int accent = Ui.coreColor(coreName);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, 0, Ui.dp(this, 14), 0);
            row.setBackground(Ui.ripple(Ui.CARD, Ui.dp(this, 16), Ui.RIPPLE));
            row.setElevation(Ui.dp(this, 2));
            row.setClickable(true);
            Ui.pressable(row);

            View strip = new View(this);
            strip.setBackground(Ui.roundedGradient(accent, (accent & 0x00FFFFFF) | 0x99000000,
                    Ui.dp(this, 16)));
            LinearLayout.LayoutParams stripParams = new LinearLayout.LayoutParams(
                    Ui.dp(this, 4), ViewGroup.LayoutParams.MATCH_PARENT);
            stripParams.rightMargin = Ui.dp(this, 14);
            row.addView(strip, stripParams);

            LinearLayout column = new LinearLayout(this);
            column.setOrientation(LinearLayout.VERTICAL);
            column.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));

            TextView name = Ui.text(this, rom.getName(), 15, Ui.TEXT, true);
            name.setSingleLine(true);
            name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            column.addView(name);

            TextView core = Ui.text(this, coreName == null ? "Unknown system" : coreName,
                    12, accent, false);
            core.setPadding(0, Ui.dp(this, 3), 0, 0);
            column.addView(core);

            row.addView(column, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            TextView play = Ui.text(this, "▶", 14, accent, true);
            play.setGravity(Gravity.CENTER);
            play.setBackground(Ui.rounded((accent & 0x00FFFFFF) | 0x22000000, Ui.dp(this, 18)));
            row.addView(play, new LinearLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36)));

            final File romFile = rom;
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    startEmulator(romFile);
                }
            });
            row.setOnLongClickListener(new View.OnLongClickListener() {
                @Override
                public boolean onLongClick(View v) {
                    library.forget(romFile);
                    refreshRecent();
                    toast("Removed " + romFile.getName() + " from the list");
                    return true;
                }
            });

            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.bottomMargin = Ui.dp(this, 8);
            recentList.addView(row, params);
            Ui.enter(row, order++);
        }
    }

    private void pickFile(int requestCode) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, requestCode);
        } catch (RuntimeException e) {
            toast("No file picker available on this device");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        Uri uri = data.getData();
        if (requestCode == REQUEST_DS_BIOS) {
            try {
                library.importDsBios(uri);
                toast("ARM7 BIOS imported. You can now open an encrypted DS ROM.");
            } catch (IOException e) {
                toast("Could not import the ARM7 BIOS: " + e.getMessage());
            }
            return;
        }
        if (requestCode != REQUEST_OPEN) {
            return;
        }
        String displayName = RomLibrary.displayName(this, uri);
        if (CoreRegistry.isSupported(displayName)) {
            try {
                File rom = library.importRom(uri, displayName);
                startEmulator(rom);
            } catch (IOException e) {
                toast("Could not read the ROM: " + e.getMessage());
            }
            return;
        }
        if (DreamcastHandoff.isDreamcastImage(displayName)) {
            openDreamcastImage(uri, displayName);
            return;
        }
        toast("Unsupported file type. Supported: " + supportedCoreList());
    }

    private void openDreamcastImage(Uri uri, String displayName) {
        if (!DreamcastHandoff.isSelfContainedImage(displayName)) {
            toast("This .cue image needs companion tracks. Open its folder in Flycast.");
            return;
        }
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setComponent(new ComponentName(
                DreamcastHandoff.PACKAGE_NAME, DreamcastHandoff.ACTIVITY_CLASS));
        intent.setPackage(DreamcastHandoff.PACKAGE_NAME);
        intent.setDataAndType(uri, "application/octet-stream");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            toast("Install Flycast to open Dreamcast discs");
        } catch (SecurityException e) {
            toast("Flycast could not read the selected disc image");
        }
    }

    private void startEmulator(File rom) {
        Intent intent = new Intent(this, EmulatorActivity.class);
        intent.putExtra(EmulatorActivity.EXTRA_ROM_PATH, rom.getAbsolutePath());
        startActivity(intent);
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }
}
