package com.android.douyin.tv.util;

import com.android.douyin.tv.net.Http;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Tiny LAN relay: phone opens the TV page, pastes a share link, TV receives it. */
public final class ShareHub {
    public interface SearchListener {
        void onSearchKeyword(String keyword);
    }

    /** 手机页顶部那行状态：宿主给 {账号, 标题, 副标题, 当前 tab, 是否在播(1/0)}，这里负责包成 JSON。 */
    public interface StatusListener {
        String[] statusFields();
    }

    /** 手机遥控：key = up/down/left/right/ok/like/collect/comments/back/playpause/tab0~tab4。 */
    public interface RemoteListener {
        boolean handleRemote(String key);
    }

    /** 手机投送链接：电视端收到后立即打开对应作品。 */
    public interface SendListener {
        void onSend(Store.ShareEntry entry);
    }

    private static ShareHub instance;
    private final Store store;
    private volatile int port = 8899;
    private volatile boolean running;
    private volatile SearchListener searchListener;
    private volatile StatusListener statusListener;
    private volatile RemoteListener remoteListener;
    private volatile SendListener sendListener;
    private final ThreadPoolExecutor clients = new ThreadPoolExecutor(2, 2, 0,
            TimeUnit.SECONDS, new ArrayBlockingQueue<>(8));

    private ShareHub(Store store) {
        this.store = store;
    }

    public static synchronized void start(Store store) {
        if (instance != null) return;
        instance = new ShareHub(store);
        instance.boot();
    }

    public static ShareHub get() {
        return instance;
    }

    public void setSearchListener(SearchListener listener) {
        this.searchListener = listener;
    }

    public void setStatusListener(StatusListener listener) {
        this.statusListener = listener;
    }

    public void setRemoteListener(RemoteListener listener) {
        this.remoteListener = listener;
    }

    public void setSendListener(SendListener listener) {
        this.sendListener = listener;
    }

    public int port() {
        return port;
    }

    public String searchUrl() {
        return "http://" + lanIp() + ":" + port + "/search";
    }

    /** 投屏入口二维码落到「一键投屏」那张卡，不用再手动切标签。 */
    public String castUrl() {
        return "http://" + lanIp() + ":" + port + "/cast";
    }

    public String shareUrl(String code) {
        return "http://" + lanIp() + ":" + port + "/s?code=" + Http.enc(code);
    }

