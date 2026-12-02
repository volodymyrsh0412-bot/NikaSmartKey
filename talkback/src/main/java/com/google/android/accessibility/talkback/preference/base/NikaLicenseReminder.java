package com.google.android.accessibility.talkback.preference.base;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import com.google.android.accessibility.talkback.TalkBackService;
import com.google.android.accessibility.utils.Performance;
import com.google.android.accessibility.utils.output.FeedbackItem;
import com.google.android.accessibility.utils.output.SpeechController;

/** Nika SmartKey: the reminder every 15 minutes after the trial and the stop of a function that needs the key. */
public final class NikaLicenseReminder {
    private NikaLicenseReminder() { }

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static boolean started = false;

    /** Starts the count of the trial and the reminder; it is called when the service is connected. */
    public static void start(final TalkBackService service) {
        try {
            NikaLicense.touch(service);
        } catch (RuntimeException ignored) { }
        if (started) return;
        started = true;
        HANDLER.post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (NikaLicense.warnDue(service)) {
                        say(service, NikaLicense.spokenWarning(service), SpeechController.QUEUE_MODE_QUEUE);
                    }
                    if (NikaLicense.reminderDue(service)) {
                        say(service, NikaLicense.spokenReminder(service), SpeechController.QUEUE_MODE_QUEUE);
                        NikaLicense.notifyExpired(service, NikaLicenseActivity.class);
                    }
                } catch (RuntimeException ignored) { }
                HANDLER.postDelayed(this, 60000L);
            }
        });
    }

    /** True (and it says so) when the period is over: the function must not work. */
    public static boolean deny(Context context) {
        try {
            if (NikaLicense.allowed(context)) return false;
        } catch (RuntimeException e) {
            return false;
        }
        TalkBackService service = TalkBackService.getInstance();
        String text = NikaLicense.t(context, "blocked");
        if (service != null) {
            say(service, text, SpeechController.QUEUE_MODE_FLUSH_ALL);
        } else {
            Toast.makeText(context, text, Toast.LENGTH_LONG).show();
        }
        return true;
    }

    private static void say(TalkBackService service, String text, int mode) {
        try {
            service.getSpeechController().speak(
                    text,
                    mode,
                    FeedbackItem.FLAG_NO_HISTORY | FeedbackItem.FLAG_FORCE_FEEDBACK_ALL,
                    null,
                    Performance.EVENT_ID_UNTRACKED);
        } catch (RuntimeException ignored) { }
    }
}
