package com.qingcheng.browser;

import android.app.Activity;
import android.text.TextUtils;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.Toast;

/**
 * 网页表单的「记住账号密码手机号」（v1.0.33 新增）。
 *
 * 分成两半：
 *   1. 页面脚本（下面那段 JS）负责跟表单打交道：找输入框、填值、抓提交时的内容；
 *   2. 这边（Bridge）负责存取和弹窗确认，数据落在 FormBook 里。
 *
 * 为什么要脚本介入：WebView 没有提供「表单提交时给我账号密码」的接口，
 * 只有页面自己知道哪个框是账号、哪个是密码、手机号填在哪个框里。
 * 脚本按「输入框类型 + name/id/placeholder/autocomplete 里有没有 user/pass/手机」
 * 这些线索去认，认完通过 QCForm 这个桥交回来。
 *
 * 填值为什么要用原生 setter：React/Vue 这类框架的输入框，直接改 el.value
 * 框架是感知不到的（它的内部状态没变，提交时会把你填的清掉），
 * 必须走 HTMLInputElement.prototype 上的原生 setter，再派发 input/change。
 */
public final class FormFill {

    private final Activity activity;
    private final WebView web;
    private final Prefs prefs;

    // 同一个网站连续提交时别反复弹「保存登录信息？」
    private long lastPromptAt;
    private String lastPromptHost = "";

    public FormFill(Activity activity, WebView web, Prefs prefs) {
        this.activity = activity;
        this.web = web;
        this.prefs = prefs;
        try {
            web.addJavascriptInterface(new Bridge(), "QCForm");
        } catch (Throwable ignored) {
        }
    }

    /** 页面加载完注入一次；脚本自己带「只装一次」的判断 */
    public void onPageFinished() {
        inject();
    }

    public void inject() {
        try {
            web.evaluateJavascript(JS, null);
        } catch (Throwable ignored) {
        }
    }

    // ============================================================
    //  网页 ↔ App 的桥
    // ============================================================

    private final class Bridge {

        /** 脚本要「这个网站之前存过什么」，返回 {"user":"","pass":"","phone":""} */
        @JavascriptInterface
        public String get(String host) {
            if (prefs.isIncognito()) {
                return "";                       // 无痕模式不参与记忆
            }
            try {
                return FormBook.get(activity, host).toJson();
            } catch (Throwable t) {
                return "";
            }
        }

        /** 脚本在提交时把抓到的东西交回来（在 JS 线程调用，要转回界面线程弹窗） */
        @JavascriptInterface
        public void save(final String host, final String user,
                         final String pass, final String phone) {
            if (TextUtils.isEmpty(host) || TextUtils.isEmpty(pass)) {
                return;                          // 没密码就没有「记住密码」的意义
            }
            if (prefs.isIncognito()) {
                return;
            }
            activity.runOnUiThread(() -> askSave(host, user == null ? "" : user,
                    pass, phone == null ? "" : phone));
        }
    }

