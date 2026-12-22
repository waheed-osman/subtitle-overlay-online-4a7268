package com.movietranslator.overlay_native;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Locale;

/** تحويل الكلام لنص عبر Groq Whisper API ثم ترجمته للعربية (Google Translate مجاني + Groq GPT-OSS بديل). */
final class OnlineTranscriber {
    private OnlineTranscriber() {}

    static final class Result {
        final String original;
        final String translated;
        Result(String original, String translated) {
            this.original = original;
            this.translated = translated;
        }
    }

    /** يحوّل PCM 16kHz 16-bit mono إلى WAV بالذاكرة ويرسل لـ Groq Whisper ثم يترجم للعربية. */
    static Result transcribeAndTranslate(short[] pcm, int sampleCount, String srcLang, String apiKey) throws Exception {
        if (apiKey == null || apiKey.trim().isEmpty()) {
            throw new IllegalStateException("مفتاح Groq API غير موجود");
        }
        String key = apiKey.trim();
        byte[] wav = encodeWav(pcm, sampleCount, 16000);
        String transcript = callWhisperWithFallback(wav, srcLang, key);
        if (transcript == null) return null;
        transcript = transcript.trim();
        if (isHallucination(transcript)) return null;

        // إذا كان النص أصلاً عربياً لا داعي لإعادة ترجمته
        if (containsArabic(transcript)) {
            return new Result(transcript, transcript);
        }

        // 1) ترجمة فورية سريعة ومجانية بدون استهلاك حصة Groq
        String arabic = callGoogleTranslate(transcript, srcLang);
        // 2) بديل عبر Groq GPT-OSS-20B (بديل llama-3.1-8b-instant المتوقف على الباقة المجانية منذ أغسطس 2026)
        if (!isValidArabic(arabic)) {
            arabic = callGroqTranslate(transcript, key, "openai/gpt-oss-20b");
        }
        // 3) بديل ثالث عبر Groq GPT-OSS-120B
        if (!isValidArabic(arabic)) {
            arabic = callGroqTranslate(transcript, key, "openai/gpt-oss-120b");
        }
        if (!isValidArabic(arabic)) {
            // لا نعرض إنجليزي خام على الشاشة في الوضع العربي الحصري
            return null;
        }
        return new Result(transcript, arabic.trim());
    }

