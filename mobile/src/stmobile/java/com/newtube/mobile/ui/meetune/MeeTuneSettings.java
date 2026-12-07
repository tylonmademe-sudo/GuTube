package com.newtube.mobile.ui.meetune;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RectF;
import android.media.audiofx.AudioEffect;
import android.net.Uri;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.dynamicanimation.animation.FloatValueHolder;
import androidx.dynamicanimation.animation.SpringAnimation;
import androidx.dynamicanimation.animation.SpringForce;

import com.liskovsoft.smartyoutubetv2.tv.R;
import com.newtube.mobile.ui.common.AccentCard;
import com.newtube.mobile.ui.common.GlassChipTrack;
import com.newtube.mobile.ui.common.GlassSlider;
import com.newtube.mobile.ui.common.Haptics;
import com.newtube.mobile.ui.common.MobileSnackbar;
import com.newtube.mobile.ui.common.Motion;
import com.newtube.mobile.ui.common.NavLens;
import com.newtube.mobile.ui.settings.HeadphonePicker;
import com.newtube.mobile.ui.settings.MobileSettingsActivity;
import com.newtube.mobile.ui.settings.SettingsPageFragment;
import com.newtube.mobile.ui.settings.SettingsPages;
import com.newtube.mobile.ui.settings.SettingsRow;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * MEETUNE: GuTube Music's settings pages (Sound and playback, Equalizer, Streaming quality,
 * Canvas, History, Library on this phone, Downloads, Android Auto, Add-ons) rendered inside the
 * unified {@link MobileSettingsActivity} / {@link SettingsPages} tree.
 */
public final class MeeTuneSettings {
    private MeeTuneSettings() {
    }

    @NonNull
    public static SettingsPages.Page buildPage(@NonNull Context context, @NonNull String pageId) {
        switch (pageId) {
            case SettingsPages.MUSIC_EQUALIZER:
                return equalizer(context);
            case SettingsPages.MUSIC_STREAMING:
                return streaming(context);
            case SettingsPages.MUSIC_CANVAS:
                return canvas(context);
            case SettingsPages.MUSIC_HISTORY:
                return history(context);
            case SettingsPages.MUSIC_LIBRARY:
                return library(context);
            case SettingsPages.MUSIC_DOWNLOADS:
                return downloads(context);
            case SettingsPages.MUSIC_CAR:
                return car(context);
            case SettingsPages.MUSIC_ADD_ONS:
                return addOns(context);
            case SettingsPages.MUSIC_SOUND:
            default:
                return sound(context);
        }
    }

    public static void exportLibrary(@NonNull Activity activity, @NonNull Uri file) {
        MeeTune.run(activity, () -> {
            MeeTuneLibrary.export(activity, file);
            return true;
        }, (done, error) -> MobileSnackbar.show(activity,
                done != null ? R.string.meetune_exported : R.string.meetune_export_failed));
    }

    public static void importLibrary(@NonNull Activity activity, @NonNull Uri file) {
        MeeTune.run(activity, () -> MeeTuneLibrary.importFile(activity, file), (counts, error) ->
                MobileSnackbar.show(activity, counts != null
                        ? activity.getString(R.string.meetune_imported, counts[0], counts[1])
                        : activity.getString(R.string.meetune_import_failed)));
    }

    // ------------------------------------------------------------------------------ pages

    /** Sound, then Playback (crossfade, Automix, volume), then Karaoke when the phone can run it. */
    private static SettingsPages.Page sound(Context context) {
        List<SettingsRow> rows = new ArrayList<>();
        rows.add(SettingsRow.header(context.getString(R.string.meetune_eq_sound)));
        rows.add(SettingsRow.page(context.getString(R.string.meetune_eq), () -> eqSummary(context),
                SettingsPages.MUSIC_EQUALIZER));

        rows.add(SettingsRow.<Integer>choice(context.getString(R.string.meetune_spatial))
                .option(context.getString(R.string.mobile_menu_off),
                        context.getString(R.string.meetune_spatial_off_summary), 0)
                .option(context.getString(R.string.meetune_spatial_light),
                        context.getString(R.string.meetune_spatial_light_summary), 1)
                .option(context.getString(R.string.meetune_spatial_strong),
                        context.getString(R.string.meetune_spatial_strong_summary), 2)
                .option(context.getString(R.string.meetune_spatial_cinema),
                        context.getString(R.string.meetune_spatial_cinema_summary), 3)
                .option(context.getString(R.string.meetune_spatial_wide),
                        context.getString(R.string.meetune_spatial_wide_summary), 4)
                .bind(() -> MeeTuneSpatial.level(context), picked -> MeeTuneSpatial.setLevel(context, picked)));

        if (android.os.Build.VERSION.SDK_INT >= 33) {
            rows.add(SettingsRow.toggle(context.getString(R.string.meetune_head_tracking),
                    context.getString(MeeTuneSpatial.systemSpatializes(context, 48_000)
                            ? R.string.meetune_head_tracking_summary : R.string.meetune_head_tracking_summary_none),
                    () -> MeeTuneSpatial.headTracking(context), on -> MeeTuneSpatial.setHeadTracking(context, on)));
        }

        rows.add(SettingsRow.action(0, context.getString(R.string.mobile_settings_autoeq), () -> {
            String headphone = com.newtube.mobile.player.HeadphoneEq.name(context);
            return headphone.isEmpty() ? context.getString(R.string.mobile_settings_autoeq_summary) : headphone;
        }, page -> HeadphonePicker.show(page.requireActivity(), page::rebuild)));

        boolean bitPerfect = MeeTuneBitPerfect.supported();
        rows.add(SettingsRow.toggle(context.getString(R.string.meetune_bit_perfect),
                context.getString(bitPerfect ? R.string.meetune_bit_perfect_summary : R.string.meetune_bit_perfect_summary_none),
                () -> MeeTuneBitPerfect.isEnabled(context), on -> MeeTuneBitPerfect.setEnabled(context, on))
                .enabledWhen(() -> bitPerfect));

        rows.add(SettingsRow.toggle(context.getString(R.string.meetune_loudness),
                context.getString(R.string.meetune_loudness_summary),
                () -> MeeTune.loudness(context), on -> MeeTune.setLoudness(context, on)));

        rows.add(SettingsRow.header(context.getString(R.string.meetune_set_playback)));
        rows.add(SettingsRow.toggle(context.getString(R.string.meetune_smooth_switch),
                context.getString(R.string.meetune_smooth_switch_summary),
                () -> MeeTune.smoothSwitch(context), on -> MeeTune.setSmoothSwitch(context, on)));

        rows.add(SettingsRow.custom(context.getString(R.string.meetune_crossfade),
                (parent, page) -> buildCrossfadeCard(parent.getContext()))
                .summary(() -> {
                    int s = MeeTune.crossfadeSeconds(context);
                    return s == 0 ? context.getString(R.string.meetune_crossfade_off)
                            : context.getString(R.string.meetune_crossfade_seconds, s);
                }));
        rows.add(SettingsRow.note(context.getString(R.string.meetune_crossfade_note)));

        rows.add(SettingsRow.toggle(context.getString(R.string.meetune_automix),
                context.getString(R.string.meetune_automix_summary),
                () -> MeeTune.automix(context), on -> MeeTune.setAutomix(context, on)));

        rows.add(SettingsRow.custom(context.getString(R.string.meetune_volume),
                (parent, page) -> buildVolumeCard(parent.getContext()))
                .summary(() -> Math.round(MeeTune.volume(context) * 100) + "%"));
        rows.add(SettingsRow.note(context.getString(R.string.meetune_volume_note)));

        if (KaraokePack.abi(context) != null) {
            rows.add(SettingsRow.header(context.getString(R.string.meetune_karaoke_beta)));
            rows.add(SettingsRow.custom(context.getString(R.string.meetune_karaoke_model),
                    (parent, page) -> buildKaraokeCard(parent.getContext()))
                    .summary(() -> context.getString(R.string.meetune_karaoke_model_hint)));
            rows.add(SettingsRow.note(context.getString(R.string.meetune_karaoke_note)));
        }

        return new SettingsPages.Page(context.getString(R.string.meetune_set_sound_playback), rows);
    }

