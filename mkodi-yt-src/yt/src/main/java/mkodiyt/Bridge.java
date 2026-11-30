package mkodiyt;

import org.json.JSONArray;
import org.json.JSONObject;
import org.schabi.newpipe.extractor.Image;
import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.channel.ChannelInfo;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs;
import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler;
import org.schabi.newpipe.extractor.localization.ContentCountry;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.search.SearchInfo;
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.AudioTrackType;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * "Gói YouTube" của mkodi (phần Âm nhạc - chỉ nghe tiếng).
 *
 * mkodi tải file gói này về rồi gọi (qua reflection):
 *   String mkodiyt.Bridge.call(String lệnh, String thamSốJson)
 * Kết quả là chuỗi JSON, các trường giống hệt phần NewPipe có sẵn trong mkodi:
 *   ping                 -> {"v":API, "extractor":"<bản NewPipeExtractor>"}
 *   search  {query}      -> [ {url,title,uploader,uploaderUrl,thumb,duration,live}, ... ]
 *   suggest {query}      -> [ "gợi ý", ... ]
 *   channel {url}        -> {name, avatar, items:[...]}
 *   stream  {url}        -> {url, userAgent, uploader, uploaderUrl, title, related:[...]}
 * Lỗi -> ném Exception (mkodi sẽ dùng NewPipe có sẵn trong app).
 *
 * KHÔNG đổi tên lớp / hàm / các trường trả về (mkodi đã cài trên máy người dùng đang dùng đúng các tên này).
 */
public final class Bridge {
    /** Phiên bản "giao tiếp" với mkodi. Chỉ tăng khi đổi cách gọi (mkodi cũ sẽ bỏ qua gói mới hơn). */
    public static final int API = 1;
    /** Bản NewPipeExtractor dùng để build (workflow ghi vào khi build) */
    public static String extractor = BuildInfo.EXTRACTOR;

    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0";
    private static volatile boolean inited = false;

    private Bridge() {
    }

    private static synchronized void ensureInit() {
        if (inited) return;
        NewPipe.init(SimpleDownloader.INSTANCE, new Localization("vi", "VN"), new ContentCountry("VN"));
        inited = true;
    }

    public static int api() {
        return API;
    }

    /** Thử nhanh trên máy: dalvikvm -cp yt.apk mkodiyt.Bridge search "son tung" */
    public static void main(String[] args) throws Exception {
        final String method = args.length > 0 ? args[0] : "ping";
        final String arg = args.length > 1 ? args[1] : "";
        final JSONObject a = new JSONObject();
        if (method.equals("stream") || method.equals("channel")) a.put("url", arg);
        else a.put("query", arg);
        final String out = call(method, a.toString());
        System.out.println(out.length() > 1500 ? out.substring(0, 1500) + "..." : out);
    }

    public static String call(String method, String argsJson) throws Exception {
        final JSONObject a = new JSONObject(argsJson == null || argsJson.isEmpty() ? "{}" : argsJson);
        if ("ping".equals(method)) {
            return new JSONObject().put("v", API).put("extractor", extractor).toString();
        }
        ensureInit();
        final StreamingService yt = ServiceList.YouTube;
        switch (method) {
            case "search": {
                final String q = a.optString("query", "");
                final SearchInfo info = SearchInfo.getInfo(yt, yt.getSearchQHFactory().fromQuery(
                        q, Collections.singletonList("videos"), ""));
                return items(info.getRelatedItems()).toString();
            }
            case "suggest": {
                final String q = a.optString("query", "");
                return new JSONArray(yt.getSuggestionExtractor().suggestionList(q)).toString();
            }
            case "channel": {
                final String url = a.optString("url", "");
                final ChannelInfo ci = ChannelInfo.getInfo(yt, url);
                ListLinkHandler videosTab = null;
                for (ListLinkHandler tab : ci.getTabs()) {
                    if (tab.getContentFilters().contains(ChannelTabs.VIDEOS)) {
                        videosTab = tab;
                        break;
                    }
                }
                final JSONObject out = new JSONObject();
                out.put("name", ci.getName() == null ? "" : ci.getName());
                out.put("avatar", pickImage(ci.getAvatars(), 240));
                out.put("items", videosTab != null
                        ? items(ChannelTabInfo.getInfo(yt, videosTab).getRelatedItems()) : new JSONArray());
                return out.toString();
            }
            case "stream": {
                final String url = a.optString("url", "");
                final StreamInfo info = StreamInfo.getInfo(yt, url);
                AudioStream best = null;
                for (AudioStream s : info.getAudioStreams()) {
                    if (!s.isUrl() || s.getDeliveryMethod() != DeliveryMethod.PROGRESSIVE_HTTP) continue;
                    // Bỏ các bản lồng tiếng tự động, giữ tiếng gốc
                    final AudioTrackType tt = s.getAudioTrackType();
                    if (tt != null && tt != AudioTrackType.ORIGINAL) continue;
                    if (best == null || better(s, best)) best = s;
                }
                String streamUrl = best != null ? best.getContent() : null;
                if (streamUrl == null || streamUrl.isEmpty()) streamUrl = info.getHlsUrl();
                if (streamUrl == null || streamUrl.isEmpty()) throw new IOException("Không có luồng tiếng phát được");
                final JSONObject out = new JSONObject();
                out.put("url", streamUrl);
                out.put("userAgent", userAgentFor(streamUrl));
                out.put("uploader", info.getUploaderName() == null ? "" : info.getUploaderName());
                out.put("uploaderUrl", info.getUploaderUrl() == null ? "" : info.getUploaderUrl());
                out.put("title", info.getName() == null ? "" : info.getName());
                JSONArray related;
                try {
                    related = items(info.getRelatedItems());
                } catch (Throwable ignored) {
                    related = new JSONArray();
                }
                out.put("related", related);
                return out.toString();
            }
            default:
                throw new UnsupportedOperationException(method);
        }
    }