    private static boolean containsArabic(String s) {
        if (s == null) return false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= '\u0600' && ch <= '\u06FF') return true;
        }
        return false;
    }

    private static boolean isValidArabic(String s) {
        return s != null && !s.trim().isEmpty() && containsArabic(s);
    }

    private static byte[] encodeWav(short[] pcm, int sampleCount, int sampleRate) {
        int dataLen = sampleCount * 2;
        byte[] out = new byte[44 + dataLen];
        // RIFF header
        out[0] = 'R'; out[1] = 'I'; out[2] = 'F'; out[3] = 'F';
        writeIntLE(out, 4, 36 + dataLen);
        out[8] = 'W'; out[9] = 'A'; out[10] = 'V'; out[11] = 'E';
        // fmt chunk
        out[12] = 'f'; out[13] = 'm'; out[14] = 't'; out[15] = ' ';
        writeIntLE(out, 16, 16);
        writeShortLE(out, 20, 1); // PCM
        writeShortLE(out, 22, 1); // Mono
        writeIntLE(out, 24, sampleRate);
        writeIntLE(out, 28, sampleRate * 2);
        writeShortLE(out, 32, 2);
        writeShortLE(out, 34, 16);
        // data chunk
        out[36] = 'd'; out[37] = 'a'; out[38] = 't'; out[39] = 'a';
        writeIntLE(out, 40, dataLen);

        int idx = 44;
        for (int i = 0; i < sampleCount; i++) {
            short s = pcm[i];
            out[idx++] = (byte) (s & 0xFF);
            out[idx++] = (byte) ((s >> 8) & 0xFF);
        }
        return out;
    }

    private static void writeIntLE(byte[] buf, int off, int v) {
        buf[off] = (byte) (v & 0xFF);
        buf[off + 1] = (byte) ((v >> 8) & 0xFF);
        buf[off + 2] = (byte) ((v >> 16) & 0xFF);
        buf[off + 3] = (byte) ((v >> 24) & 0xFF);
    }

    private static void writeShortLE(byte[] buf, int off, int v) {
        buf[off] = (byte) (v & 0xFF);
        buf[off + 1] = (byte) ((v >> 8) & 0xFF);
    }

    private static String callWhisperWithFallback(byte[] wav, String srcLang, String apiKey) throws Exception {
        try {
            return callWhisper(wav, srcLang, apiKey, "whisper-large-v3-turbo");
        } catch (RateLimitException e) {
            return callWhisper(wav, srcLang, apiKey, "whisper-large-v3");
        }
    }

    static final class RateLimitException extends Exception {
        RateLimitException(String msg) { super(msg); }
    }

    private static String callWhisper(byte[] wav, String srcLang, String apiKey, String modelName) throws Exception {
        String boundary = "----SubtitleOverlay" + System.currentTimeMillis();
        HttpURLConnection c = (HttpURLConnection) new URL(
                "https://api.groq.com/openai/v1/audio/transcriptions").openConnection();
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        c.setRequestProperty("Authorization", "Bearer " + apiKey);
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);

        try (DataOutputStream dos = new DataOutputStream(c.getOutputStream())) {
            writeField(dos, boundary, "model", modelName);
            writeField(dos, boundary, "response_format", "json");
            if (srcLang != null && !srcLang.trim().isEmpty()) {
                writeField(dos, boundary, "language", srcLang.trim());
            }
            dos.writeBytes("--" + boundary + "\r\n");
            dos.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"audio.wav\"\r\n");
            dos.writeBytes("Content-Type: audio/wav\r\n\r\n");
            dos.write(wav);
            dos.writeBytes("\r\n--" + boundary + "--\r\n");
            dos.flush();
        }

        int code = c.getResponseCode();
        String body = readAll(code >= 200 && code < 300 ? c.getInputStream() : c.getErrorStream());
        c.disconnect();
        if (code == 429) {
            throw new RateLimitException("تم الوصول مؤقتاً لحد الاستخدام المجاني في Groq — جاري التهدئة تلقائياً...");
        }
        if (code < 200 || code >= 300) {
            throw new IllegalStateException("خطأ من Groq Whisper (" + code + "): " + shortMsg(body));
        }
        JSONObject j = new JSONObject(body);
        return j.optString("text", "");
    }

    private static String callGoogleTranslate(String text, String srcLang) {
        HttpURLConnection c = null;
        try {
            String sl = (srcLang != null && !srcLang.trim().isEmpty()) ? srcLang.trim() : "auto";
            String q = URLEncoder.encode(text, "UTF-8");
            String urlStr = "https://translate.googleapis.com/translate_a/single?client=gtx&sl="
                    + sl + "&tl=ar&dt=t&q=" + q;
            c = (HttpURLConnection) new URL(urlStr).openConnection();
            c.setRequestMethod("GET");
            c.setConnectTimeout(6000);
            c.setReadTimeout(8000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0");

            int code = c.getResponseCode();
            if (code < 200 || code >= 300) return null;
            String body = readAll(c.getInputStream());
            JSONArray outer = new JSONArray(body);
            JSONArray parts = outer.optJSONArray(0);
            if (parts == null) return null;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONArray seg = parts.optJSONArray(i);
                if (seg != null && seg.length() > 0 && !seg.isNull(0)) {
                    sb.append(seg.optString(0, ""));
                }
            }
            String out = sb.toString().trim();
            return out.isEmpty() ? null : out;
        } catch (Exception ignored) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String callGroqTranslate(String text, String apiKey, String modelName) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(
                    "https://api.groq.com/openai/v1/chat/completions").openConnection();
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setRequestProperty("Authorization", "Bearer " + apiKey);
            c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");

            JSONObject req = new JSONObject();
            req.put("model", modelName);
            req.put("temperature", 0.2);
            req.put("max_tokens", 256);
            req.put("reasoning_format", "hidden");

            JSONArray msgs = new JSONArray();
            JSONObject sys = new JSONObject();
            sys.put("role", "system");
            sys.put("content",
                    "You are a professional Arabic movie subtitle translator. Translate the given dialogue into natural, concise, fluent Arabic. Output ONLY the Arabic translation without quotes, explanations, or extra text.");
            msgs.put(sys);

            JSONObject usr = new JSONObject();
            usr.put("role", "user");
            usr.put("content", text);
            msgs.put(usr);

            req.put("messages", msgs);
            byte[] payload = req.toString().getBytes("UTF-8");
            try (OutputStream os = c.getOutputStream()) {
                os.write(payload);
                os.flush();
            }

            int code = c.getResponseCode();
            if (code < 200 || code >= 300) return null;
            String body = readAll(c.getInputStream());
            JSONObject j = new JSONObject(body);
            JSONArray choices = j.optJSONArray("choices");
            if (choices != null && choices.length() > 0) {
                JSONObject msg = choices.optJSONObject(0).optJSONObject("message");
                if (msg != null) {
                    String out = msg.optString("content", "").trim();
                    out = out.replaceAll("(?s)<think>.*?</think>", "").trim();
                    return out.isEmpty() ? null : out;
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
        return null;
    }

    private static void writeField(DataOutputStream dos, String boundary, String name, String value) throws Exception {
        dos.writeBytes("--" + boundary + "\r\n");
        dos.writeBytes("Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n");
        dos.write(value.getBytes("UTF-8"));
        dos.writeBytes("\r\n");
    }

    private static String readAll(InputStream is) throws Exception {
        if (is == null) return "";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return bos.toString("UTF-8");
    }

    private static String shortMsg(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').trim();
        return t.length() > 140 ? t.substring(0, 140) : t;
    }

    private static boolean isHallucination(String text) {
        if (text.length() < 2) return true;
        String lower = text.toLowerCase(Locale.US).replaceAll("[.,!?\"'\\[\\]()\\s]+", " ").trim();
        if (lower.isEmpty()) return true;
        return lower.equals("thank you")
                || lower.equals("thanks for watching")
                || lower.equals("thank you for watching")
                || lower.equals("music")
                || lower.equals("subtitles by")
                || lower.equals("you")
                || lower.equals("bye")
                || lower.equals("silence")
                || lower.equals("ha ha ha")
                || lower.equals("haha")
                || lower.equals("hahaha")
                || lower.equals("oh")
                || lower.equals("uh")
                || lower.equals("hmm");
    }
}
