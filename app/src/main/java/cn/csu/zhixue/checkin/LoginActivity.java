package cn.csu.zhixue.checkin;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

/** Interactive CAS sign-in is only used for setup or when the campus session expires. */
public final class LoginActivity extends Activity {
    private static final String LOGIN_URL = "https://zhxg.csu.edu.cn/znzhxgpt_h5/#/pages/login/entry";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private WebView webView;
    private TextView hint;
    private boolean saved;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        hint = new TextView(this);
        hint.setText("请在学校页面完成统一身份认证。登录成功后会自动返回。账号和密码只输入学校页面，本应用不读取密码。");
        hint.setTextSize(16);
        int padding = (int) (16 * getResources().getDisplayMetrics().density);
        hint.setPadding(padding, padding, padding, padding);
        layout.addView(hint);
        webView = new WebView(this);
        webView.getSettings().setJavaScriptEnabled(true);
        webView.getSettings().setDomStorageEnabled(true);
        CookieManager.getInstance().setAcceptCookie(true);
        webView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String host = uri.getHost();
                return !"https".equals(uri.getScheme()) || host == null
                        || !("csu.edu.cn".equals(host) || host.endsWith(".csu.edu.cn"));
            }

            @Override public void onPageFinished(WebView view, String url) {
                pollSession();
            }
        });
        layout.addView(webView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(layout);
        webView.loadUrl(LOGIN_URL);
        handler.postDelayed(this::pollSession, 1500);
    }

    private void pollSession() {
        if (saved || isFinishing() || webView == null) return;
        String url = webView.getUrl();
        if (url != null && url.startsWith("https://zhxg.csu.edu.cn/znzhxgpt_h5/")) {
            webView.evaluateJavascript("(function(){try{return JSON.stringify({token:uni.getStorageSync('token')||'',casual:uni.getStorageSync('casual')||''})}catch(e){return ''}})()", value -> {
                if (saved || value == null || "null".equals(value)) return;
                try {
                    JSONObject wrapper = new JSONObject();
                    wrapper.put("v", new org.json.JSONTokener(value).nextValue());
                    JSONObject result = new JSONObject(wrapper.getString("v"));
                    String token = result.optString("token");
                    String casual = result.optString("casual");
                    if (token.isEmpty() || casual.isEmpty()) return;
                    String cookie = CookieManager.getInstance().getCookie("https://ca.csu.edu.cn/");
                    AuthStore.Session previous = AuthStore.load(this);
                    AuthStore.save(this, new AuthStore.Session(token, casual,
                            cookie == null ? "" : cookie,
                            previous == null ? "" : previous.username,
                            previous == null ? "" : previous.password));
                    CookieManager.getInstance().flush();
                    saved = true;
                    setResult(RESULT_OK);
                    finish();
                } catch (Exception ignored) {
                    // The H5 page has not finished writing its token yet.
                }
            });
        }
        handler.postDelayed(this::pollSession, 1500);
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }
}
