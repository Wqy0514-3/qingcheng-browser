package com.qingcheng.browser;

import android.app.Activity;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import androidx.webkit.JavaScriptReplyProxy;
import androidx.webkit.WebMessageCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONObject;

import java.util.Collections;

/**
 * 网页表单的「记住账号密码手机号」（v1.0.33 新增，v1.1.0 安全整改重做）。
 *
 * 页面脚本只负责两件事：
 *   1. 发现登录表单时，给 Native 发一条「本页有密码框」的通知（不带任何网址、不带密码）；
 *   2. 用户提交表单时，把用户刚输入的账号/密码/手机号交给 Native 询问是否保存。
 *
 * 安全规则（v1.1.0）：
 *   - 不再使用 addJavascriptInterface / @JavascriptInterface（那种桥任何页面、任何 iframe
 *     都能随便调，而且网页可以自己传一个 host 来骗密码）。改用
 *     WebViewCompat.addWebMessageListener，回调里由系统给出消息来源 sourceOrigin 和 isMainFrame；
 *   - 只接受「顶层主框架」的消息（isMainFrame == true），第三方 iframe 的消息一律丢弃；
 *   - 域名不由网页提供：Native 用 system 给的回调 sourceOrigin 和 WebView 当前顶层网址
 *     (view.getUrl()) 各自算 origin，两者必须完全一致才继续；
 *   - 自动填写只在可信来源（HTTPS / 本机）且 FormBook 里存过该网站账号时才会询问用户，
 *     用户点「填入」后才由 Native 通过 evaluateJavascript 把值填进输入框；
 *     密码不会通过消息通道返回给网页脚本；
 *   - 每次顶层页面开始加载（onPageStarted）就清空上一页的授权状态，跳转到别的域名后旧授权立即失效；
 *   - 内核不支持 WebMessageListener 时什么都不装：宁可不自动填，也不退回不安全的旧桥。
 */
public final class FormFill {

    private static final String BRIDGE_NAME = "QCForm";

    private final Activity activity;
    private final android.webkit.WebView web;
    private final Prefs prefs;
    private final Handler main = new Handler(Looper.getMainLooper());

    private boolean installed = false;
    /** 页面代次：每次顶层页面开始加载 +1，用来让上一页的弹窗回调/异步填充全部失效 */
    private int pageGeneration = 0;
    private boolean promptedThisPage = false;
    private boolean decryptNoticeShown = false;

    // 同一个网站连续提交时别反复弹「保存登录信息？」
    private long lastPromptAt;
    private String lastPromptHost = "";

    public FormFill(Activity activity, android.webkit.WebView web, Prefs prefs) {
        this.activity = activity;
        this.web = web;
        this.prefs = prefs;
        install();
        // 老版本「异或 + Base64」密码数据在后台迁移成 AES-GCM（失败保留原数据）
        try {
            FormBook.migrateAsync(activity);
        } catch (Throwable ignored) {
        }
    }

