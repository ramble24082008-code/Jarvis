package com.me.jarvis;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class NotifListener extends NotificationListenerService {
    static class Message {
        String app, sender, text;
        PendingIntent replyIntent;   // null if the app offers no direct reply
        RemoteInput[] inputs;
    }

    private static final List<String> APPS = Arrays.asList(
            "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "com.facebook.orca",
            "com.instagram.android", "com.google.android.gm", "com.microsoft.office.outlook",
            "com.google.android.apps.messaging", "com.android.mms", "com.discord",
            "com.snapchat.android", "org.thoughtcrime.securesms");

    // Remembers recent messages so an updated notification is not read twice
    private final Map<String, Boolean> seen = new LinkedHashMap<String, Boolean>() {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) { return size() > 100; }
    };

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        JarvisService service = JarvisService.instance;
        Notification n = sbn.getNotification();
        if (service == null || sbn.getPackageName().equals(getPackageName())) return;
        if ((n.flags & (Notification.FLAG_GROUP_SUMMARY | Notification.FLAG_ONGOING_EVENT)) != 0) return;

        Message m = new Message();
        if (n.actions != null) {
            for (Notification.Action a : n.actions) {
                if (a.getRemoteInputs() != null && a.getRemoteInputs().length > 0) {
                    m.replyIntent = a.actionIntent;
                    m.inputs = a.getRemoteInputs();
                    break;
                }
            }
        }
        boolean isMessage = Notification.CATEGORY_MESSAGE.equals(n.category)
                || Notification.CATEGORY_EMAIL.equals(n.category)
                || APPS.contains(sbn.getPackageName()) || m.replyIntent != null;
        if (!isMessage) return;

        Bundle extras = n.extras;
        CharSequence title = extras.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence text = extras.getCharSequence(Notification.EXTRA_TEXT);
        if (title == null || text == null) return;
        m.sender = title.toString();
        m.text = text.toString();
        try {
            m.app = getPackageManager().getApplicationLabel(
                    getPackageManager().getApplicationInfo(sbn.getPackageName(), 0)).toString();
        } catch (Exception e) {
            m.app = "an app";
        }
        if (seen.put(sbn.getKey() + m.sender + m.text, true) != null) return;
        service.onMessage(m);
    }
}
