package pl.nauka.polski100slow;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.speech.tts.TextToSpeech;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import java.util.Locale;

public class MainActivity extends Activity implements TextToSpeech.OnInitListener {

    private WebView webView;
    private TextToSpeech tts;
    private DictDatabase dictDb;
    private volatile boolean ttsReady = false;
    private volatile boolean polishAvailable = false;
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
        if (tts != null) {
            tts.stop();
            tts.shutdown();
            tts = null;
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
                if (!polishAvailable) {
                    configurePolishVoice();
                }
                float safeRate = (rate >= 0.4f && rate <= 1.6f) ? rate : 0.95f;
                tts.setSpeechRate(safeRate);
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "pl_" + System.currentTimeMillis());
            });
        }

        @JavascriptInterface
        public void stop() {
            runOnUiThread(() -> {
                if (tts != null) {
                    tts.stop();
                }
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
        public String getTrainerPool(String scope, int blockNum, int limit, String learnedIdsCsv) {
            return dictDb != null ? dictDb.getTrainerPool(scope, blockNum, limit, learnedIdsCsv) : "[]";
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
