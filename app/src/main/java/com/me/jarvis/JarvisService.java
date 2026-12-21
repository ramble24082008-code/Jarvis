package com.me.jarvis;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.RemoteInput;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.android.RecognitionListener;
import org.vosk.android.SpeechService;
import org.vosk.android.StorageService;

import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.Locale;
import java.util.Scanner;

public class JarvisService extends Service implements RecognitionListener {
    static volatile JarvisService instance;

    private enum State { IDLE, COMMAND, ASK_REPLY, DICTATE, CONFIRM, THINKING }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ArrayDeque<NotifListener.Message> queue = new ArrayDeque<>();
    private State state = State.IDLE;
    private NotifListener.Message current;
    private String draft;
    private TextToSpeech tts;
    private SpeechService mic;
    private boolean speaking, ttsReady, destroyed;

    private final Runnable timeout = () -> { state = State.IDLE; next(); };

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (instance != null) return START_NOT_STICKY;
        instance = this;
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("jarvis", "Jarvis", NotificationManager.IMPORTANCE_LOW));
        Notification n = new Notification.Builder(this, "jarvis")
                .setContentTitle("Jarvis is listening")
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setOngoing(true).build();
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } else {
            startForeground(1, n);
        }

        tts = new TextToSpeech(this, status -> {
            if (status != TextToSpeech.SUCCESS) return;
            tts.setLanguage(Locale.UK);
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String id) { }
                @Override public void onDone(String id) { main.post(() -> spoken()); }
                @Override public void onError(String id) { main.post(() -> spoken()); }
            });
            ttsReady = true;
            loadModel();
        });
        return START_NOT_STICKY;
    }

    private void loadModel() {
        StorageService.unpack(this, "model-en-us", "model", (Model model) -> {
            if (destroyed) return;
            try {
                mic = new SpeechService(new Recognizer(model, 16000.0f), 16000.0f);
                mic.startListening(this);
                say("Jarvis is ready.");
            } catch (Exception e) {
                say("I could not start the microphone.");
            }
        }, error -> say("I could not load the speech model."));
    }

    private void say(String text) {
        if (!ttsReady || destroyed) return;
        speaking = true;
        main.removeCallbacks(timeout);
        if (mic != null) mic.setPause(true);
        String cut = text.length() > 1500 ? text.substring(0, 1500) : text;
        tts.speak(cut, TextToSpeech.QUEUE_FLUSH, null, "u" + System.nanoTime());
    }

    /** Called when Jarvis finishes a sentence: listen again. */
    private void spoken() {
        if (destroyed) return;
        speaking = false;
        if (mic != null) {
            mic.reset();
            mic.setPause(false);
        }
        if (state == State.IDLE) next();
        else if (state != State.THINKING) main.postDelayed(timeout, 15000);
    }

    void onMessage(NotifListener.Message m) {
        main.post(() -> {
            if (queue.size() < 10) queue.add(m);
            if (state == State.IDLE && !speaking) next();
        });
    }

    private void next() {
        if (speaking || destroyed || state != State.IDLE) return;
        current = queue.poll();
        if (current == null) return;
        String intro = current.sender + " messaged you on " + current.app + ". " + current.text + ". ";
        if (current.replyIntent != null) {
            state = State.ASK_REPLY;
            say(intro + "Do you want me to answer? Yes or no.");
        } else {
            say(intro);
        }
    }

    @Override
    public void onResult(String hypothesis) {
        if (speaking) return;
        String heard;
        try {
            heard = new JSONObject(hypothesis).optString("text").trim();
        } catch (Exception e) {
            return;
        }
        if (heard.isEmpty()) return;
        boolean yes = heard.matches(".*\\b(yes|yeah|yep|sure)\\b.*");
        boolean no = heard.matches(".*\\b(no|nope|cancel|stop)\\b.*");

        switch (state) {
            case IDLE:
                int at = heard.indexOf("jarvis");
                if (at < 0) return;
                String rest = heard.substring(at + "jarvis".length()).trim();
                if (rest.isEmpty()) {
                    state = State.COMMAND;
                    say("Yes?");
                } else {
                    command(rest);
                }
                break;
            case COMMAND:
                command(heard);
                break;
            case ASK_REPLY:
                if (no) finish("Okay.");
                else if (yes) { state = State.DICTATE; say("What should I say?"); }
                break;
            case DICTATE:
                draft = heard;
                state = State.CONFIRM;
                say("You said: " + draft + ". Should I send it?");
                break;
            case CONFIRM:
                if (no) finish("Okay, I will not send it.");
                else if (yes) finish(send() ? "Sent." : "I could not send it.");
                break;
            default:
                break;
        }
    }

    private void finish(String text) {
        state = State.IDLE;
        say(text);
    }

    private boolean send() {
        try {
            Intent i = new Intent();
            Bundle b = new Bundle();
            for (RemoteInput r : current.inputs) b.putCharSequence(r.getResultKey(), draft);
            RemoteInput.addResultsToIntent(current.inputs, i, b);
            current.replyIntent.send(this, 0, i);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void command(String text) {
        if (text.startsWith("open ")) openApp(text.substring(5));
        else ask(text);
    }

    private static String plain(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private void openApp(String spoken) {
        String wanted = plain(spoken);
        PackageManager pm = getPackageManager();
        Intent all = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        ResolveInfo best = null;
        String bestName = "";
        for (ResolveInfo app : pm.queryIntentActivities(all, 0)) {
            String name = app.loadLabel(pm).toString();
            String p = plain(name);
            if (p.isEmpty() || wanted.isEmpty()) continue;
            if (p.equals(wanted)) { best = app; bestName = name; break; }
            if (best == null && (p.contains(wanted) || wanted.contains(p) && p.length() > 3)) {
                best = app;
                bestName = name;
            }
        }
        if (best == null) { finish("I could not find " + spoken); return; }
        Intent launch = pm.getLaunchIntentForPackage(best.activityInfo.packageName);
        if (launch == null) { finish("I could not open " + bestName); return; }
        startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        finish("Opening " + bestName);
    }

    private void ask(String question) {
        SharedPreferences prefs = getSharedPreferences("jarvis", MODE_PRIVATE);
        String key = prefs.getString("key", "");
        String model = prefs.getString("model", "gemini-flash-latest");
        if (key.isEmpty()) { finish("Please add your API key in the Jarvis app."); return; }
        state = State.THINKING;
        new Thread(() -> {
            String answer;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(
                        "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent").openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.setRequestProperty("x-goog-api-key", key);
                JSONObject body = new JSONObject()
                        .put("system_instruction", parts("You are Jarvis, a polite voice assistant. "
                                + "Answer in one to three short spoken sentences with no formatting. "
                                + "The question comes from speech recognition and may contain mistakes."))
                        .put("contents", new JSONArray().put(parts(question).put("role", "user")));
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body.toString().getBytes("UTF-8"));
                }
                int code = c.getResponseCode();
                if (code != 200) {
                    answer = "The A I service returned error " + code;
                } else {
                    try (InputStream in = c.getInputStream(); Scanner s = new Scanner(in, "UTF-8")) {
                        JSONArray p = new JSONObject(s.useDelimiter("\\A").next())
                                .getJSONArray("candidates").getJSONObject(0)
                                .getJSONObject("content").getJSONArray("parts");
                        StringBuilder all = new StringBuilder();
                        for (int i = 0; i < p.length(); i++) all.append(p.getJSONObject(i).optString("text"));
                        answer = all.toString().replace("*", "");
                    }
                }
            } catch (Exception e) {
                answer = "I could not reach the A I service.";
            }
            String result = answer;
            main.post(() -> finish(result));
        }).start();
    }

    private static JSONObject parts(String text) throws org.json.JSONException {
        return new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", text)));
    }

    @Override public void onPartialResult(String hypothesis) { }
    @Override public void onFinalResult(String hypothesis) { }
    @Override public void onError(Exception e) { say("The microphone stopped."); }
    @Override public void onTimeout() { }
    @Override public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onDestroy() {
        destroyed = true;
        instance = null;
        main.removeCallbacksAndMessages(null);
        if (mic != null) { mic.stop(); mic.shutdown(); }
        if (tts != null) tts.shutdown();
        super.onDestroy();
    }
}
