package com.viadesk.launcher;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 局域网手机上传：车机上起一个临时 HTTP 服务，手机扫码打开网页选图上传。 */
public class LanUploadServer {
    public interface Listener { void onUpload(String name, File file); }

    public static final int MAX_BODY = 40 * 1024 * 1024;

    private final Context ctx;
    private ServerSocket server;
    private volatile boolean running;
    private int port;
    private Listener listener;

    public LanUploadServer(Context c) { ctx = c.getApplicationContext(); }

    public File uploadDir() {
        File d = new File(ctx.getFilesDir(), "uploads");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public int port() { return port; }

    public boolean isRunning() { return running; }

    public boolean start(Listener l) {
        if (running) { listener = l; return true; }
        listener = l;
        for (int p = 8765; p < 8785; p++) {
            try {
                server = new ServerSocket(p);
                port = p;
                running = true;
                break;
            } catch (Throwable ignored) { }
        }
        if (!running) return false;
        Thread t = new Thread(new Runnable() {
            public void run() {
                while (running) {
                    try {
                        final Socket s = server.accept();
                        Thread h = new Thread(new Runnable() {
                            public void run() { handle(s); }
                        });
                        h.setDaemon(true);
                        h.start();
                    } catch (Throwable e) {
                        if (!running) break;
                    }
                }
            }
        }, "lan-upload");
        t.setDaemon(true);
        t.start();
        return true;
    }

    public void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (Throwable ignored) { }
        server = null;
    }

    // ── HTTP ──

    private void handle(Socket s) {
        try {
            s.setSoTimeout(15000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();

            ByteArrayOutputStream hbuf = new ByteArrayOutputStream();
            byte[] last = new byte[4];
            int b;
            while ((b = in.read()) != -1) {
                hbuf.write(b);
                last[0] = last[1]; last[1] = last[2]; last[2] = last[3]; last[3] = (byte) b;
                if (last[0] == '\r' && last[1] == '\n' && last[2] == '\r' && last[3] == '\n') break;
                if (hbuf.size() > 65536) break;
            }
            String head = new String(hbuf.toByteArray(), "UTF-8");
            String[] lines = head.split("\r\n");
            if (lines.length == 0) return;
            String[] rl = lines[0].split(" ");
            String method = rl.length > 0 ? rl[0] : "";
            String path = rl.length > 1 ? rl[1] : "/";
            String ctype = "";
            int clen = 0;
            for (int i = 1; i < lines.length; i++) {
                String ln = lines[i];
                int c = ln.indexOf(':');
                if (c <= 0) continue;
                String k = ln.substring(0, c).trim().toLowerCase(Locale.US);
                String v = ln.substring(c + 1).trim();
                if (k.equals("content-type")) ctype = v;
                else if (k.equals("content-length")) { try { clen = Integer.parseInt(v); } catch (Throwable ignored) { } }
            }

            if ("GET".equals(method) && path.startsWith("/")) {
                if (path.startsWith("/favicon")) {
                    respond(out, 204, "text/plain", "");
                } else {
                    respond(out, 200, "text/html; charset=utf-8", pageHtml());
                }
            } else if ("POST".equals(method) && path.startsWith("/upload")) {
                if (clen <= 0 || clen > MAX_BODY) {
                    respond(out, 413, "text/html; charset=utf-8", resultHtml(null, "文件太大（上限 40MB）"));
                    return;
                }
                byte[] body = new byte[clen];
                int got = 0;
                while (got < clen) {
                    int n = in.read(body, got, clen - got);
                    if (n <= 0) break;
                    got += n;
                }
                List<String> names = saveMultipart(ctype, body, got);
                respond(out, 200, "text/html; charset=utf-8", resultHtml(names, null));
            } else {
                respond(out, 404, "text/plain; charset=utf-8", "not found");
            }
            out.flush();
        } catch (Throwable ignored) {
        } finally {
            try { s.close(); } catch (Throwable ignored) { }
        }
    }

    private List<String> saveMultipart(String ctype, byte[] body, int len) {
        List<String> saved = new ArrayList<String>();
        String boundary = null;
        if (ctype != null) {
            int bi = ctype.toLowerCase(Locale.US).indexOf("boundary=");
            if (bi >= 0) {
                boundary = ctype.substring(bi + 9).trim();
                int sc = boundary.indexOf(';');
                if (sc >= 0) boundary = boundary.substring(0, sc);
                if (boundary.startsWith("\"") && boundary.endsWith("\"") && boundary.length() > 1) {
                    boundary = boundary.substring(1, boundary.length() - 1);
                }
            }
        }
        if (boundary == null || boundary.length() == 0) return saved;
        byte[] bd = ("--" + boundary).getBytes();
        byte[] crlfcrlf = {'\r', '\n', '\r', '\n'};
        int pos = indexOf(body, bd, 0, len);
        int idx = 0;
        while (pos >= 0) {
            int partStart = pos + bd.length;
            if (partStart + 2 <= len && body[partStart] == '-' && body[partStart + 1] == '-') break;
            if (partStart + 2 <= len && body[partStart] == '\r' && body[partStart + 1] == '\n') partStart += 2;
            int next = indexOf(body, bd, partStart, len);
            if (next < 0) break;
            int partEnd = next - 2;
            if (partEnd < partStart) { pos = next; continue; }
            int sep = indexOf(body, crlfcrlf, partStart, partEnd);
            if (sep >= 0) {
                String phead = new String(body, partStart, sep - partStart, java.nio.charset.Charset.forName("UTF-8"));
                String fn = null;
                int fi = phead.indexOf("filename=\"");
                if (fi >= 0) {
                    int start = fi + 10;
                    int e = phead.indexOf('"', start);
                    if (e > start) fn = phead.substring(start, e);
                }
                if (fn != null && fn.length() > 0) {
                    int dataStart = sep + 4;
                    int dataLen = partEnd - dataStart;
                    if (dataLen > 0) {
                        String ext = extOf(fn);
                        String name = "up_" + System.currentTimeMillis() + "_" + (idx++) + ext;
                        File f = new File(uploadDir(), name);
                        try {
                            FileOutputStream fo = new FileOutputStream(f);
                            try { fo.write(body, dataStart, dataLen); } finally { fo.close(); }
                            saved.add(name);
                            final String fname = name;
                            final File ff = f;
                            if (listener != null) {
                                try { listener.onUpload(fname, ff); } catch (Throwable ignored) { }
                            }
                        } catch (Throwable ignored) { }
                    }
                }
            }
            pos = next;
        }
        return saved;
    }

    private static String extOf(String fn) {
        int dot = fn.lastIndexOf('.');
        if (dot >= 0 && dot < fn.length() - 1) {
            String e = fn.substring(dot).toLowerCase(Locale.US);
            if (e.equals(".jpg") || e.equals(".jpeg") || e.equals(".png") || e.equals(".webp") || e.equals(".gif") || e.equals(".bmp")) {
                return e;
            }
        }
        return ".jpg";
    }

    private static int indexOf(byte[] data, byte[] pat, int from, int to) {
        outer:
        for (int i = from; i <= to - pat.length; i++) {
            for (int j = 0; j < pat.length; j++) if (data[i + j] != pat[j]) continue outer;
            return i;
        }
        return -1;
    }

    private static void respond(OutputStream out, int code, String type, String body) throws Exception {
        byte[] bytes = body.getBytes("UTF-8");
        String head = "HTTP/1.1 " + code + (code == 200 ? " OK" : "") + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes("UTF-8"));
        out.write(bytes);
    }