    /** A ceiling per network: Wi-Fi, and mobile data (any metered network, a hotspot too). */
    private static SettingsPages.Page streaming(Context context) {
        List<SettingsRow> rows = new ArrayList<>();
        rows.add(SettingsRow.<Integer>choice(context.getString(R.string.meetune_stream_wifi))
                .option(context.getString(R.string.meetune_stream_high),
                        context.getString(R.string.meetune_stream_high_summary), MeeTune.STREAM_HIGH)
                .option(context.getString(R.string.meetune_stream_normal),
                        context.getString(R.string.meetune_stream_normal_summary), MeeTune.STREAM_NORMAL)
                .option(context.getString(R.string.meetune_stream_low),
                        context.getString(R.string.meetune_stream_low_summary), MeeTune.STREAM_LOW)
                .bind(() -> MeeTune.streamQuality(context), picked -> {
                    MeeTune.setStreamQuality(context, picked);
                    com.newtube.mobile.ui.playback.MiniPlayerBridge.applyMusicQuality();
                }));

        rows.add(SettingsRow.<Integer>choice(context.getString(R.string.meetune_stream_mobile))
                .option(context.getString(R.string.meetune_stream_high),
                        context.getString(R.string.meetune_stream_high_summary), MeeTune.STREAM_HIGH)
                .option(context.getString(R.string.meetune_stream_normal),
                        context.getString(R.string.meetune_stream_normal_summary), MeeTune.STREAM_NORMAL)
                .option(context.getString(R.string.meetune_stream_low),
                        context.getString(R.string.meetune_stream_low_summary), MeeTune.STREAM_LOW)
                .bind(() -> MeeTune.mobileStreamQuality(context), picked -> {
                    MeeTune.setMobileStreamQuality(context, picked);
                    com.newtube.mobile.ui.playback.MiniPlayerBridge.applyMusicQuality();
                }));

        rows.add(SettingsRow.note(context.getString(R.string.meetune_stream_note)));
        return new SettingsPages.Page(context.getString(R.string.meetune_set_stream), rows);
    }

    /** Issue #305: History shared with YouTube Music (both ways) while signed in, or kept on the phone. */
    private static SettingsPages.Page history(Context context) {
        List<SettingsRow> rows = new ArrayList<>();
        rows.add(SettingsRow.toggle(context.getString(R.string.meetune_history_sync),
                context.getString(R.string.meetune_history_sync_summary),
                () -> MeeTune.historySync(context), on -> MeeTune.setHistorySync(context, on)));
        return new SettingsPages.Page(context.getString(R.string.meetune_history), rows);
    }

    /** The library on this phone (no account): out to a file and back. */
    private static SettingsPages.Page library(Context context) {
        List<SettingsRow> rows = new ArrayList<>();
        rows.add(SettingsRow.action(context.getString(R.string.meetune_export),
                context.getString(R.string.meetune_export_summary), page -> {
                    if (page.getActivity() instanceof MobileSettingsActivity) {
                        ((MobileSettingsActivity) page.getActivity()).exportMusicLibrary();
                    }
                }));
        rows.add(SettingsRow.action(context.getString(R.string.meetune_import),
                context.getString(R.string.meetune_import_summary), page -> {
                    if (page.getActivity() instanceof MobileSettingsActivity) {
                        ((MobileSettingsActivity) page.getActivity()).importMusicLibrary();
                    }
                }));
        rows.add(SettingsRow.note(context.getString(R.string.meetune_library_note)));
        return new SettingsPages.Page(context.getString(R.string.meetune_set_library), rows);
    }

    /** GuTube's download folder for music and its download qualities; a song's own default. */
    private static SettingsPages.Page downloads(Context context) {
        List<SettingsRow> rows = new ArrayList<>();
        if (com.newtube.mobile.downloads.DownloadFolder.isSupported()) {
            rows.add(SettingsRow.action(0, context.getString(R.string.mobile_download_folder_audio),
                    () -> com.newtube.mobile.downloads.DownloadFolder.label(context, true),
                    page -> {
                        android.app.Dialog dialog = com.newtube.mobile.downloads.DownloadFolder.showOptions(page.requireActivity(), true);
                        if (dialog != null) {
                            dialog.setOnDismissListener(d -> page.rebuild());
                            page.showDialog(dialog);
                        }
                    }));
        }
        rows.add(SettingsRow.<Integer>choice(context.getString(R.string.mobile_settings_download_quality))
                .option(context.getString(R.string.meetune_stream_high),
                        context.getString(R.string.meetune_download_high_summary),
                        com.newtube.mobile.downloads.AutoDownload.AUDIO)
                .option(context.getString(R.string.meetune_stream_low),
                        context.getString(R.string.meetune_download_low_summary),
                        com.newtube.mobile.downloads.DownloadPicker.AUDIO_LOW)
                .bind(() -> MeeTune.downloadQuality(context), picked -> MeeTune.setDownloadQuality(context, picked)));
        rows.add(SettingsRow.toggle(context.getString(R.string.meetune_download_lyrics),
                context.getString(R.string.meetune_download_lyrics_summary),
                () -> MeeTune.downloadLyrics(context), on -> MeeTune.setDownloadLyrics(context, on)));
        rows.add(SettingsRow.note(context.getString(R.string.meetune_downloads_note)));
        return new SettingsPages.Page(context.getString(R.string.header_downloads), rows);
    }

