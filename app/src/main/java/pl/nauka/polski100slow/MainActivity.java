package pl.nauka.polski100slow;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Locale;

public class MainActivity extends Activity implements TextToSpeech.OnInitListener {

    private static final int REQ_RECORD_AUDIO = 4001;

    private WebView webView;
    private TextToSpeech tts;
    private TextToSpeech ttsUa;
    private DictDatabase dictDb;
    private SpeechRecognizer speechRecognizer;
    private volatile boolean ttsReady = false;
    private volatile boolean polishAvailable = false;
    private volatile boolean ukrainianAvailable = false;
    private long lastBackPressMs = 0L;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        webView = findViewById(R.id.webView);
        webView.setBackgroundColor(Color.parseColor("#0F172A"));

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);

        dictDb = new DictDatabase(this);
        webView.addJavascriptInterface(new TtsBridge(), "AndroidTTS");
        webView.addJavascriptInterface(new DictBridge(), "AndroidDict");
        webView.addJavascriptInterface(new SpeechBridge(), "AndroidSpeech");
        webView.setWebChromeClient(new WebChromeClient());
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                notifyWebViewTtsStatus();
                if (dictDb != null && dictDb.isReady()) {
                    notifyWebViewDictReady(true);
                }
            }
        });

        tts = new TextToSpeech(this, this);
        ttsUa = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS && ttsUa != null) {
                int r = ttsUa.setLanguage(Locale.forLanguageTag("uk-UA"));
                if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    r = ttsUa.setLanguage(new Locale("uk"));
                }
                ukrainianAvailable = (r != TextToSpeech.LANG_MISSING_DATA
                        && r != TextToSpeech.LANG_NOT_SUPPORTED);
            }
        });

        new Thread(() -> {
            boolean ok = dictDb.initBlocking();
            notifyWebViewDictReady(ok);
        }, "DictDbInit").start();
        webView.loadUrl("file:///android_asset/index.html");
    }

    @Override
    public void onInit(int status) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true;
            configurePolishVoice();
        } else {
            ttsReady = false;
            polishAvailable = false;
        }
        notifyWebViewTtsStatus();
    }

    private void configurePolishVoice() {
        if (tts == null || !ttsReady) return;
        Locale plPL = Locale.forLanguageTag("pl-PL");
        int result = tts.setLanguage(plPL);
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            result = tts.setLanguage(new Locale("pl"));
        }
        polishAvailable = (result != TextToSpeech.LANG_MISSING_DATA
                && result != TextToSpeech.LANG_NOT_SUPPORTED);
    }

    private void notifyWebViewTtsStatus() {
        if (webView == null) return;
        final String js = "if(window.onAndroidTtsStatus){window.onAndroidTtsStatus("
                + ttsReady + "," + polishAvailable + ");}";
        webView.post(() -> webView.evaluateJavascript(js, null));
    }

    private void notifyWebViewDictReady(final boolean ready) {
        if (webView == null) return;
        final String js = "if(window.onAndroidDictReady){window.onAndroidDictReady(" + ready + ");}";
        webView.post(() -> webView.evaluateJavascript(js, null));
    }

    private void notifySpeechState(final String state, final String detail) {
        if (webView == null) return;
        final String js = "if(window.onAndroidSpeechState){window.onAndroidSpeechState("
                + JSONObject.quote(state) + "," + JSONObject.quote(detail == null ? "" : detail) + ");}";
        webView.post(() -> webView.evaluateJavascript(js, null));
    }

    private void notifySpeechResult(final String text, final boolean isFinal) {
        if (webView == null) return;
        final String js = "if(window.onAndroidSpeechResult){window.onAndroidSpeechResult("
                + JSONObject.quote(text == null ? "" : text) + "," + isFinal + ");}";
        webView.post(() -> webView.evaluateJavascript(js, null));
    }

    private void startPolishSpeechInternal() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            notifySpeechState("error", "Розпізнавання голосу недоступне на цьому пристрої");
            return;
        }
        if (tts != null) tts.stop();
        if (ttsUa != null) ttsUa.stop();

        if (speechRecognizer == null) {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
            speechRecognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle params) { notifySpeechState("listening", ""); }
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}
                @Override public void onEndOfSpeech() { notifySpeechState("processing", ""); }

                @Override
                public void onError(int error) {
                    String msg;
                    switch (error) {
                        case SpeechRecognizer.ERROR_NO_MATCH:
                        case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                            msg = "Не почуто мовлення — спробуй ще раз голосніше";
                            break;
                        case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                            msg = "Потрібен дозвіл на мікрофон";
                            break;
                        case SpeechRecognizer.ERROR_NETWORK:
                        case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                            msg = "Потрібен інтернет або офлайн-пакет польської (Google Speech)";
                            break;
                        default:
                            msg = "Помилка розпізнавання (" + error + ")";
                    }
                    notifySpeechState("error", msg);
                }

                @Override
                public void onResults(Bundle results) {
                    ArrayList<String> list = results != null
                            ? results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) : null;
                    String best = (list != null && !list.isEmpty()) ? list.get(0) : "";
                    notifySpeechResult(best, true);
                    notifySpeechState("idle", "");
                }

                @Override
                public void onPartialResults(Bundle partialResults) {
                    ArrayList<String> list = partialResults != null
                            ? partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) : null;
                    if (list != null && !list.isEmpty()) {
                        notifySpeechResult(list.get(0), false);
                    }
                }

                @Override public void onEvent(int eventType, Bundle params) {}
            });
        }

        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pl-PL");
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "pl-PL");
        intent.putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true);
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3);
        try {
            speechRecognizer.cancel();
            speechRecognizer.startListening(intent);
            notifySpeechState("listening", "");
        } catch (Exception e) {
            notifySpeechState("error", e.getMessage());
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RECORD_AUDIO) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                startPolishSpeechInternal();
            } else {
                notifySpeechState("denied", "Доступ до мікрофона відхилено");
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (ttsReady) {
            configurePolishVoice();
            notifyWebViewTtsStatus();
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        long now = System.currentTimeMillis();
        if (now - lastBackPressMs < 2000) {
            super.onBackPressed();
        } else {
            lastBackPressMs = now;
            Toast.makeText(this, "Натисніть «Назад» ще раз, щоб вийти", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onDestroy() {
        if (speechRecognizer != null) {
            try {
                speechRecognizer.cancel();
                speechRecognizer.destroy();
            } catch (Exception ignored) {}
            speechRecognizer = null;
        }
        if (tts != null) {
            tts.stop();
            tts.shutdown();
            tts = null;
        }
        if (ttsUa != null) {
            ttsUa.stop();
            ttsUa.shutdown();
            ttsUa = null;
        }
        if (dictDb != null) {
            dictDb.close();
            dictDb = null;
        }
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

    public class TtsBridge {

        @JavascriptInterface
        public void speak(final String text, final float rate) {
            runOnUiThread(() -> {
                if (tts == null || !ttsReady) {
                    Toast.makeText(MainActivity.this,
                            "Синтезатор мовлення ще завантажується...", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (ttsUa != null) ttsUa.stop();
                if (!polishAvailable) {
                    configurePolishVoice();
                }
                float safeRate = (rate >= 0.4f && rate <= 1.6f) ? rate : 0.95f;
                tts.setSpeechRate(safeRate);
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "pl_" + System.currentTimeMillis());
            });
        }

        @JavascriptInterface
        public void speakUA(final String text, final float rate) {
            runOnUiThread(() -> {
                if (ttsUa == null || !ukrainianAvailable) return;
                if (tts != null) tts.stop();
                float safeRate = (rate >= 0.5f && rate <= 1.6f) ? rate : 1.0f;
                ttsUa.setSpeechRate(safeRate);
                ttsUa.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ua_" + System.currentTimeMillis());
            });
        }

        @JavascriptInterface
        public boolean isUkrainianAvailable() {
            return ukrainianAvailable;
        }

        @JavascriptInterface
        public void stop() {
            runOnUiThread(() -> {
                if (tts != null) tts.stop();
                if (ttsUa != null) ttsUa.stop();
            });
        }

        @JavascriptInterface
        public boolean isReady() {
            return ttsReady;
        }

        @JavascriptInterface
        public boolean isPolishAvailable() {
            return polishAvailable;
        }

        @JavascriptInterface
        public void openTtsSettings() {
            runOnUiThread(() -> {
                try {
                    Intent installIntent = new Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA);
                    startActivity(installIntent);
                } catch (Exception e1) {
                    try {
                        Intent settingsIntent = new Intent("com.android.settings.TTS_SETTINGS");
                        settingsIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(settingsIntent);
                    } catch (Exception e2) {
                        Toast.makeText(MainActivity.this,
                                "Відкрийте: Налаштування → Синтез мовлення → Польська",
                                Toast.LENGTH_LONG).show();
                    }
                }
            });
        }
    }

    public class SpeechBridge {

        @JavascriptInterface
        public boolean isAvailable() {
            return SpeechRecognizer.isRecognitionAvailable(MainActivity.this);
        }

        @JavascriptInterface
        public void startListening() {
            runOnUiThread(() -> {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
                } else {
                    startPolishSpeechInternal();
                }
            });
        }

        @JavascriptInterface
        public void stopListening() {
            runOnUiThread(() -> {
                if (speechRecognizer != null) {
                    try {
                        speechRecognizer.stopListening();
                    } catch (Exception ignored) {}
                }
                notifySpeechState("idle", "");
            });
        }
    }

    public class DictBridge {

        @JavascriptInterface
        public boolean isReady() {
            return dictDb != null && dictDb.isReady();
        }

        @JavascriptInterface
        public String getInitError() {
            String err = dictDb != null ? dictDb.getInitError() : "dictDb is null";
            return err != null ? err : "";
        }

        @JavascriptInterface
        public String getStats() {
            return dictDb != null ? dictDb.getStats() : "{}";
        }

        @JavascriptInterface
        public String getPosCounts() {
            return dictDb != null ? dictDb.getPosCounts() : "{}";
        }

        @JavascriptInterface
        public String search(String query, String dir, String posFilter, int limit, int offset) {
            return dictDb != null ? dictDb.search(query, dir, posFilter, limit, offset) : "{\"items\":[],\"formMatches\":[]}";
        }

        @JavascriptInterface
        public String getWord(int id) {
            return dictDb != null ? dictDb.getWord(id) : "{}";
        }

        @JavascriptInterface
        public String getWordsByIds(String idsCsv) {
            return dictDb != null ? dictDb.getWordsByIds(idsCsv) : "[]";
        }

        @JavascriptInterface
        public String getFormsForEntry(int entryId) {
            return dictDb != null ? dictDb.getFormsForEntry(entryId) : "[]";
        }

        @JavascriptInterface
        public String getTrainerPool(String scope, int blockNum, int limit, String learnedIdsCsv) {
            return dictDb != null ? dictDb.getTrainerPool(scope, blockNum, limit, learnedIdsCsv) : "[]";
        }

        @JavascriptInterface
        public String getContextPool(String scope, int blockNum, int limit, String learnedIdsCsv) {
            return dictDb != null ? dictDb.getContextPool(scope, blockNum, limit, learnedIdsCsv) : "[]";
        }

        @JavascriptInterface
        public String getDistractors(int entryId, String pos, int tier, int count) {
            return dictDb != null ? dictDb.getDistractors(entryId, pos, tier, count) : "[]";
        }

        @JavascriptInterface
        public String getProgressSummary(String learnedIdsCsv) {
            return dictDb != null ? dictDb.getProgressSummary(learnedIdsCsv) : "{\"totalLearned\":0,\"byTier\":{},\"byPos\":{},\"byTierBlock\":{}}";
        }
    }
}
