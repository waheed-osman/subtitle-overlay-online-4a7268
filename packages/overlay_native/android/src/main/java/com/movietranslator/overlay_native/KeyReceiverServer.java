package com.movietranslator.overlay_native;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.Enumeration;

/** خادم HTTP محلي خفيف على الواي فاي لاستلام مفتاح Groq من الموبايل إلى الشاشة بدون كتابة بالريموت. */
final class KeyReceiverServer {
    private static volatile ServerSocket serverSocket;
    private static volatile Thread serverThread;
    private static volatile boolean running = false;
    private static volatile String activeUrl = "";
    private static volatile String receivedKey = "";

    private KeyReceiverServer() {}

    static synchronized String start() throws Exception {
        stop();
        String ip = getLocalIpv4();
        if (ip == null || ip.isEmpty()) {
            throw new IllegalStateException("تأكد إن الشاشة متصلة بالواي فاي أولاً.");
        }
        ServerSocket ss = null;
        int port = 8765;
        for (int p = 8765; p <= 8775; p++) {
            try {
                ss = new ServerSocket(p);
                port = p;
                break;
            } catch (Exception ignored) {}
        }
        if (ss == null) {
            throw new IllegalStateException("تعذّر فتح منفذ محلي على الشاشة.");
        }
        serverSocket = ss;
        receivedKey = "";
        activeUrl = "http://" + ip + ":" + port;
        running = true;

        final ServerSocket socketRef = ss;
        serverThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running && !socketRef.isClosed()) {
                    try {
                        Socket client = socketRef.accept();
                        handleClient(client);
                    } catch (Exception ignored) {
                        if (!running) break;
                    }
                }
                running = false;
            }
        });
        serverThread.setDaemon(true);
        serverThread.start();
        return activeUrl;
    }

    static synchronized void stop() {
        running = false;
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            try { ss.close(); } catch (Exception ignored) {}
        }
        activeUrl = "";
    }

    static boolean isRunning() {
        return running;
    }

    static String getUrl() {
        return activeUrl;
    }

    static String consumeReceivedKey() {
        String k = receivedKey;
        if (k != null && !k.isEmpty()) {
            receivedKey = "";
            return k;
        }
        return "";
    }

    private static void handleClient(Socket client) {
        try {
            client.setSoTimeout(5000);
            InputStream in = client.getInputStream();
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            String requestLine = br.readLine();
            if (requestLine == null || requestLine.isEmpty()) {
                client.close();
                return;
            }
            int contentLength = 0;
            String line;
            while ((line = br.readLine()) != null && !line.isEmpty()) {
                String lower = line.toLowerCase();
                if (lower.startsWith("content-length:")) {
                    try {
                        contentLength = Integer.parseInt(line.substring(15).trim());
                    } catch (Exception ignored) {}
                }
            }

            OutputStream out = client.getOutputStream();
            if (requestLine.startsWith("POST ")) {
                char[] buf = new char[Math.max(0, Math.min(contentLength, 4096))];
                int readTotal = 0;
                while (readTotal < buf.length) {
                    int n = br.read(buf, readTotal, buf.length - readTotal);
                    if (n <= 0) break;
                    readTotal += n;
                }
                String body = new String(buf, 0, readTotal);
                String extracted = extractKey(body);
                if (extracted.isEmpty()) {
                    sendHtml(out, "400 Bad Request", buildFormPage("الرجاء لصق مفتاح صحيح أولاً."));
                } else {
                    receivedKey = extracted;
                    Bridge.apiKey = extracted;
                    sendHtml(out, "200 OK", buildSuccessPage());
                    // إغلاق الخادم تلقائياً بعد لحظة قصيرة من تأكيد الاستلام
                    new Thread(new Runnable() {
                        @Override
                        public void run() {
                            try { Thread.sleep(1200); } catch (Exception ignored) {}
                            stop();
                        }
                    }).start();
                }
            } else {
                sendHtml(out, "200 OK", buildFormPage(""));
            }
            out.flush();
            client.close();
        } catch (Exception ignored) {
            try { client.close(); } catch (Exception ignore2) {}
        }
    }

    private static String extractKey(String body) {
        if (body == null) return "";
        String t = body.trim();
        if (t.contains("key=")) {
            String[] parts = t.split("&");
            for (String p : parts) {
                if (p.startsWith("key=")) {
                    try {
                        return URLDecoder.decode(p.substring(4), "UTF-8").trim();
                    } catch (Exception ignored) {
                        return p.substring(4).trim();
                    }
                }
            }
        }
        return t;
    }

    private static void sendHtml(OutputStream out, String status, String html) throws Exception {
        byte[] bytes = html.getBytes("UTF-8");
        String headers = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: text/html; charset=UTF-8\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(headers.getBytes("UTF-8"));
        out.write(bytes);
    }

    private static String buildFormPage(String err) {
        String errHtml = (err == null || err.isEmpty())
                ? ""
                : "<p style='color:#ff8a80;font-weight:bold;'>" + err + "</p>";
        return "<!DOCTYPE html><html lang='ar' dir='rtl'><head><meta charset='UTF-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>إرسال مفتاح Groq للشاشة</title>"
                + "<style>body{font-family:sans-serif;background:#0f172a;color:#f8fafc;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0;padding:16px;}"
                + ".card{background:#1e293b;border-radius:16px;padding:24px;max-width:420px;width:100%;box-shadow:0 8px 30px rgba(0,0,0,.4);}"
                + "h2{margin-top:0;font-size:20px;color:#38bdf8;}"
                + "textarea{width:100%;box-sizing:border-box;min-height:92px;border-radius:10px;border:1px solid #475569;background:#0f172a;color:#fff;padding:12px;font-size:15px;direction:ltr;}"
                + "button{width:100%;margin-top:14px;padding:14px;border:none;border-radius:10px;background:#0284c7;color:#fff;font-size:17px;font-weight:bold;cursor:pointer;}"
                + "</style></head><body><div class='card'>"
                + "<h2>إرسال مفتاح Groq للشاشة</h2>"
                + "<p style='color:#cbd5e1;font-size:14px;'>الصق مفتاح Groq API هنا واضغط إرسال، وهيتحفظ تلقائياً في الشاشة.</p>"
                + errHtml
                + "<form method='POST' action='/key'>"
                + "<textarea name='key' placeholder='gsk_...' required></textarea>"
                + "<button type='submit'>إرسال المفتاح للشاشة</button>"
                + "</form></div></body></html>";
    }

    private static String buildSuccessPage() {
        return "<!DOCTYPE html><html lang='ar' dir='rtl'><head><meta charset='UTF-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>تم الإرسال</title>"
                + "<style>body{font-family:sans-serif;background:#0f172a;color:#f8fafc;display:flex;align-items:center;justify-content:center;min-height:100vh;margin:0;padding:16px;}"
                + ".card{background:#1e293b;border-radius:16px;padding:28px;max-width:420px;width:100%;text-align:center;}"
                + "h2{color:#4ade80;margin:0 0 8px;}p{color:#cbd5e1;margin:0;}</style></head>"
                + "<body><div class='card'><h2>تم الإرسال وحفظ المفتاح ✅</h2>"
                + "<p>المفتاح ظهر على الشاشة واتحفظ خلاص. تقدر تقفل الصفحة دي الآن.</p>"
                + "</div></body></html>";
    }

    private static String getLocalIpv4() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces.hasMoreElements()) {
                NetworkInterface iface = ifaces.nextElement();
                if (!iface.isUp() || iface.isLoopback()) continue;
                Enumeration<InetAddress> addrs = iface.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress() && !addr.isLinkLocalAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {}
        return "";
    }
}