    private String pageHtml() {
        return "<!doctype html><html><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>岁岁长安 Desk 上传</title>"
                + "<style>body{font-family:sans-serif;margin:24px;background:#f4f6f8;color:#222}"
                + "h2{font-size:20px}"
                + "form{background:#fff;border-radius:14px;padding:18px;box-shadow:0 2px 8px rgba(0,0,0,.08)}"
                + "input[type=file]{display:block;margin:14px 0;width:100%;font-size:15px}"
                + "button{width:100%;padding:12px;font-size:16px;border:0;border-radius:10px;background:#2ba7a2;color:#fff}"
                + "p{color:#666;font-size:13px}</style></head><body>"
                + "<h2>岁岁长安 Desk · 上传图片</h2>"
                + "<form method='post' action='/upload' enctype='multipart/form-data'>"
                + "<input type='file' name='file' accept='image/*' multiple>"
                + "<button type='submit'>上传</button></form>"
                + "<p>选好图片后点上传；然后在车机上点「已上传的图片」设为壁纸。</p>"
                + "</body></html>";
    }

    private String resultHtml(List<String> names, String err) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><html><head><meta charset='utf-8'>")
                .append("<meta name='viewport' content='width=device-width,initial-scale=1'>")
                .append("<title>上传结果</title></head>")
                .append("<body style='font-family:sans-serif;margin:24px'>");
        if (err != null) sb.append("<h2>上传失败</h2><p>").append(err).append("</p>");
        else if (names != null && !names.isEmpty()) {
            sb.append("<h2>已上传 ").append(names.size()).append(" 张</h2><ul>");
            for (String n : names) sb.append("<li>").append(n).append("</li>");
            sb.append("</ul>");
        } else {
            sb.append("<p>没有收到文件</p>");
        }
        sb.append("<p><a href='/'>继续上传</a></p></body></html>");
        return sb.toString();
    }
}