    /** Ưu tiên m4a (máy cũ phát ổn), rồi bitrate cao hơn. */
    private static boolean better(AudioStream a, AudioStream b) {
        final boolean am = a.getFormat() == MediaFormat.M4A;
        final boolean bm = b.getFormat() == MediaFormat.M4A;
        if (am != bm) return am;
        return a.getAverageBitrate() > b.getAverageBitrate();
    }

    /** User-Agent phải khớp kiểu máy đã xin link, sai là YouTube chặn (403). */
    private static String userAgentFor(String url) {
        try {
            if (YoutubeParsingHelper.isVisionOsStreamingUrl(url)) {
                return YoutubeParsingHelper.getVisionOsUserAgent(null);
            }
        } catch (Throwable ignored) {
        }
        return DESKTOP_UA;
    }

    private static JSONArray items(List<? extends InfoItem> list) throws Exception {
        final JSONArray out = new JSONArray();
        if (list == null) return out;
        for (InfoItem it : list) {
            if (!(it instanceof StreamInfoItem)) continue;
            final StreamInfoItem s = (StreamInfoItem) it;
            final StreamType t = s.getStreamType();
            final JSONObject m = new JSONObject();
            m.put("url", s.getUrl() == null ? "" : s.getUrl());
            m.put("title", s.getName() == null ? "" : s.getName());
            m.put("uploader", s.getUploaderName() == null ? "" : s.getUploaderName());
            m.put("uploaderUrl", s.getUploaderUrl() == null ? "" : s.getUploaderUrl());
            m.put("thumb", pickImage(s.getThumbnails(), 360));
            m.put("duration", s.getDuration());
            m.put("live", t == StreamType.LIVE_STREAM || t == StreamType.AUDIO_LIVE_STREAM);
            out.put(m);
        }
        return out;
    }

    /** Chọn ảnh có chiều cao gần [target] nhất. */
    private static String pickImage(List<Image> imgs, int target) {
        if (imgs == null || imgs.isEmpty()) return "";
        Image best = imgs.get(0);
        int bestDiff = Integer.MAX_VALUE;
        for (Image i : imgs) {
            final int h = i.getHeight();
            final int d = h <= 0 ? 10000 : Math.abs(h - target);
            if (d < bestDiff) {
                bestDiff = d;
                best = i;
            }
        }
        return best.getUrl();
    }

    /** Bộ tải trang tối giản cho NewPipeExtractor (HttpURLConnection có sẵn của Android). */
    static final class SimpleDownloader extends Downloader {
        static final SimpleDownloader INSTANCE = new SimpleDownloader();

        @Override
        public Response execute(Request request) throws IOException, ReCaptchaException {
            final HttpURLConnection c = (HttpURLConnection) new URL(request.url()).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(25000);
            c.setInstanceFollowRedirects(true);
            c.setRequestMethod(request.httpMethod());
            c.setRequestProperty("User-Agent", DESKTOP_UA);
            for (Map.Entry<String, List<String>> h : request.headers().entrySet()) {
                if (h.getKey() == null) continue;
                if ("accept-encoding".equalsIgnoreCase(h.getKey())) continue;
                boolean first = true;
                for (String v : h.getValue()) {
                    if (first) c.setRequestProperty(h.getKey(), v);
                    else c.addRequestProperty(h.getKey(), v);
                    first = false;
                }
            }
            final byte[] data = request.dataToSend();
            if (data != null) {
                c.setDoOutput(true);
                try (OutputStream os = c.getOutputStream()) {
                    os.write(data);
                }
            }
            final int code = c.getResponseCode();
            if (code == 429) {
                c.disconnect();
                throw new ReCaptchaException("YouTube yêu cầu xác minh (429)", request.url());
            }
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String body = "";
            if (is != null) {
                if ("gzip".equalsIgnoreCase(c.getContentEncoding())) is = new GZIPInputStream(is);
                final ByteArrayOutputStream bo = new ByteArrayOutputStream();
                final byte[] buf = new byte[16384];
                int n;
                while ((n = is.read(buf)) != -1) bo.write(buf, 0, n);
                is.close();
                body = new String(bo.toByteArray(), StandardCharsets.UTF_8);
            }
            final Map<String, List<String>> headers = new HashMap<>();
            for (Map.Entry<String, List<String>> h : c.getHeaderFields().entrySet()) {
                if (h.getKey() != null) headers.put(h.getKey(), h.getValue());
            }
            final String latest = c.getURL().toString();
            final String message = c.getResponseMessage();
            c.disconnect();
            return new Response(code, message, headers, body, latest);
        }
    }
}