    /** Android Auto's own settings; where it's only the system stub (not set up), its Play Store page. */
    private static void openAndroidAuto(Activity activity) {
        String aa = "com.google.android.projection.gearhead";
        Intent[] tries = {
                new Intent(Intent.ACTION_APPLICATION_PREFERENCES).setPackage(aa),
                new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + aa)),
                new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=" + aa))};
        for (Intent intent : tries) {
            try {
                activity.startActivity(intent);
                return;
            } catch (android.content.ActivityNotFoundException ignored) {
            }
        }
    }

    /** MEETUBE(android auto, issue #253): how GuTube Music plays in the car. */
    private static SettingsPages.Page car(Context context) {
        List<SettingsRow> rows = new ArrayList<>();
        rows.add(SettingsRow.action(context.getString(R.string.meetune_car_show),
                context.getString(R.string.meetune_car_show_summary),
                page -> openAndroidAuto(page.requireActivity())));
        rows.add(SettingsRow.toggle(context.getString(R.string.meetune_car_autoplay),
                context.getString(R.string.meetune_car_autoplay_summary),
                () -> CarMusic.autoplay(context), on -> CarMusic.setAutoplay(context, on)));
        rows.add(SettingsRow.toggle(context.getString(R.string.meetune_car_lyrics),
                context.getString(R.string.meetune_car_lyrics_summary),
                () -> CarMusic.lyrics(context), on -> CarMusic.setLyrics(context, on)));
        rows.add(SettingsRow.note(context.getString(R.string.meetune_car_note)));
        return new SettingsPages.Page(context.getString(R.string.meetune_set_car), rows);
    }

    /** The player's canvas: its sources, and when music-video loops may be fetched (Spotify's is an add-on). */
    private static SettingsPages.Page canvas(Context context) {
        List<SettingsRow> rows = new ArrayList<>();
        rows.add(SettingsRow.toggle(context.getString(R.string.meetune_canvas_covers),
                context.getString(R.string.meetune_canvas_covers_summary),
                () -> MeeTuneCanvas.covers(context), on -> MeeTuneCanvas.setCovers(context, on)));
        boolean loops = MeeTuneCanvas.videoLoops(context);
        rows.add(SettingsRow.toggle(context.getString(R.string.meetune_canvas_video),
                context.getString(R.string.meetune_canvas_video_summary),
                () -> MeeTuneCanvas.videoLoops(context), on -> MeeTuneCanvas.setVideoLoops(context, on)));
        if (loops) {
            rows.add(SettingsRow.toggle(context.getString(R.string.meetune_canvas_mobile),
                    context.getString(R.string.meetune_canvas_mobile_summary),
                    () -> MeeTuneCanvas.loopsOnMobile(context), on -> MeeTuneCanvas.setLoopsOnMobile(context, on)));
            rows.add(SettingsRow.toggle(context.getString(R.string.meetune_canvas_light),
                    context.getString(R.string.meetune_canvas_light_summary),
                    () -> MeeTuneCanvas.lighter(context), on -> MeeTuneCanvas.setLighter(context, on)));
        }
        rows.add(SettingsRow.note(context.getString(R.string.meetune_canvas_note)));
        return new SettingsPages.Page(context.getString(R.string.meetune_set_canvas), rows);
    }

    /** Optional services and downloads for GuTube Music. */
    private static SettingsPages.Page addOns(Context context) {
        List<SettingsRow> rows = new ArrayList<>();
        rows.add(SettingsRow.action(0, context.getString(R.string.meetune_spotify),
                () -> context.getString(MeeTuneSpotify.signedIn() ? R.string.meetune_spotify_linked : R.string.meetune_spotify_not_linked),
                page -> {
                    if (MeeTuneSpotify.signedIn()) {
                        MeeTuneSpotify.signOut();
                        MeeTuneCanvas.setSpotifyFirst(context, false);
                        page.rebuild();
                    } else {
                        MeeTuneSpotify.signIn(page.requireActivity(), page::rebuild);
                    }
                }));

        rows.add(SettingsRow.toggle(context.getString(R.string.meetune_canvas_spotify),
                context.getString(R.string.meetune_canvas_spotify_summary),
                () -> MeeTuneCanvas.spotifyFirst(context) && MeeTuneSpotify.signedIn(),
                on -> {
                    if (!on) {
                        MeeTuneCanvas.setSpotifyFirst(context, false);
                    } else if (MeeTuneSpotify.signedIn()) {
                        MeeTuneCanvas.setSpotifyFirst(context, true);
                    } else {
                        Activity a = unwrapActivity(context);
                        if (a != null) {
                            MeeTuneSpotify.signIn(a, () -> {
                                MeeTuneCanvas.setSpotifyFirst(context, MeeTuneSpotify.signedIn());
                                a.runOnUiThread(() -> {
                                    if (a instanceof androidx.fragment.app.FragmentActivity) {
                                        androidx.fragment.app.Fragment f = ((androidx.fragment.app.FragmentActivity) a)
                                                .getSupportFragmentManager()
                                                .findFragmentById(R.id.settings_container);
                                        if (f instanceof SettingsPageFragment) {
                                            ((SettingsPageFragment) f).rebuild();
                                        }
                                    }
                                });
                            });
                        }
                    }
                }));

        rows.add(SettingsRow.action(context.getString(R.string.meetune_spotify_import),
                context.getString(R.string.meetune_spotify_import_summary),
                page -> MeeTuneLibrary.importSpotify(page.requireActivity())));
        rows.add(SettingsRow.note(context.getString(R.string.meetune_addons_note)));
        return new SettingsPages.Page(context.getString(R.string.meetune_set_addons), rows);
    }

    /** "Off", "Dynamic", or the Manual preset's name. */
    private static String eqSummary(Context context) {
        if (!MeeTuneEq.isEnabled(context)) {
            return context.getString(R.string.meetune_eq_off);
        }
        return MeeTuneEq.mode(context) == MeeTuneEq.DYNAMIC
                ? context.getString(R.string.meetune_eq_dynamic) : presetName(context);
    }

    private static String presetName(Context context) {
        int preset = MeeTuneEq.preset(context);
        String[] names = context.getResources().getStringArray(R.array.meetune_eq_presets);
        return preset >= 0 && preset < names.length ? names[preset] : context.getString(R.string.meetune_eq_custom);
    }

    private static SettingsPages.Page equalizer(Context context) {
        List<SettingsRow> rows = new ArrayList<>();
        rows.add(SettingsRow.toggle(context.getString(R.string.meetune_eq), null,
                () -> MeeTuneEq.isEnabled(context), on -> MeeTuneEq.setEnabled(context, on)));
        rows.add(SettingsRow.note(context.getString(R.string.meetune_eq_note)));

        rows.add(SettingsRow.custom(context.getString(R.string.meetune_eq_dynamic) + " / " + context.getString(R.string.meetune_eq_manual),
                (parent, page) -> buildModesControl(parent.getContext(), page)));

        if (MeeTuneEq.mode(context) == MeeTuneEq.DYNAMIC) {
            rows.add(SettingsRow.header(context.getString(R.string.meetune_eq_tone)));
            rows.add(SettingsRow.custom(context.getString(R.string.meetune_eq_tone),
                    (parent, page) -> buildToneCard(parent.getContext(), page))
                    .summary(() -> context.getString(MeeTuneEq.isFocused(context)
                            ? R.string.meetune_eq_focused : R.string.meetune_eq_broad)));
            rows.add(SettingsRow.note(context.getString(MeeTuneEq.isFocused(context)
                    ? R.string.meetune_eq_tone_note_focused : R.string.meetune_eq_tone_note_broad)));
        } else {
            rows.add(SettingsRow.custom(context.getString(R.string.meetune_eq_bands),
                    (parent, page) -> buildManualEqSection(parent.getContext()))
                    .summary(() -> presetName(context)));
            rows.add(SettingsRow.note(context.getString(R.string.meetune_eq_bands_note)));
        }

        rows.add(SettingsRow.header(context.getString(R.string.meetune_eq_balance)));
        rows.add(SettingsRow.custom(context.getString(R.string.meetune_eq_balance),
                (parent, page) -> buildBalanceCard(parent.getContext()))
                .summary(() -> String.format(Locale.US, "%.2f", MeeTuneEq.balance(context))));
        rows.add(SettingsRow.note(context.getString(R.string.meetune_eq_balance_note)));

        rows.add(SettingsRow.action(context.getString(R.string.meetune_eq_system),
                context.getString(R.string.meetune_eq_system_summary), page -> {
                    Activity a = page.requireActivity();
                    try {
                        a.startActivity(new Intent(AudioEffect.ACTION_DISPLAY_AUDIO_EFFECT_CONTROL_PANEL)
                                .putExtra(AudioEffect.EXTRA_PACKAGE_NAME, a.getPackageName())
                                .putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC));
                    } catch (RuntimeException e) {
                        MobileSnackbar.show(a, R.string.meetune_eq_system_none);
                    }
                }));
        rows.add(SettingsRow.note(context.getString(R.string.meetune_eq_system_note)));

        return new SettingsPages.Page(context.getString(R.string.meetune_eq), rows);
    }

    // ------------------------------------------------------------------------------ custom cards

    private static View buildKaraokeCard(Context context) {
        LinearLayout card = musicCard(context);
        LayoutInflater inflater = LayoutInflater.from(context);
        View item = inflater.inflate(R.layout.item_mobile_settings_row, card, false);
        ImageView iconView = item.findViewById(R.id.settings_row_icon);
        iconView.setImageResource(R.drawable.ic_mobile_mic);
        iconView.setVisibility(View.VISIBLE);
        ((TextView) item.findViewById(R.id.settings_row_title)).setText(R.string.meetune_karaoke_model);

        TextView hint = item.findViewById(R.id.settings_row_summary);
        hint.setText(R.string.meetune_karaoke_model_hint);
        hint.setVisibility(View.VISIBLE);

        TextView value = new TextView(context);
        LinearLayout labels = (LinearLayout) hint.getParent();
        value.setTextColor(hint.getTextColors());
        value.setTextSize(TypedValue.COMPLEX_UNIT_PX, hint.getTextSize());
        labels.addView(value, labels.indexOfChild(hint),
                new LinearLayout.LayoutParams((LinearLayout.LayoutParams) hint.getLayoutParams()));

        ImageView delete = item.findViewById(R.id.settings_row_chevron);
        delete.setImageResource(R.drawable.ic_menu_delete);
        delete.setContentDescription(context.getString(R.string.meetune_karaoke_delete_label));
        delete.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        delete.getLayoutParams().width = delete.getLayoutParams().height = dp(context, 48);
        int pad = dp(context, 14);
        delete.setPadding(pad, pad, pad, pad);
        delete.setOnClickListener(v -> Haptics.watch(
                new com.google.android.material.dialog.MaterialAlertDialogBuilder(context, R.style.MobileAlertDialog)
                        .setMessage(R.string.meetune_karaoke_delete_message)
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.mobile_comments_delete, (d, w) -> KaraokePack.WORKER.execute(() -> {
                            if (!KaraokePack.delete(context)) karaokeError(context, R.string.meetune_karaoke_delete_failed);
                        }))
                        .show()));

        item.setOnClickListener(v -> {
            Haptics.click(v);
            switch (KaraokePack.state(context)) {
                case NOT_DOWNLOADED:
                    Activity a = unwrapActivity(context);
                    if (a != null) {
                        MeeTuneSongMenu.downloadKaraoke(a, false);
                    }
                    break;
                case DOWNLOADING:
                    MobileSnackbar.show(context, R.string.meetune_karaoke_still_downloading);
                    break;
            }
        });
        card.addView(item);
        observeKaraoke(item, () -> refreshKaraokeValue(context, value, delete));
        return card;
    }

    private static void observeKaraoke(View target, Runnable refresh) {
        target.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View view) {
                KaraokePack.addListener(refresh);
                refresh.run();
            }

            @Override
            public void onViewDetachedFromWindow(View view) {
                KaraokePack.removeListener(refresh);
            }
        });
        if (target.isAttachedToWindow()) {
            KaraokePack.addListener(refresh);
            refresh.run();
        }
    }

    private static void refreshKaraokeValue(Context context, TextView value, View delete) {
        KaraokePack.State state = KaraokePack.state(context);
        delete.setVisibility(state == KaraokePack.State.READY ? View.VISIBLE : View.GONE);
        switch (state) {
            case DOWNLOADING:
                value.setText(context.getString(R.string.meetune_downloading, KaraokePack.percent()));
                break;
            case READY:
                value.setText(R.string.meetune_karaoke_downloaded);
                break;
            case NOT_DOWNLOADED:
                value.setText(context.getString(R.string.meetune_karaoke_not_downloaded,
                        MeeTuneSongMenu.karaokeMb(context)));
                break;
        }
    }

    @Nullable
    private static Activity unwrapActivity(Context context) {
        Context c = context;
        while (c instanceof android.content.ContextWrapper) {
            if (c instanceof Activity) return (Activity) c;
            c = ((android.content.ContextWrapper) c).getBaseContext();
        }
        return c instanceof Activity ? (Activity) c : null;
    }

    private static void karaokeError(Context context, int error) {
        Activity a = unwrapActivity(context);
        if (a != null) {
            a.runOnUiThread(() -> {
                if (a.isFinishing() || a.isDestroyed()) return;
                MobileSnackbar.show(a, error);
            });
        }
    }

    private static View buildModesControl(Context context, com.newtube.mobile.ui.settings.SettingsAdapter.Listener page) {
        FrameLayout frame = new FrameLayout(context);
        frame.setPadding(dp(context, 14), dp(context, 8), dp(context, 14), dp(context, 8));
        frame.setClipToPadding(false);
        GlassChipTrack track = new GlassChipTrack(context);
        track.setGlassSource(null);
        track.setChips(Arrays.asList(context.getString(R.string.meetune_eq_dynamic),
                context.getString(R.string.meetune_eq_manual)));
        track.setSelected(MeeTuneEq.mode(context));
        track.setOnPicked(index -> {
            if (index == MeeTuneEq.mode(context)) {
                return;
            }
            Haptics.click(track);
            MeeTuneEq.setMode(context, index);
            track.postDelayed(() -> {
                if (page instanceof SettingsPageFragment) {
                    ((SettingsPageFragment) page).rebuild();
                }
            }, 240);
        });
        frame.addView(track, new FrameLayout.LayoutParams(dp(context, 240), dp(context, 38), Gravity.CENTER_HORIZONTAL));
        return frame;
    }

    private static View buildToneCard(Context context, com.newtube.mobile.ui.settings.SettingsAdapter.Listener page) {
        LinearLayout card = musicCard(context);
        card.setPadding(0, 0, 0, 0);
        TonePad pad = new TonePad(context);
        LinearLayout.LayoutParams padParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 270));
        padParams.setMargins(dp(context, 16), dp(context, 16), dp(context, 16), 0);
        card.addView(pad, padParams);

        TextView readout = text(context, 15, R.color.mobile_color_on_surface);
        readout.setGravity(Gravity.CENTER);
        readout.setPadding(0, dp(context, 6), 0, dp(context, 14));
        card.addView(readout);
        Runnable show = () -> {
            readout.setText(context.getString(R.string.meetune_eq_tone_readout, signed(pad.mX), signed(pad.mY)));
            pad.setContentDescription(context.getString(R.string.meetune_eq_tone_desc, signed(pad.mX), signed(pad.mY)));
        };
        pad.set(MeeTuneEq.toneX(context), MeeTuneEq.toneY(context));
        show.run();
        pad.mMoved = () -> {
            MeeTuneEq.setTone(context, pad.mX, pad.mY);
            show.run();
        };

        boolean focused = MeeTuneEq.isFocused(context);
        int[] labels = {R.string.meetune_eq_broad, R.string.meetune_eq_focused};
        for (int i = 0; i < 2; i++) {
            card.addView(divider(context));
            boolean value = i == 1;
            LinearLayout option = new LinearLayout(context);
            option.setGravity(Gravity.CENTER_VERTICAL);
            option.setMinimumHeight(dp(context, 54));
            option.setPadding(dp(context, 20), 0, dp(context, 20), 0);
            option.setBackgroundResource(selectable(context));
            TextView label = text(context, 16, R.color.mobile_color_on_surface);
            label.setText(labels[i]);
            option.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            ImageView check = new ImageView(context);
            check.setImageResource(R.drawable.ic_mobile_check);
            check.setImageTintList(ContextCompat.getColorStateList(context, R.color.mobile_color_on_surface));
            check.setVisibility(value == focused ? View.VISIBLE : View.INVISIBLE);
            option.addView(check, new LinearLayout.LayoutParams(dp(context, 22), dp(context, 22)));
            option.setOnClickListener(v -> {
                if (MeeTuneEq.isFocused(context) == value) {
                    return;
                }
                Haptics.click(v);
                MeeTuneEq.setFocused(context, value);
                if (page instanceof SettingsPageFragment) {
                    ((SettingsPageFragment) page).rebuild();
                }
            });
            card.addView(option);
        }
        return card;
    }

    private static View buildManualEqSection(Context context) {
        LinearLayout container = new LinearLayout(context);
        container.setOrientation(LinearLayout.VERTICAL);
        LayoutInflater inflater = LayoutInflater.from(context);

        TextView presetHeader = (TextView) inflater.inflate(R.layout.item_mobile_settings_header, container, false);
        presetHeader.setText(R.string.meetune_eq_preset);
        container.addView(presetHeader);

        String[] names = context.getResources().getStringArray(R.array.meetune_eq_presets);
        List<String> labels = new ArrayList<>(Arrays.asList(names));
        labels.add(context.getString(R.string.meetune_eq_custom));
        FrameLayout frame = new FrameLayout(context);
        frame.setPadding(dp(context, 14), dp(context, 4), dp(context, 14), dp(context, 8));
        frame.setClipToPadding(false);
        GlassChipTrack presets = new GlassChipTrack(context);
        presets.setGlassSource(null);
        presets.setChips(labels);
        int preset = MeeTuneEq.preset(context);
        presets.setSelected(preset == MeeTuneEq.CUSTOM ? names.length : preset);
        frame.addView(presets, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 44)));
        container.addView(frame);

        TextView bandsHeader = (TextView) inflater.inflate(R.layout.item_mobile_settings_header, container, false);
        bandsHeader.setText(R.string.meetune_eq_bands);
        container.addView(bandsHeader);

        LinearLayout card = musicCard(context);
        card.setPadding(0, 0, 0, 0);
        BandSliders sliders = new BandSliders(context, MeeTuneEq.bands(context));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(context, 270));
        params.setMargins(dp(context, 8), dp(context, 12), dp(context, 8), dp(context, 8));
        card.addView(sliders, params);
        sliders.mChanged = done -> {
            MeeTuneEq.setBands(context, sliders.mGains);
            if (done) {
                presets.setSelected(MeeTuneEq.PRESETS.length);
            }
        };

        presets.setOnPicked(index -> {
            Haptics.click(presets);
            if (index < names.length) {
                MeeTuneEq.setPreset(context, index);
            } else {
                MeeTuneEq.setBands(context, MeeTuneEq.bands(context));
            }
            sliders.show(MeeTuneEq.bands(context));
        });

        card.addView(divider(context));
        TextView reset = text(context, 16, R.color.mobile_color_on_surface);
        reset.setText(R.string.meetune_eq_reset);
        reset.setGravity(Gravity.CENTER);
        reset.setMinHeight(dp(context, 54));
        reset.setBackgroundResource(selectable(context));
        reset.setOnClickListener(v -> {
            Haptics.click(v);
            MeeTuneEq.setPreset(context, 0);
            presets.setSelected(0);
            sliders.show(MeeTuneEq.bands(context));
        });
        card.addView(reset);
        container.addView(card);
        return container;
    }

    /** MEETUNE: Crossfade, Off (gapless: each song plays to its end) to 12 s, on a slider. */
    private static View buildCrossfadeCard(Context context) {
        LinearLayout card = musicCard(context);
        int pad = dp(context, 16);
        card.setPadding(pad, pad, pad, pad);
        LinearLayout top = new LinearLayout(context);
        top.setPadding(dp(context, 8), 0, dp(context, 8), 0);
        TextView title = text(context, 17, R.color.mobile_color_on_surface);
        title.setText(R.string.meetune_crossfade);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView value = text(context, 17, R.color.mobile_color_on_surface_secondary);
        top.addView(value);
        card.addView(top);
        CrossfadeFace face = new CrossfadeFace(context);
        LinearLayout.LayoutParams faceParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        faceParams.setMargins(dp(context, 8), dp(context, 12), dp(context, 8), 0);
        card.addView(face, faceParams);
        GlassSlider slider = new GlassSlider(context);
        slider.setMax(12);
        slider.setProgress(MeeTune.crossfadeSeconds(context));
        slider.setContentDescription(context.getString(R.string.meetune_crossfade));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(context, 6);
        card.addView(slider, params);
        Runnable show = () -> value.setText(slider.getProgress() == 0
                ? context.getString(R.string.meetune_crossfade_off)
                : context.getString(R.string.meetune_crossfade_seconds, slider.getProgress()));
        show.run();
        face.set(slider.getProgress(), false);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (!fromUser) return;
                Haptics.tick(s);
                show.run();
                face.set(progress, true);
                MeeTune.setCrossfadeSeconds(context, progress);
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                face.release();
            }
        });
        return card;
    }

    /** MEETUNE(issue #272): songs' own volume, 10% to 200%; over 100% the volume boost. */
    private static View buildVolumeCard(Context context) {
        LinearLayout card = musicCard(context);
        int pad = dp(context, 16);
        card.setPadding(pad, pad, pad, pad);
        LinearLayout top = new LinearLayout(context);
        top.setPadding(dp(context, 8), 0, dp(context, 8), 0);
        TextView title = text(context, 17, R.color.mobile_color_on_surface);
        title.setText(R.string.meetune_volume);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        com.newtube.mobile.ui.common.VolumeFace face = com.newtube.mobile.ui.common.VolumeFace.create(context);
        top.addView(face);
        TextView value = text(context, 17, R.color.mobile_color_on_surface_secondary);
        top.addView(value);
        top.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(top);
        GlassSlider slider = new GlassSlider(context);
        slider.setMax(38); // (p + 2) * 5 percent: 10..200
        slider.setProgress(Math.max(0, Math.min(38, Math.round(MeeTune.volume(context) * 20) - 2)));
        slider.setContentDescription(context.getString(R.string.meetune_volume));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(context, 6);
        card.addView(slider, params);
        Runnable show = () -> value.setText((slider.getProgress() + 2) * 5 + "%");
        show.run();
        face.set((slider.getProgress() + 2) * 5, false);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (!fromUser) return;
                Haptics.tick(s);
                show.run();
                face.set((progress + 2) * 5, true);
                float volume = (progress + 2) * 0.05f;
                MeeTune.setVolume(context, volume);
                if (MeeTune.isMusic(com.newtube.mobile.ui.playback.MiniPlayerBridge.getVideo())) {
                    com.newtube.mobile.player.AudioEffects.applyPlayerVolume(volume);
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
                face.release();
            }
        });
        return card;
    }

    private static View buildBalanceCard(Context context) {
        LinearLayout card = musicCard(context);
        int pad = dp(context, 16);
        card.setPadding(pad, pad, pad, pad);
        LinearLayout labels = new LinearLayout(context);
        labels.setPadding(dp(context, 8), 0, dp(context, 8), 0);
        TextView left = text(context, 17, R.color.mobile_color_on_surface);
        left.setText(R.string.meetune_eq_left);
        TextView value = text(context, 17, R.color.mobile_color_on_surface_secondary);
        value.setGravity(Gravity.CENTER);
        TextView right = text(context, 17, R.color.mobile_color_on_surface);
        right.setText(R.string.meetune_eq_right);
        labels.addView(left);
        labels.addView(value, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        labels.addView(right);
        card.addView(labels);

        GlassSlider slider = new GlassSlider(context);
        slider.setMax(200);
        slider.setProgress(Math.round((MeeTuneEq.balance(context) + 1) * 100));
        slider.setContentDescription(context.getString(R.string.meetune_eq_balance));
        LinearLayout.LayoutParams sliderParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        sliderParams.topMargin = dp(context, 6);
        card.addView(slider, sliderParams);
        Runnable show = () -> value.setText(String.format(Locale.US, "%.2f", (slider.getProgress() - 100) / 100f));
        show.run();
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar s, int progress, boolean fromUser) {
                if (!fromUser) {
                    return;
                }
                if (progress != 100 && Math.abs(progress - 100) <= 3) {
                    s.setProgress(100);
                    Haptics.tick(s);
                }
                show.run();
                MeeTuneEq.setBalance(context, (s.getProgress() - 100) / 100f);
            }

            @Override
            public void onStartTrackingTouch(SeekBar s) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar s) {
            }
        });
        return card;
    }

    // ------------------------------------------------------------------------------ helpers

    private static LinearLayout musicCard(Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(new AccentCard(context));
        card.setPadding(0, dp(context, 6), 0, dp(context, 6));
        card.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(context, 20));
            }
        });
        card.setClipToOutline(true);
        FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.setMargins(dp(context, 14), dp(context, 6), dp(context, 14), dp(context, 6));
        card.setLayoutParams(params);
        return card;
    }

    private static View divider(Context context) {
        View line = new View(context);
        line.setBackgroundColor(ContextCompat.getColor(context, R.color.mobile_color_divider));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.max(1, dp(context, 1) / 2));
        params.setMarginStart(dp(context, 20));
        line.setLayoutParams(params);
        return line;
    }

    private static TextView text(Context context, int sp, int color) {
        TextView text = new TextView(context);
        text.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        text.setTextColor(ContextCompat.getColor(context, color));
        return text;
    }

    private static int selectable(Context context) {
        TypedValue value = new TypedValue();
        context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true);
        return value.resourceId;
    }

    private static int dp(Context context, float dp) {
        return Math.round(dp * context.getResources().getDisplayMetrics().density);
    }

    private static String signed(int value) {
        return value > 0 ? "+" + value : String.valueOf(value);
    }

    private static String signed(float db) {
        String number = db == Math.round(db) ? String.valueOf(Math.round(db)) : String.format(Locale.US, "%.1f", db);
        return db > 0 ? "+" + number : number;
    }

    private static int ink(Context context, int color, int alpha) {
        return (ContextCompat.getColor(context, color) & 0x00FFFFFF) | (alpha << 24);
    }

    /**
     * A round glass knob, drawn as MeeTube's sliders draw theirs: white with a soft shadow at rest;
     * held ({@code lift} 1), a clear lens with a bright rim and a glint, what's under it showing through.
     */
    private static void glassKnob(Canvas canvas, Paint paint, Paint shadow, RectF oval, float cx, float cy,
                                  float radius, float lift, float dp) {
        float glass = Math.max(0f, Math.min(1f, lift));
        shadow.setStyle(Paint.Style.FILL);
        shadow.setColor(Color.TRANSPARENT);
        shadow.setShadowLayer((3 + 5 * glass) * dp, 0, (1 + 2 * glass) * dp,
                Color.argb(Math.round(255 * (0.18f + 0.08f * glass)), 0, 0, 0));
        canvas.drawCircle(cx, cy, radius, shadow);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(Color.argb(Math.round(255 - 215 * glass), 255, 255, 255));
        canvas.drawCircle(cx, cy, radius, paint);
        if (glass > 0f) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(0.9f * dp);
            paint.setColor(Color.argb(Math.round(235 * glass), 255, 255, 255));
            canvas.drawCircle(cx, cy, radius, paint);
            paint.setStrokeWidth(1.6f * dp);
            paint.setColor(Color.argb(Math.round(110 * glass), 255, 255, 255));
            oval.set(cx - radius + 3 * dp, cy - radius + 3 * dp, cx + radius - 3 * dp, cy + radius - 3 * dp);
            canvas.drawArc(oval, 200, 80, false, paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    /** The knob lifting into glass under a finger (to 1) and settling back to white (to 0). */
    private static ValueAnimator lift(float from, float to, ValueAnimator.AnimatorUpdateListener update) {
        ValueAnimator animator = ValueAnimator.ofFloat(from, to).setDuration(to > from ? 220 : 260);
        animator.setInterpolator(to > from ? new android.view.animation.OvershootInterpolator(1.6f) : Motion.STANDARD_DECELERATE);
        animator.addUpdateListener(update);
        animator.start();
        return animator;
    }

    // ------------------------------------------------------------------------------ views

    /**
     * Dynamic's pad: a grid of dots, -5..5 each way, the centre row and column a shade brighter, and a
     * round puck that follows the finger and settles on the nearest dot. A tick per dot crossed.
     */
    private static final class TonePad extends View {
        private static final int DOTS = MeeTuneEq.TONE_STEPS * 2 + 1;
        int mX;
        int mY;
        Runnable mMoved;
        private float mPuckX = Float.NaN;
        private float mPuckY = Float.NaN;
        private final Paint mDot = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mPuck = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mOval = new RectF();
        private final int mFaint;
        private final int mStrong;
        private final float mDp;
        private ValueAnimator mSettle;
        private ValueAnimator mLiftAnimator;
        private float mLift;

        TonePad(Context context) {
            super(context);
            mDp = context.getResources().getDisplayMetrics().density;
            mFaint = ink(context, R.color.mobile_color_on_surface, 0x40);
            mStrong = ink(context, R.color.mobile_color_on_surface, 0x99);
            setFocusable(true);
        }

        private void lift(float to) {
            if (mLiftAnimator != null) {
                mLiftAnimator.cancel();
            }
            mLiftAnimator = MeeTuneSettings.lift(mLift, to, a -> {
                mLift = (float) a.getAnimatedValue();
                invalidate();
            });
        }

        void set(int x, int y) {
            mX = x;
            mY = y;
            mPuckX = Float.NaN;
            invalidate();
        }

        /** Room round the grid for the knob at its biggest, shadow and all: it never meets the edge. */
        private float inset() {
            return 32 * mDp;
        }

        private float cellX() {
            return (getWidth() - 2 * inset()) / (DOTS - 1);
        }

        private float cellY() {
            return (getHeight() - 2 * inset()) / (DOTS - 1);
        }

        private float dotX(int step) {
            return inset() + (step + MeeTuneEq.TONE_STEPS) * cellX();
        }

        private float dotY(int step) {
            return inset() + (MeeTuneEq.TONE_STEPS - step) * cellY(); // up is +
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            for (int x = -MeeTuneEq.TONE_STEPS; x <= MeeTuneEq.TONE_STEPS; x++) {
                for (int y = -MeeTuneEq.TONE_STEPS; y <= MeeTuneEq.TONE_STEPS; y++) {
                    mDot.setColor(x == 0 || y == 0 ? mStrong : mFaint);
                    canvas.drawCircle(dotX(x), dotY(y), 2.2f * mDp, mDot);
                }
            }
            float px = Float.isNaN(mPuckX) ? dotX(mX) : mPuckX;
            float py = Float.isNaN(mPuckY) ? dotY(mY) : mPuckY;
            glassKnob(canvas, mPuck, mShadow, mOval, px, py, (16 + 6 * mLift) * mDp, mLift, mDp);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    if (mSettle != null) {
                        mSettle.cancel();
                    }
                    lift(1f);
                    // fall through
                case MotionEvent.ACTION_MOVE: {
                    mPuckX = Math.max(inset(), Math.min(getWidth() - inset(), event.getX()));
                    mPuckY = Math.max(inset(), Math.min(getHeight() - inset(), event.getY()));
                    int x = Math.round((mPuckX - inset()) / cellX()) - MeeTuneEq.TONE_STEPS;
                    int y = MeeTuneEq.TONE_STEPS - Math.round((mPuckY - inset()) / cellY());
                    if (x != mX || y != mY) {
                        mX = x;
                        mY = y;
                        Haptics.tick(this);
                        if (mMoved != null) {
                            mMoved.run();
                        }
                    }
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    lift(0f);
                    settle();
                    return true;
                default:
                    return true;
            }
        }

        /** The puck glides onto its dot. */
        private void settle() {
            float fromX = mPuckX;
            float fromY = mPuckY;
            if (Float.isNaN(fromX)) {
                return;
            }
            mSettle = ValueAnimator.ofFloat(0f, 1f).setDuration(180);
            mSettle.setInterpolator(Motion.STANDARD_DECELERATE);
            mSettle.addUpdateListener(a -> {
                float f = (float) a.getAnimatedValue();
                mPuckX = fromX + (dotX(mX) - fromX) * f;
                mPuckY = fromY + (dotY(mY) - fromY) * f;
                if (f >= 1f) {
                    mPuckX = Float.NaN;
                    mPuckY = Float.NaN;
                }
                invalidate();
            });
            mSettle.start();
        }
    }

    /** Manual's seven bands as upright sliders: the gain above each, its frequency below. */
    private static final class BandSliders extends View {
        interface Changed {
            void changed(boolean done);
        }

        final float[] mGains;
        Changed mChanged;
        private int mBand = -1;
        private final Paint mTrack = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mKnob = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mShadow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mOval = new RectF();
        /** The band whose knob is lifted into glass (it settles back after the finger leaves). */
        private int mLiftBand = -1;
        private float mLift;
        private ValueAnimator mLiftAnimator;
        private final Paint mText = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int mPrimary;
        private final int mSecondary;
        private final float mDp;

        BandSliders(Context context, float[] gains) {
            super(context);
            mGains = gains;
            mDp = context.getResources().getDisplayMetrics().density;
            mPrimary = ContextCompat.getColor(context, R.color.mobile_color_on_surface);
            mSecondary = ContextCompat.getColor(context, R.color.mobile_color_on_surface_secondary);
            mTrack.setColor(ink(context, R.color.mobile_color_on_surface, 0x26));
            mTrack.setStrokeCap(Paint.Cap.ROUND);
            mTrack.setStrokeWidth(5 * mDp);
            mFill.setColor(mPrimary);
            mFill.setStrokeCap(Paint.Cap.ROUND);
            mFill.setStrokeWidth(5 * mDp);
            mText.setTextAlign(Paint.Align.CENTER);
            mText.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13, context.getResources().getDisplayMetrics()));
            describe();
        }

        /** New gains (a preset picked): the knobs jump there. */
        void show(float[] gains) {
            System.arraycopy(gains, 0, mGains, 0, mGains.length);
            describe();
            invalidate();
        }

        private float top() {
            return 44 * mDp;
        }

        private float bottom() {
            return getHeight() - 44 * mDp;
        }

        private void lift(float to) {
            if (mLiftAnimator != null) {
                mLiftAnimator.cancel();
            }
            mLiftAnimator = MeeTuneSettings.lift(mLift, to, a -> {
                mLift = (float) a.getAnimatedValue();
                invalidate();
            });
        }

        private float zero() {
            return (top() + bottom()) / 2;
        }

        private float y(float db) {
            return zero() - db / MeeTuneEq.MAX_DB * (bottom() - top()) / 2;
        }

        private float x(int band) {
            return getWidth() * (band + 0.5f) / mGains.length;
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            for (int i = 0; i < mGains.length; i++) {
                float x = x(i);
                canvas.drawLine(x, top(), x, bottom(), mTrack);
                float knob = y(mGains[i]);
                if (mGains[i] != 0) {
                    canvas.drawLine(x, zero(), x, knob, mFill);
                }
                float lift = i == mLiftBand ? mLift : 0f;
                glassKnob(canvas, mKnob, mShadow, mOval, x, knob, (12 + 4 * lift) * mDp, lift, mDp);
                boolean set = mGains[i] != 0;
                mText.setColor(set ? mPrimary : mSecondary);
                mText.setTypeface(set ? com.newtube.mobile.ui.common.AppFont.bold(getContext()) : com.newtube.mobile.ui.common.AppFont.regular(getContext()));
                canvas.drawText(signed(mGains[i]), x, top() - 18 * mDp, mText);
                mText.setColor(mSecondary);
                mText.setTypeface(com.newtube.mobile.ui.common.AppFont.regular(getContext()));
                canvas.drawText(MeeTuneEq.LABELS[i], x, bottom() + 30 * mDp, mText);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    getParent().requestDisallowInterceptTouchEvent(true);
                    mBand = Math.max(0, Math.min(mGains.length - 1, (int) (event.getX() / getWidth() * mGains.length)));
                    if (mLiftBand != mBand) {
                        mLift = 0f;
                    }
                    mLiftBand = mBand;
                    lift(1f);
                    // fall through
                case MotionEvent.ACTION_MOVE: {
                    if (mBand < 0) {
                        return true;
                    }
                    float db = (zero() - event.getY()) / ((bottom() - top()) / 2) * MeeTuneEq.MAX_DB;
                    db = Math.max(-MeeTuneEq.MAX_DB, Math.min(MeeTuneEq.MAX_DB, Math.round(db * 2) / 2f));
                    if (db != mGains[mBand]) {
                        if (Math.floor(db) != Math.floor(mGains[mBand])) {
                            Haptics.tick(this);
                        }
                        mGains[mBand] = db;
                        describe();
                        if (mChanged != null) {
                            mChanged.changed(false);
                        }
                    }
                    invalidate();
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (mBand >= 0) {
                        mBand = -1;
                        lift(0f);
                        if (mChanged != null) {
                            mChanged.changed(true);
                        }
                    }
                    return true;
                default:
                    return true;
            }
        }

        private void describe() {
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < mGains.length; i++) {
                text.append(MeeTuneEq.LABELS[i]).append(": ").append(signed(mGains[i])).append(" dB. ");
            }
            setContentDescription(text);
        }
    }

    /**
     * MEETUNE: the crossfade, drawn. Two songs as waveforms, the one ending in the theme's ink and
     * the next in the accent; over the crossfade the first fades out as the second fades in (equal
     * power, as the player blends them), a stretch that springs wider with the seconds (12 s: half
     * the width). Off, they meet edge to edge at a seam. While the slider is dragged both play.
     */
    private static final class CrossfadeFace extends View {
        private static final float MAX_SHARE = 0.5f;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int mInk;
        private final int mAccent;
        private final float mDp;
        private final boolean mMotion;
        private final FloatValueHolder mShare = new FloatValueHolder(0f);
        private final SpringAnimation mSpring;
        /** How much the bars play, 0..1, eased toward 1 while dragged and back to 0 after. */
        private float mEnergy;
        private boolean mPlaying;
        private boolean mRunning;
        private boolean mPlaced;

        CrossfadeFace(Context context) {
            super(context);
            mDp = context.getResources().getDisplayMetrics().density;
            mInk = ContextCompat.getColor(context, R.color.mobile_color_on_surface);
            TypedValue accent = new TypedValue();
            mAccent = context.getTheme().resolveAttribute(R.attr.gutubeAccent, accent, true) ? accent.data : mInk;
            mMotion = ValueAnimator.areAnimatorsEnabled() && !NavLens.lowEnd(context);
            mPaint.setStrokeCap(Paint.Cap.ROUND);
            mSpring = new SpringAnimation(mShare);
            mSpring.setSpring(new SpringForce(0f).setStiffness(SpringForce.STIFFNESS_LOW).setDampingRatio(0.55f));
            mSpring.setMinimumVisibleChange(0.001f);
            mSpring.addUpdateListener((a, value, velocity) -> invalidate());
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO); // the slider speaks the seconds
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(getDefaultSize(0, widthMeasureSpec), Math.round(56 * mDp));
        }

        /** The crossfade now, 0..12 s; {@code fromUser} springs there and plays, otherwise set at once. */
        void set(int seconds, boolean fromUser) {
            float share = seconds / 12f;
            if (!fromUser || !mPlaced || !mMotion) {
                mPlaced = true;
                mSpring.cancel();
                mShare.setValue(share);
                invalidate();
                return;
            }
            mSpring.animateToFinalPosition(share);
            mPlaying = true;
            if (!mRunning) {
                mRunning = true;
                postOnAnimation(mFrame);
            }
        }

        void release() {
            mPlaying = false;
        }

        private long mLastFrameNanos = 0L;
        private final Runnable mFrame = new Runnable() {
            @Override
            public void run() {
                long nowNs = android.os.SystemClock.elapsedRealtimeNanos();
                float frames60 = mLastFrameNanos == 0L ? 1f : Math.min(3f, Math.max(0.25f, (nowNs - mLastFrameNanos) / 16_666_667f));
                mLastFrameNanos = nowNs;
                float factor = 1f - (float) Math.pow(1f - 0.12f, frames60);
                mEnergy += ((mPlaying ? 1f : 0f) - mEnergy) * factor;
                invalidate();
                if ((mPlaying || mEnergy > 0.01f) && isAttachedToWindow()) {
                    postOnAnimation(this);
                } else {
                    mEnergy = 0f;
                    mLastFrameNanos = 0L;
                    mRunning = false;
                }
            }
        };

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            removeCallbacks(mFrame);
            mSpring.cancel();
            mRunning = false;
        }

        @Override
        protected void onDraw(@NonNull Canvas canvas) {
            float w = getWidth();
            float cy = getHeight() / 2f;
            float half = cy - 2 * mDp;
            float step = 5 * mDp;
            float overlap = w * MAX_SHARE * Math.max(0f, mShare.getValue());
            float start = (w - overlap) / 2f;
            float time = SystemClock.uptimeMillis() / 1000f;
            mPaint.setStrokeWidth(2.6f * mDp);
            int bars = (int) (w / step);
            for (int i = 0; i < bars; i++) {
                for (int song = 0; song < 2; song++) {
                    float x = (i + 0.25f + 0.5f * song) * step; // the two songs' bars interleave
                    float f = overlap < 1f ? (x < w / 2f ? 0f : 1f) : Math.max(0f, Math.min(1f, (x - start) / overlap));
                    float gain = (float) (song == 0 ? Math.cos(f * Math.PI / 2) : Math.sin(f * Math.PI / 2));
                    if (gain < 0.03f) continue;
                    // A music-like waveform: a slow phrase plus a fixed per-bar grain; dancing while dragged.
                    double grain = Math.abs(Math.sin(i * 12.9898 + song * 78.233) * 43758.5453) % 1;
                    float amp = (float) (0.42 + 0.3 * Math.sin(i * 0.33 + song * 2.1) + 0.28 * grain);
                    amp *= 1f - 0.4f * mEnergy + 0.4f * mEnergy * (float) (0.5 + 0.5 * Math.sin(time * 11 + i * 0.9 + song * 3));
                    float h = Math.max(1.3f * mDp, half * gain * amp);
                    mPaint.setColor(song == 0 ? mInk : mAccent);
                    mPaint.setAlpha(Math.round(255 * (0.3f + 0.7f * gain)));
                    canvas.drawLine(x, cy - h, x, cy + h, mPaint);
                }
            }
            float seam = 1f - Math.min(1f, overlap / (8 * mDp)); // Off: a seam where the songs meet
            if (seam > 0f) {
                mPaint.setStrokeWidth(1.2f * mDp);
                mPaint.setColor(mInk);
                mPaint.setAlpha(Math.round(120 * seam));
                canvas.drawLine(w / 2f, 0, w / 2f, getHeight(), mPaint);
            }
        }
    }
}