    private void boot() {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                for (int p = 8899; p <= 8909; p++) {
                    try {
                        ServerSocket ss = new ServerSocket(p);
                        port = p;
                        running = true;
                        acceptLoop(ss);
                        return;
                    } catch (Exception ignored) {
                    }
                }
            }
        }, "share-hub");
        t.setDaemon(true);
        t.start();
    }

    private void acceptLoop(final ServerSocket ss) {
        while (running) {
            try {
                final Socket s = ss.accept();
                try {
                    clients.execute(() -> handle(s));
                } catch (RejectedExecutionException e) {
                    s.close();
                }
            } catch (Exception ignored) {
            }
        }
    }

    private void handle(Socket s) {
        try {
            s.setSoTimeout(5000);
            InputStream in = s.getInputStream();
            ByteArrayOutputStream head = new ByteArrayOutputStream();
            int trail = 0, c, count = 0;
            while ((c = in.read()) >= 0 && count++ < 16384) {
                head.write(c);
                trail = (trail << 8) | (c & 0xff);
                if (trail == 0x0D0A0D0A || (trail & 0xFFFF) == 0x0A0A) break;
            }
            String header = new String(head.toByteArray(), StandardCharsets.ISO_8859_1);
            String[] lines = header.split("\r\n");
            String[] first = lines.length > 0 ? lines[0].split(" ") : new String[0];
            if (first.length < 2) return;
            String method = first[0];
            String target = first[1];
            int contentLength = 0;
            for (String line : lines) {
                if (line.toLowerCase().startsWith("content-length:")) {
                    try { contentLength = Integer.parseInt(line.substring(15).trim()); } catch (Exception ignored) {}
                }
            }
            String body = "";
            if (contentLength > 0) {
                byte[] buf = new byte[Math.min(contentLength, 32768)];
                int read = 0;
                while (read < buf.length) {
                    int n = in.read(buf, read, buf.length - read);
                    if (n < 0) break;
                    read += n;
                }
                body = new String(buf, 0, read, StandardCharsets.UTF_8);
            }
            String path = target;
            String query = "";
            int q = target.indexOf('?');
            if (q >= 0) {
                path = target.substring(0, q);
                query = target.substring(q + 1);
            }
            String resp;
            String type = "text/html; charset=utf-8";
            if (path.equals("/") || path.equals("/index.html")) {
                resp = pageCompanion("remote");
            } else if (path.equals("/search")) {
                resp = pageCompanion("search");
            } else if (path.equals("/cast")) {
                resp = pageCompanion("cast");
            } else if (path.equals("/api/status")) {
                // 手机页面每 2 秒拉一次：电视在播什么、登的哪个号，手机上不用手动刷新
                type = "application/json; charset=utf-8";
                resp = statusJson();
            } else if (path.equals("/api/remote")) {
                type = "application/json; charset=utf-8";
                RemoteListener rl = remoteListener;
                String key = param(query, "key");
                boolean ok = rl != null && !key.isEmpty() && rl.handleRemote(key);
                resp = ok ? "{\"ok\":true}" : "{\"ok\":false,\"error\":\"电视没有响应\"}";
            } else if (path.equals("/api/search")) {
                type = "application/json; charset=utf-8";
                resp = doSearch(query, body);
            } else if (path.equals("/api/send")) {
                type = "application/json; charset=utf-8";
                resp = sendLink(query, body);
            } else if (path.equals("/api/inbox")) {
                type = "application/json; charset=utf-8";
                resp = inboxJson();
            } else if (path.equals("/favicon.ico")) {
                s.getOutputStream().write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                s.close();
                return;
            } else {
                resp = pageMsg("页面不存在", "", false);
            }
            byte[] data = resp.getBytes(StandardCharsets.UTF_8);
            OutputStream out = s.getOutputStream();
            String h = "HTTP/1.1 200 OK\r\nContent-Type: " + type + "\r\nContent-Length: " + data.length
                    + "\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n";
            out.write(h.getBytes(StandardCharsets.ISO_8859_1));
            out.write(data);
            out.flush();
        } catch (Exception ignored) {
        } finally {
            try { s.close(); } catch (Exception ignored) {}
        }
    }

    /** 关键词搜索：把词转给电视，返回 JSON 结果。 */
    private String doSearch(String query, String body) {
        String kw = param(query, "q");
        if (kw.isEmpty()) kw = param(body, "q");
        kw = kw.trim();
        if (kw.isEmpty()) return jsonMsg(false, "请输入搜索关键词");
        store.addSearchHistory(kw);
        SearchListener sl = searchListener;
        if (sl != null) sl.onSearchKeyword(kw);
        return jsonMsg(true, "电视正在搜索：「" + kw + "」");
    }

    /** 分享链接投送：解析出视频 id 存进收件箱，返回 JSON 结果。 */
    private String sendLink(String query, String body) {
        String text = param(query, "text");
        if (text.isEmpty()) text = param(body, "text");
        String from = param(query, "from");
        if (from.isEmpty()) from = param(body, "from");
        String id = awemeIdFrom(text);
        if (id.isEmpty()) return jsonMsg(false, "没识别到视频，请粘贴抖音分享链接");
        if (from.isEmpty()) from = "手机朋友";
        Store.ShareEntry e = new Store.ShareEntry();
        e.awemeId = id;
        e.fromId = "lan:" + from;
        e.fromName = from;
        e.time = System.currentTimeMillis();
        store.addShare(e);
        SendListener sl = sendListener;
        if (sl != null) sl.onSend(e);
        return jsonMsg(true, "已发送到电视，正在打开…");
    }

    private static String jsonMsg(boolean ok, String message) {
        return "{\"ok\":" + ok + ",\"message\":\"" + escJson(message) + "\"}";
    }

    private static String escJson(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"")
                .replace("\r", "").replace("\n", "\\n");
    }

    private String inboxJson() {
        List<Store.ShareEntry> list = store.shares();
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"id\":\"").append(list.get(i).awemeId)
                    .append("\",\"from\":\"").append(escJson(list.get(i).fromName))
                    .append("\",\"time\":").append(list.get(i).time).append('}');
        }
        return sb.append(']').toString();
    }

    private static String param(String query, String name) {
        if (query == null) return "";
        for (String part : query.split("&")) {
            int i = part.indexOf('=');
            if (i > 0 && part.substring(0, i).equals(name)) {
                try {
                    return URLDecoder.decode(part.substring(i + 1), "UTF-8");
                } catch (Exception e) {
                    return part.substring(i + 1);
                }
            }
        }
        return "";
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** 手机遥控伴侣：遥控器 / 一键投屏 / 搜片，与上游新版同一套视觉。 */
    private static String pageCompanion(String initialTab) {
        String tab = "search".equals(initialTab) ? "'search'"
                : ("cast".equals(initialTab) ? "'cast'" : "'remote'");
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no\">"
                + "<title>抖音TV 手机遥控</title><style>"
                + ":root{--bg:#090a0d;--card:#13151b;--fill:#1c1f28;--line:rgba(255,255,255,.11);--text:#f4f5f7;--muted:#8c93a3;--ivory:#f6f4ef;--ink:#0b0c10;--red:#fe2c55;--gold:#f5b841}"
                + "*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}"
                + "body{margin:0;background:var(--bg);color:var(--text);font-family:-apple-system,'PingFang SC',sans-serif;padding:12px 14px 14px;min-height:100vh;min-height:100dvh;display:flex;flex-direction:column}"
                + ".wrap{width:100%;max-width:460px;margin:0 auto;display:flex;flex-direction:column;flex:1 1 auto;min-height:0}"
                + ".top{display:flex;align-items:center;justify-content:space-between;margin-bottom:10px;padding:2px}"
                + ".brand{font-size:19px;font-weight:800}.brand span{color:var(--red)}"
                + ".pill{font-size:12px;color:var(--ivory);background:var(--fill);border:1px solid var(--line);padding:5px 11px;border-radius:999px;max-width:170px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}"
                + ".now{display:flex;align-items:center;gap:10px;background:var(--card);border:1px solid var(--line);border-radius:14px;padding:10px 12px;margin-bottom:10px}"
                + ".dot{width:8px;height:8px;border-radius:50%;background:var(--red);flex:0 0 8px}.dot.idle{background:#525866}"
                + ".now-txt{min-width:0;flex:1}"
                + ".now-title{font-size:13.5px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}"
                + ".now-sub{font-size:11.5px;color:var(--muted);margin-top:2px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}"
                + ".nav{display:grid;grid-template-columns:repeat(3,1fr);gap:6px;background:var(--card);padding:4px;border-radius:14px;border:1px solid var(--line);margin-bottom:10px}"
                + ".nav button{background:none;border:0;color:var(--muted);padding:9px 6px;border-radius:10px;font-size:13.5px;font-weight:700}"
                + ".nav button.on{background:var(--ivory);color:var(--ink)}"
                + ".card{background:var(--card);border:1px solid var(--line);border-radius:18px;padding:14px}"
                + ".hint{color:var(--muted);font-size:12.5px;line-height:1.5;margin:0 0 10px}"
                + ".tabs5{display:grid;grid-template-columns:repeat(5,1fr);gap:6px;margin-bottom:12px}"
                + ".tbtn{background:var(--fill);border:1px solid var(--line);color:var(--text);border-radius:10px;padding:9px 2px;font-size:12.5px;font-weight:600}"
                + ".tbtn.on{background:var(--ivory);color:var(--ink);border-color:var(--ivory)}"
                + ".mode-row{display:flex;justify-content:space-between;align-items:center;margin-bottom:8px}"
                + ".mode-lbl{font-size:12px;color:var(--muted)}"
                + ".mode-sw{background:var(--fill);border:1px solid var(--line);color:var(--ivory);border-radius:999px;padding:5px 12px;font-size:12px;font-weight:600}"
                + "#p-remote{display:flex;flex-direction:column;flex:1 1 auto;min-height:0}.pad{flex:1 1 auto;min-height:170px;border-radius:20px;background:radial-gradient(circle at 50% 45%,#1f2330,#141720);border:1px solid var(--line);display:flex;flex-direction:column;align-items:center;justify-content:center;touch-action:none;margin-bottom:12px}"
                + ".pad-icon{font-size:26px;opacity:.75;margin-bottom:6px}"
                + ".pad-tip{font-size:12px;color:var(--muted);text-align:center;line-height:1.6}"
                + ".dpad{display:none;grid-template-columns:repeat(3,1fr);gap:10px;flex:1 1 auto;align-content:center;width:100%;max-width:248px;margin:4px auto 14px}"
                + ".dkey{height:58px;border-radius:16px;border:1px solid var(--line);background:var(--fill);color:var(--text);font-size:19px;font-weight:700}"
                + ".dkey.ok{background:var(--ivory);color:var(--ink);border-color:var(--ivory);font-size:15px}"
                + ".dkey.empty{visibility:hidden}"
                + ".qacts{display:grid;grid-template-columns:repeat(4,1fr);gap:8px;margin-bottom:10px}"
                + ".qbtn{height:44px;border-radius:12px;border:1px solid var(--line);background:var(--fill);color:var(--text);font-size:12.5px;font-weight:600}"
                + ".qbtn.red{border-color:rgba(254,44,85,.35);color:#ff708c}.qbtn.gold{border-color:rgba(245,184,65,.35);color:var(--gold)}"
                + ".acts2{display:grid;grid-template-columns:1fr 1fr;gap:8px}"
                + ".act{height:42px;border-radius:12px;border:1px solid var(--line);background:var(--fill);color:var(--text);font-size:13px;font-weight:600}"
                + ".tbtn:active,.dkey:active,.act:active,.qbtn:active,.pri:active{transform:scale(.96);opacity:.85}"
                + "textarea,input{width:100%;background:var(--bg);border:1px solid var(--line);color:#fff;border-radius:12px;padding:12px;font-size:15px;margin:0 0 10px;font-family:inherit}"
                + "textarea{min-height:90px;resize:vertical}"
                + ".pri{width:100%;height:46px;border:0;border-radius:12px;background:var(--red);color:#fff;font-size:15px;font-weight:700}"
                + ""
                + ".toast{margin-top:10px;padding:10px 12px;border-radius:10px;font-size:12.5px;display:none}"
                + ".toast.ok{display:block;background:rgba(246,244,239,.12);color:var(--ivory)}"
                + ".toast.err{display:block;background:rgba(254,44,85,.16);color:#ff8ea3}"
                + ".sec-h{font-size:13px;font-weight:700;color:var(--muted);margin:14px 0 8px}"
                + ".hist{display:flex;flex-direction:column;gap:6px}"
                + ".hrow{display:flex;align-items:center;justify-content:space-between;background:var(--bg);border:1px solid var(--line);border-radius:10px;padding:8px 10px;font-size:12.5px}"
                + ".abtn{background:var(--ivory);color:var(--ink);border:0;border-radius:999px;padding:6px 12px;font-size:12px;font-weight:700}"
                + "</style></head><body><div class=\"wrap\">"
                + "<div class=\"top\"><div class=\"brand\">抖音<span>TV</span> 遥控伴侣</div>"
                + "<div class=\"pill\" id=\"acct\">连接中…</div></div>"
                + "<div class=\"now\"><div class=\"dot idle\" id=\"dot\"></div><div class=\"now-txt\">"
                + "<div class=\"now-title\" id=\"ntitle\">等待同步电视播放状态</div>"
                + "<div class=\"now-sub\" id=\"nsub\">同一 Wi-Fi 下零安装秒控</div></div></div>"
                + "<div class=\"nav\"><button data-t=\"remote\">遥控器</button>"
                + "<button data-t=\"cast\">一键投屏</button><button data-t=\"search\">搜片</button></div>"
                + "<div class=\"card\" id=\"p-remote\">"
                + "<div class=\"tabs5\"><button class=\"tbtn\" onclick=\"tab(0)\">直播</button>"
                + "<button class=\"tbtn\" onclick=\"tab(1)\">关注</button><button class=\"tbtn\" onclick=\"tab(2)\">推荐</button>"
                + "<button class=\"tbtn\" onclick=\"tab(3)\">搜索</button><button class=\"tbtn\" onclick=\"tab(4)\">我的</button></div>"
                + "<div class=\"mode-row\"><span class=\"mode-lbl\" id=\"mode-lbl\">手势触控板 · 滑动切视频 / 进度</span>"
                + "<button class=\"mode-sw\" id=\"mode-sw\" onclick=\"togglePad()\">切换方向键</button></div>"
                + "<div class=\"pad\" id=\"pad\"><div class=\"pad-icon\">✦</div><div class=\"pad-tip\">"
                + "上滑 / 下滑 · 切换视频<br>左滑 / 右滑 · 快退 / 快进 10 秒<br>单击暂停 · 双击点赞</div></div>"
                + "<div class=\"dpad\" id=\"dpad\">"
                + "<button class=\"dkey empty\"></button><button class=\"dkey\" onclick=\"k('up')\">▲</button><button class=\"dkey empty\"></button>"
                + "<button class=\"dkey\" onclick=\"k('left')\">◀</button><button class=\"dkey ok\" onclick=\"k('ok')\">确认</button><button class=\"dkey\" onclick=\"k('right')\">▶</button>"
                + "<button class=\"dkey empty\"></button><button class=\"dkey\" onclick=\"k('down')\">▼</button><button class=\"dkey empty\"></button>"
                + "</div>"
                + "<div class=\"qacts\"><button class=\"qbtn red\" onclick=\"k('like')\">♥ 点赞</button>"
                + "<button class=\"qbtn gold\" onclick=\"k('collect')\">★ 收藏</button>"
                + "<button class=\"qbtn\" onclick=\"k('comments')\">💬 评论</button>"
                + "<button class=\"qbtn\" onclick=\"k('back')\">↩ 返回</button></div>"
                + "<div class=\"acts2\"><button class=\"act\" onclick=\"k('ok')\">播放 / 暂停</button>"
                + "<button class=\"act\" onclick=\"refreshPlayback()\">刷新播放状态</button></div>"
                + "<div class=\"toast\" id=\"m-remote\"></div></div>"
                + "<div class=\"card\" id=\"p-cast\" style=\"display:none\">"
                + "<p class=\"hint\">在抖音 App 点「分享 → 复制链接」，回到这里一键投到电视。</p>"
                + "<textarea id=\"ctext\" placeholder=\"粘贴抖音分享口令、v.douyin.com 链接或视频链接\"></textarea>"
                + "<input id=\"cfrom\" placeholder=\"发送者备注（可选，默认：手机遥控）\">"
                + "<button class=\"pri\" onclick=\"castNow()\">立即投送到电视</button>"
                + "<div class=\"toast\" id=\"m-cast\"></div>"
                + "<div class=\"sec-h\">最近投送记录</div><div class=\"hist\" id=\"hist\"></div></div>"
                + "<div class=\"card\" id=\"p-search\" style=\"display:none\">"
                + "<p class=\"hint\">用手机键盘直接输入，免去电视打字烦恼。</p>"
                + "<input id=\"sq\" placeholder=\"输入想搜索的视频或博主关键词…\">"
                + "<button class=\"pri\" onclick=\"searchNow()\">发送到电视搜索</button>"
                + "<div class=\"toast\" id=\"m-search\"></div></div>"
                + "</div><script>"
                + "var cur=" + tab + ",padMode='touch';"
                + "function showTab(t){cur=t;var b=document.querySelectorAll('.nav button');for(var i=0;i<b.length;i++){b[i].className=b[i].getAttribute('data-t')===t?'on':'';}"
                + "var ids=['remote','cast','search'];for(var j=0;j<3;j++){document.getElementById('p-'+ids[j]).style.display=ids[j]===t?(ids[j]==='remote'?'flex':'block'):'none';}"
                + "if(t==='cast')loadHist();}"
                + "function msg(id,ok,t){var e=document.getElementById(id);e.className='toast '+(ok?'ok':'err');e.textContent=t;e.style.display='block';"
                + "clearTimeout(e._t);e._t=setTimeout(function(){e.style.display='none';e.className='toast';},2600);}"
                + "function req(u,cb){if(!window.fetch){cb(null);return;}fetch(u).then(function(r){return r.json()}).then(cb).catch(function(){cb(null)});}"
                + "function k(key){if(navigator.vibrate)navigator.vibrate(12);req('/api/remote?key='+encodeURIComponent(key),function(d){"
                + "if(!d)msg('m-remote',false,'连接电视失败');else if(!d.ok)msg('m-remote',false,d.error||'发送失败');});}"
                + "function tab(i){k('tab'+i);setTimeout(poll,500);}"
                + "function togglePad(){padMode=padMode==='touch'?'dpad':'touch';"
                + "document.getElementById('pad').style.display=padMode==='touch'?'flex':'none';"
                + "document.getElementById('dpad').style.display=padMode==='dpad'?'grid':'none';"
                + "document.getElementById('mode-sw').textContent=padMode==='touch'?'切换方向键':'切换触控板';"
                + "document.getElementById('mode-lbl').textContent=padMode==='touch'?'手势触控板 · 滑动切视频 / 进度':'传统方向键 · 精准菜单控制';}"
                + "function castNow(){var tx=document.getElementById('ctext').value.trim(),fr=document.getElementById('cfrom').value.trim();"
                + "if(!tx){msg('m-cast',false,'请先粘贴分享内容');return;}msg('m-cast',true,'正在解析并打开…');"
                + "fetch('/api/send',{method:'POST',headers:{'Content-Type':'application/x-www-form-urlencoded'},"
                + "body:'text='+encodeURIComponent(tx)+'&from='+encodeURIComponent(fr)})"
                + ".then(function(r){return r.json()}).then(function(d){msg('m-cast',d.ok,d.message||(d.ok?'已打开':'失败'));"
                + "if(d.ok){loadHist();poll();}}).catch(function(){msg('m-cast',false,'连接电视失败');});}"
                + "function castText(id){document.getElementById('ctext').value=id;castNow();}"
                + "function searchNow(){var q=document.getElementById('sq').value.trim();if(!q){msg('m-search',false,'请输入关键词');return;}"
                + "req('/api/search?q='+encodeURIComponent(q),function(d){msg('m-search',!!(d&&d.ok),d&&d.message||'失败');});}"
                + "function loadHist(){req('/api/inbox',function(list){var el=document.getElementById('hist');"
                + "if(!list||!list.length){el.innerHTML='<div class=\"hint\">暂无投送记录</div>';return;}var h='';"
                + "for(var i=0;i<Math.min(list.length,6);i++){h+='<div class=\"hrow\"><span>视频 '+list[i].id+' · '+(list[i].from||'手机')+'</span>"
                + "<button class=\"abtn\" onclick=\"castText(\\''+list[i].id+'\\')\">重播</button></div>';}el.innerHTML=h;});}"
                + "function refreshPlayback(){poll();msg('m-remote',true,'已刷新');}"
                + "function poll(){if(document.hidden)return;req('/api/status',function(s){if(!s)return;"
                + "document.getElementById('acct').textContent=s.account?('账号 · '+s.account):'未登录';"
                + "document.getElementById('dot').className='dot'+(s.playing==='1'?'':' idle');"
                + "document.getElementById('ntitle').textContent=s.title||'电视已连接';"
                + "document.getElementById('nsub').textContent=s.sub||'就绪';"
                + "var b=document.querySelectorAll('.tbtn');for(var i=0;i<b.length;i++){b[i].className=i===s.tab?'tbtn on':'tbtn';}});}"
                + "(function(){var pad=document.getElementById('pad'),sx=0,sy=0,st=0,last=0;"
                + "pad.addEventListener('touchstart',function(e){if(!e.touches[0])return;"
                + "sx=e.touches[0].clientX;sy=e.touches[0].clientY;st=Date.now();},{passive:true});"
                + "pad.addEventListener('touchcancel',function(){last=0;},{passive:true});"
                + "pad.addEventListener('touchend',function(e){if(!e.changedTouches[0])return;"
                + "var dx=e.changedTouches[0].clientX-sx,dy=e.changedTouches[0].clientY-sy,dt=Date.now()-st;"
                + "if(Math.abs(dx)<12&&Math.abs(dy)<12&&dt<260){var now=Date.now();"
                + "if(now-last<300){last=0;k('like');}else{last=now;setTimeout(function(){if(last===now)k('ok');},310);}return;}"
                + "last=0;"
                + "if(Math.abs(dy)>Math.abs(dx))k(dy<0?'down':'up');else k(dx>0?'right':'left');},{passive:true});})();"
                + "document.getElementById('sq').addEventListener('keydown',function(e){if(e.key==='Enter')searchNow();});"
                + "var nb=document.querySelectorAll('.nav button');"
                + "for(var i=0;i<nb.length;i++){nb[i].onclick=function(){showTab(this.getAttribute('data-t'));};}"
                + "showTab(cur);poll();setInterval(poll,2000);document.addEventListener('visibilitychange',poll);"
                + "</script></body></html>";
    }

    private String pageMsg(String title, String detail, boolean ok) {
        return "<!DOCTYPE html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>抖音TV</title><style>"
                + "body{margin:0;background:#090a0d;color:#f4f5f7;font-family:-apple-system,'PingFang SC',sans-serif;padding:24px}"
                + ".card{max-width:460px;margin:0 auto;background:#13151b;border:1px solid rgba(255,255,255,.11);border-radius:18px;padding:22px}"
                + "h2{margin:0 0 10px;font-size:18px}.red{color:#fe2c55}p{color:#8c93a3;font-size:14px;line-height:1.6}a{color:#f6f4ef}"
                + "</style></head><body><div class=\"card\"><h2>" + (ok ? "<span class=\"red\">✓</span> " : "")
                + esc(title) + "</h2><p>" + esc(detail) + "</p>"
                + "<p><a href=\"/\">返回遥控伴侣</a></p></div></body></html>";
    }

    private String statusJson() {
        String[] f = null;
        StatusListener sl = statusListener;
        if (sl != null) f = sl.statusFields();
        String account = f != null && f.length > 0 ? f[0] : "";
        String title = f != null && f.length > 1 ? f[1] : "";
        String sub = f != null && f.length > 2 ? f[2] : "";
        String tab = f != null && f.length > 3 && !f[3].isEmpty() ? f[3] : "-1";
        String playing = f != null && f.length > 4 ? f[4] : "0";
        return "{\"account\":\"" + escJson(account) + "\",\"title\":\"" + escJson(title)
                + "\",\"sub\":\"" + escJson(sub) + "\",\"tab\":" + tab + ",\"playing\":\"" + playing + "\"}";
    }

    private static String awemeIdFrom(String text) {
        if (text == null) return "";
        String t = text.trim();
        if (t.matches("\\d{6,22}")) return t;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("https?://[^\\s<>，。！？]+").matcher(t);
        while (m.find()) {
            String link = m.group();
            try {
                URL url = new URL(link);
                if (!isShareHost(url)) continue;
                String id = idIn(url.getFile());
                if (!id.isEmpty()) return id;
                // 只对 v.douyin.com 短链发请求：它必然重定向到视频页。
                // 主播主页、直播页这类没有 id 的链接直接跳过，免得从落地页里抓到别人的作品投错
                if (!"v.douyin.com".equalsIgnoreCase(url.getHost())) continue;
                // 让 OkHttp 跟完跳转，最终地址里带着 /video/<id>/，比自己逐跳读 Location 稳
                Http.Resp r = Http.get(link, null, null);
                id = idIn(r.url == null ? "" : r.url);
                if (!id.isEmpty()) return id;
                // 个别分享页直接回落地页 HTML，正文里再抓一次
                if (r.text != null) {
                    java.util.regex.Matcher p = PAGE_ID.matcher(r.text);
                    if (p.find()) return p.group(1);
                }
            } catch (Exception ignored) {
            }
        }
        return "";
    }

    /** 落地页 HTML 内联 JSON 里的视频 id。 */
    private static final java.util.regex.Pattern PAGE_ID =
            java.util.regex.Pattern.compile("\"aweme_id\"\\s*:\\s*\"(\\d{6,22})\"");

    private static boolean isShareHost(URL url) {
        if (!"https".equals(url.getProtocol()) || url.getUserInfo() != null
                || (url.getPort() != -1 && url.getPort() != 443)) return false;
        String host = url.getHost().toLowerCase(java.util.Locale.ROOT);
        return host.equals("v.douyin.com") || host.equals("www.douyin.com")
                || host.equals("douyin.com") || host.equals("www.iesdouyin.com");
    }

    private static String idIn(String path) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:/video/|[?&]modal_id=)(\\d{6,22})(?:[/?&#]|$)")
                .matcher(path);
        return m.find() ? m.group(1) : "";
    }

    public static String lanIp() {
        try {
            Enumeration<NetworkInterface> ifs = NetworkInterface.getNetworkInterfaces();
            for (NetworkInterface ni : Collections.list(ifs)) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
                    if (addr instanceof Inet4Address && addr.isSiteLocalAddress()) return addr.getHostAddress();
                }
            }
        } catch (Exception ignored) {
        }
        return "127.0.0.1";
    }
}