    /** 弹窗问一句再存：静默存密码不是这 App 该有的行为 */
    private void askSave(final String host, final String user,
                         final String pass, final String phone) {
        try {
            FormBook.Entry old = FormBook.get(activity, host);
            if (old.user.equals(user) && old.pass.equals(pass) && old.phone.equals(phone)) {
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
            msg.append("\n只存在本机，下次打开这个网站会自动填写。");

            QCDialog.confirm(activity, "保存登录信息？", msg.toString(), "保存", "不用了",
                    () -> {
                        FormBook.save(activity, host, user, pass, phone);
                        Toast.makeText(activity, "已保存，下次自动填写", Toast.LENGTH_SHORT).show();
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

    // ============================================================
    //  页面脚本
    // ============================================================

    private static final String JS =
            "(function(){try{"
                    + "if(window.__qcFormFill){return;}window.__qcFormFill=1;"
                    + "function host(){return location.hostname||'';}"
                    // 认字段：先看 name/id/placeholder/autocomplete 里的关键词，
                    // 再看 input 类型，尽量别把「搜索框」当成账号框
                    + "function nameOf(el){return ((el.name||'')+' '+(el.id||'')+' '"
                    + "+(el.placeholder||'')+' '+(el.getAttribute('autocomplete')||'')).toLowerCase();}"
                    + "function all(sel){try{return Array.prototype.slice.call("
                    + "document.querySelectorAll(sel));}catch(e){return [];}}"
                    + "function isPwd(el){return el&&el.tagName==='INPUT'&&"
                    + "String(el.type||'').toLowerCase()==='password';}"
                    + "function looksUser(el){"
                    + "if(!el||el.tagName!=='INPUT')return false;"
                    + "var t=String(el.type||'text').toLowerCase();"
                    + "if(t==='password'||t==='hidden'||t==='checkbox'||t==='radio'"
                    + "||t==='submit'||t==='button'||t==='file'||t==='search')return false;"
                    + "var n=nameOf(el);"
                    + "return /user|account|login|email|mail|mobile|phone|tel|账号|帐号|用户名|手机/.test(n)"
                    + "||t==='email'||t==='tel';}"
                    + "function isPhone(el){return /phone|mobile|tel|手机|电话/.test(nameOf(el));}"
                    + "function setVal(el,v){try{"
                    + "var d=Object.getOwnPropertyDescriptor(HTMLInputElement.prototype,'value');"
                    + "if(d&&d.set){d.set.call(el,v);}else{el.value=v;}"
                    + "el.dispatchEvent(new Event('input',{bubbles:true}));"
                    + "el.dispatchEvent(new Event('change',{bubbles:true}));"
                    + "}catch(e){try{el.value=v;}catch(e2){}}}"
                    + "function data(){try{"
                    + "var s=window.QCForm.get(host());if(!s)return null;"
                    + "var o=JSON.parse(s);"
                    + "return (o&&(o.user||o.pass||o.phone))?o:null;}catch(e){return null;}}"
                    // 自动填写：账号 -> 密码框前面的那个文本输入；手机号 -> 名字像手机号的框
                    + "function fill(){var d=data();if(!d)return;"
                    + "var pwds=all('input[type=password]'),ins=all('input');"
                    + "for(var i=0;i<pwds.length;i++){var p=pwds[i];"
                    + "if(!isPwd(p))continue;"
                    + "var f=p.form||document,u=null;"
                    + "for(var j=0;j<ins.length;j++){var c=ins[j];"
                    + "if((c.form||document)!==f||c===p)continue;"
                    + "if(!looksUser(c)||isPwd(c))continue;"
                    + "var pos=c.compareDocumentPosition(p);"
                    + "if(!(pos&Node.DOCUMENT_POSITION_FOLLOWING))continue;"
                    + "if(!u)u=c;}"
                    + "if(u&&!u.value&&d.user)setVal(u,d.user);"
                    + "if(!p.value&&d.pass)setVal(p,d.pass);}"
                    + "if(d.phone){for(var k=0;k<ins.length;k++){var e2=ins[k];"
                    + "if(e2.value||isPwd(e2))continue;"
                    + "if(isPhone(e2))setVal(e2,d.phone);}}}"
                    // 提交时抓取：最后一个有值的密码框 + 它前面的账号框 + 手机号
                    + "function capture(){"
                    + "var pwds=all('input[type=password]');var p=null;"
                    + "for(var i=0;i<pwds.length;i++){if(pwds[i].value)p=pwds[i];}"
                    + "if(!p)return;"
                    + "var f=p.form||document,ins=all('input'),u='',phone='';"
                    + "for(var j=0;j<ins.length;j++){var c=ins[j];"
                    + "if(c.value&&!isPwd(c)&&isPhone(c))phone=c.value;"
                    + "if((c.form||document)!==f||c===p)continue;"
                    + "if(!looksUser(c)||!c.value||isPwd(c))continue;"
                    + "var pos=c.compareDocumentPosition(p);"
                    + "if(pos&Node.DOCUMENT_POSITION_FOLLOWING)u=c.value;}"
                    + "try{window.QCForm.save(host(),u||'',p.value,phone);}catch(e){}}"
                    + "document.addEventListener('submit',function(){capture();},true);"
                    + "document.addEventListener('click',function(e){try{"
                    + "var t=e.target;"
                    + "if(t&&(t.type==='submit'||(t.closest&&t.closest('button,input[type=submit]'))))"
                    + "setTimeout(capture,300);}catch(x){}},true);"
                    + "document.addEventListener('keydown',function(e){"
                    + "if(e.key==='Enter'||e.keyCode===13)setTimeout(capture,350);},true);"
                    // 登录页多半是异步渲染的，多填几次；聚焦时也补一次
                    + "setTimeout(fill,300);setTimeout(fill,1200);setTimeout(fill,3000);"
                    + "document.addEventListener('focusin',function(){setTimeout(fill,150);},true);"
                    + "}catch(e){}})();";
}