    /** 安装来源受限的 WebMessage 通道（替代原来的 addJavascriptInterface） */
    private void install() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            return;   // 老内核：不装任何密码桥
        }
        try {
            WebViewCompat.addWebMessageListener(web, BRIDGE_NAME,
                    Collections.singleton("*"),      // 任意网站都能"发消息"，但下面逐条校验来源
                    new WebViewCompat.WebMessageListener() {
                        @Override
                        public void onPostMessage(android.webkit.WebView view, WebMessageCompat message,
                                                  Uri sourceOrigin, boolean isMainFrame,
                                                  JavaScriptReplyProxy replyProxy) {
                            handleMessage(view, message, sourceOrigin, isMainFrame);
                        }
                    });
            installed = true;
        } catch (Throwable ignored) {
            installed = false;
        }
    }

    /** 顶层页面开始加载：上一页的授权、弹窗标记全部作废 */
    public void onPageStarted(String url) {
        pageGeneration++;
        promptedThisPage = false;
        decryptNoticeShown = false;
    }

    /** 页面加载完注入一次；脚本自己带「只装一次」的判断 */
    public void onPageFinished() {
        if (!installed) {
            return;
        }
        inject();
    }

    public void inject() {
        try {
            web.evaluateJavascript(JS, null);
        } catch (Throwable ignored) {
        }
    }

    /** 页面销毁时调用：移除 WebMessage 监听并清掉未执行的任务 */
    public void detach() {
        main.removeCallbacksAndMessages(null);
        if (installed) {
            try {
                WebViewCompat.removeWebMessageListener(web, BRIDGE_NAME);
            } catch (Throwable ignored) {
            }
        }
        installed = false;
    }

    // ============================================================
    //  网页 → Native：来源校验 + 分发
    // ============================================================

    private void handleMessage(android.webkit.WebView view, WebMessageCompat message,
                               Uri sourceOrigin, boolean isMainFrame) {
        try {
            if (!installed || view == null || message == null) {
                return;
            }
            if (message.getType() != WebMessageCompat.TYPE_STRING) {
                return;
            }
            // 1) 只认顶层主框架：第三方 iframe 发来的消息一律丢弃
            if (!isMainFrame) {
                return;
            }
            if (prefs == null || prefs.isIncognito()) {
                return;   // 无痕模式不参与记忆，也不读密码
            }
            // 2) 来源校验：消息来源 origin 必须和 WebView 当前顶层网址的 origin 完全一致
            String srcOrigin = UrlSafety.originOf(sourceOrigin);
            String topUrl = view.getUrl();
            String topOrigin = UrlSafety.originOf(topUrl);
            if (srcOrigin == null || topOrigin == null || !srcOrigin.equals(topOrigin)) {
                return;
            }
            String scheme = sourceOrigin.getScheme() == null
                    ? "" : sourceOrigin.getScheme().toLowerCase(java.util.Locale.ROOT);
            if (!"http".equals(scheme) && !"https".equals(scheme)) {
                return;
            }
            String host = sourceOrigin.getHost() == null
                    ? "" : sourceOrigin.getHost().toLowerCase(java.util.Locale.ROOT);
            if (host.isEmpty()) {
                return;
            }

            String data = message.getData();
            if (data == null || data.length() > 8192) {
                return;
            }
            JSONObject o = new JSONObject(data);
            String type = o.optString("type", "");
            if ("query".equals(type)) {
                onQuery(sourceOrigin, scheme, host, topOrigin);
            } else if ("save".equals(type)) {
                onSaveRequest(sourceOrigin, scheme, host, topOrigin,
                        o.optString("user", ""), o.optString("pass", ""), o.optString("phone", ""));
            }
        } catch (Throwable ignored) {
            // 消息格式不对或页面已变化：直接忽略
        }
    }

    /** 页面报告「这里有登录表单」：只有 HTTPS、有存档、用户同意后才填 */
    private void onQuery(final Uri sourceOrigin, final String scheme,
                         final String host, final String expectedOrigin) {
        // 自动填写只允许发生在可信来源：HTTPS 网站，或本机地址（http://localhost）
        if (!UrlSafety.isSecureOrigin(sourceOrigin)) {
            return;
        }
        main.post(() -> {
            try {
                if (isDead() || promptedThisPage) {
                    return;
                }
                // 回到主线程后再核对一次：弹窗/排队期间页面可能已经跳走
                if (!expectedOrigin.equals(UrlSafety.originOf(web.getUrl()))) {
                    return;
                }
                FormBook.Entry entry = FormBook.get(activity, host);
                if (entry.hasError()) {
                    if (!decryptNoticeShown) {
                        decryptNoticeShown = true;
                        QCDialog.alert(activity, "登录信息无法读取",
                                entry.error + "。\n\n为保护你的账号，青橙不会自动清空这份数据；"
                                        + "你可以重新登录并保存一次，或在菜单里清除本站登录信息。",
                                "知道了", null);
                    }
                    return;
                }
                if (entry.isEmpty()) {
                    return;
                }
                promptedThisPage = true;
                final int gen = pageGeneration;
                String who = !entry.user.isEmpty()
                        ? entry.user : (entry.phone.isEmpty() ? "（未填账号）" : entry.phone);
                QCDialog.confirm(activity, "自动填写登录信息？",
                        "网站：" + host + "\n账号：" + who + "\n\n"
                                + "只有你点「填入」后，才会把已保存的账号密码填进当前页面。",
                        "填入", "不用了",
                        () -> {
                            // 弹窗期间如果页面已经跳转到别的域名，这次授权立即作废
                            if (gen != pageGeneration || isDead()) {
                                return;
                            }
                            if (!expectedOrigin.equals(UrlSafety.originOf(web.getUrl()))) {
                                return;
                            }
                            fillNow(expectedOrigin, entry);
                        },
                        null);
            } catch (Throwable ignored) {
            }
        });
    }

    /** 用户在弹窗里点了「填入」：由 Native 直接执行填充脚本，密码不经过消息通道 */
    private void fillNow(String expectedOrigin, FormBook.Entry entry) {
        try {
            if (isDead() || !expectedOrigin.equals(UrlSafety.originOf(web.getUrl()))) {
                return;
            }
            StringBuilder sb = new StringBuilder();
            sb.append("(function(){try{");
            sb.append(JS_HELPERS);
            sb.append("var user=").append(JSONObject.quote(entry.user));
            sb.append(",pass=").append(JSONObject.quote(entry.pass));
            sb.append(",phone=").append(JSONObject.quote(entry.phone)).append(';');
            sb.append(FILL_BODY);
            sb.append("}catch(e){}})();");
            web.evaluateJavascript(sb.toString(), null);
        } catch (Throwable ignored) {
        }
    }

    /** 页面提交登录表单：把抓到的内容交回来，弹窗问用户是否保存 */
    private void onSaveRequest(final Uri sourceOrigin, final String scheme, final String host,
                               final String expectedOrigin, final String user,
                               final String pass, final String phone) {
        if (pass == null || pass.isEmpty()) {
            return;                          // 没密码就没有「记住密码」的意义
        }
        if (user.length() > 200 || pass.length() > 200 || phone.length() > 60) {
            return;                          // 明显不合理的长度：不处理
        }
        main.post(() -> {
            try {
                if (isDead()) {
                    return;
                }
                if (!expectedOrigin.equals(UrlSafety.originOf(web.getUrl()))) {
                    return;                  // 页面已经跳走，这条提交记录可能来自旧页面
                }
                askSave(host, user == null ? "" : user, pass, phone == null ? "" : phone);
            } catch (Throwable ignored) {
            }
        });
    }

    /** 弹窗问一句再存：静默存密码不是这 App 该有的行为 */
    private void askSave(final String host, final String user,
                         final String pass, final String phone) {
        try {
            FormBook.Entry old = FormBook.get(activity, host);
            if (!old.hasError() && old.user.equals(user)
                    && old.pass.equals(pass) && old.phone.equals(phone)) {
                return;                      // 已经存过一模一样的，不再打扰
            }
            long now = System.currentTimeMillis();
            if (host.equals(lastPromptHost) && now - lastPromptAt < 5000) {
                return;                      // 连点提交按钮时只问一次
            }
            lastPromptAt = now;
            lastPromptHost = host;

            String who = !user.isEmpty() ? user : (phone.isEmpty() ? "（未填账号）" : phone);
            StringBuilder msg = new StringBuilder();
            msg.append("网站：").append(host).append('\n');
            msg.append("账号：").append(who).append('\n');
            msg.append("密码：").append(mask(pass)).append('\n');
            if (!phone.isEmpty()) {
                msg.append("手机号：").append(phone).append('\n');
            }
            msg.append("\n只加密存在本机，下次打开这个网站、你同意后才会填写。");

            QCDialog.confirm(activity, "保存登录信息？", msg.toString(), "保存", "不用了",
                    () -> {
                        boolean ok = FormBook.save(activity, host, user, pass, phone);
                        Toast.makeText(activity,
                                ok ? "已保存，下次自动填写" : "保存失败，请重试",
                                Toast.LENGTH_SHORT).show();
                    },
                    null);
        } catch (Throwable ignored) {
        }
    }

    /** 密码不外显：显示成固定长度的点 */
    private String mask(String pass) {
        int n = Math.max(6, Math.min(12, pass.length()));
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append('•');
        }
        return sb.toString();
    }

    private boolean isDead() {
        return activity == null || activity.isFinishing() || activity.isDestroyed()
                || web == null;
    }

    // ============================================================
    //  页面脚本
    // ============================================================

    /** 找输入框、识别字段、写值的公共函数（表单注入脚本和 Native 填充脚本共用） */
    private static final String JS_HELPERS =
            "function all(sel){try{return Array.prototype.slice.call("
                    + "document.querySelectorAll(sel));}catch(e){return [];}}"
                    + "function isPwd(el){return el&&el.tagName==='INPUT'&&"
                    + "String(el.type||'').toLowerCase()==='password';}"
                    // 认字段：先看 name/id/placeholder/autocomplete 里的关键词，
                    // 再看 input 类型，尽量别把「搜索框」当成账号框
                    + "function nameOf(el){return ((el.name||'')+' '+(el.id||'')+' '"
                    + "+(el.placeholder||'')+' '+(el.getAttribute('autocomplete')||'')).toLowerCase();}"
                    + "function looksUser(el){"
                    + "if(!el||el.tagName!=='INPUT')return false;"
                    + "var t=String(el.type||'text').toLowerCase();"
                    + "if(t==='password'||t==='hidden'||t==='checkbox'||t==='radio'"
                    + "||t==='submit'||t==='button'||t==='file'||t==='search')return false;"
                    + "var n=nameOf(el);"
                    + "return /user|account|login|email|mail|mobile|phone|tel|账号|帐号|用户名|手机/.test(n)"
                    + "||t==='email'||t==='tel';}"
                    + "function isPhone(el){return /phone|mobile|tel|手机|电话/.test(nameOf(el));}"
                    // 用原生 setter 写值：React/Vue 这类框架的输入框才感知得到
                    + "function setVal(el,v){try{"
                    + "var d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');"
                    + "if(d&&d.set){d.set.call(el,v);}else{el.value=v;}"
                    + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                    + "el.dispatchEvent(new Event('change',{bubbles:true}));"
                    + "}catch(e){try{el.value=v;}catch(e2){}}}";

    /** Native 拿到用户授权后执行的填充逻辑（user / pass / phone 是外部传入的局部变量） */
    private static final String FILL_BODY =
            "var pwds=all('input[type=password]'),ins=all('input');"
                    + "for(var i=0;i<pwds.length;i++){var p=pwds[i];"
                    + "if(!isPwd(p))continue;"
                    + "var f=p.form||document,u=null;"
                    + "for(var j=0;j<ins.length;j++){var c=ins[j];"
                    + "if((c.form||document)!==f||c===p)continue;"
                    + "if(!looksUser(c)||isPwd(c))continue;"
                    + "var pos=c.compareDocumentPosition(p);"
                    + "if(!(pos&Node.DOCUMENT_POSITION_FOLLOWING))continue;"
                    + "if(!u)u=c;}"
                    + "if(u&&!u.value&&user)setVal(u,user);"
                    + "if(!p.value&&pass)setVal(p,pass);}"
                    + "if(phone){for(var k=0;k<ins.length;k++){var e2=ins[k];"
                    + "if(e2.value||isPwd(e2))continue;"
                    + "if(isPhone(e2))setVal(e2,phone);}}";

    /**
     * 页面脚本：只发现表单、发通知、抓提交内容；不碰密码存储，也不向 Native 要密码。
     * 只在顶层页面运行（iframe 里直接退出，Native 那边还会再用 isMainFrame 校验一次）。
     */
    private static final String JS =
            "(function(){try{"
                    + "if(window.__qcFormFill){return;}window.__qcFormFill=1;"
                    + "if(window.top!==window.self){return;}"
                    + "if(!window.QCForm||typeof window.QCForm.postMessage!=='function'){return;}"
                    + "function post(o){try{window.QCForm.postMessage(JSON.stringify(o));}catch(e){}}"
                    + JS_HELPERS
                    + "var asked=false;"
                    + "function hasLogin(){var p=all('input[type=password]');"
                    + "for(var i=0;i<p.length;i++){if(isPwd(p[i]))return true;}return false;}"
                    + "function ask(){if(asked)return;if(!hasLogin())return;asked=true;post({type:'query'});}"
                    // 登录页多半是异步渲染的，多试几次；DOM 有变化时再补一次（带节流）
                    + "setTimeout(ask,300);setTimeout(ask,1500);setTimeout(ask,4000);"
                    + "try{var mt=0;new MutationObserver(function(){if(asked||mt)return;"
                    + "mt=setTimeout(function(){mt=0;ask();},800);})"
                    + ".observe(document.documentElement,{childList:true,subtree:true});}catch(e){}"
                    // 提交时抓取：最后一个有值的密码框 + 它前面的账号框 + 手机号
                    + "function capture(){try{"
                    + "var pwds=all('input[type=password]');var p=null;"
                    + "for(var i=0;i<pwds.length;i++){if(pwds[i].value)p=pwds[i];}"
                    + "if(!p||!p.value)return;"
                    + "var f=p.form||document,ins=all('input'),u='',phone='';"
                    + "for(var j=0;j<ins.length;j++){var c=ins[j];"
                    + "if(c.value&&!isPwd(c)&&isPhone(c))phone=c.value;"
                    + "if((c.form||document)!==f||c===p)continue;"
                    + "if(!looksUser(c)||!c.value||isPwd(c))continue;"
                    + "var pos=c.compareDocumentPosition(p);"
                    + "if(pos&Node.DOCUMENT_POSITION_FOLLOWING)u=c.value;}"
                    + "post({type:'save',user:u||'',pass:p.value,phone:phone});}catch(e){}}"
                    + "document.addEventListener('submit',function(){capture();},true);"
                    + "document.addEventListener('click',function(e){try{"
                    + "var t=e.target;"
                    + "if(t&&(t.type==='submit'||(t.closest&&t.closest('button,input[type=submit]'))))"
                    + "setTimeout(capture,300);}catch(x){}},true);"
                    + "document.addEventListener('keydown',function(e){"
                    + "if(e.key==='Enter'||e.keyCode===13)setTimeout(capture,350);},true);"
                    + "}catch(e){}})();";
}