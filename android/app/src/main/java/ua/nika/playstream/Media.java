package ua.nika.playstream;

import android.content.Context;
import android.net.Uri;

import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.dash.DashMediaSource;
import androidx.media3.exoplayer.dash.DefaultDashChunkSource;
import androidx.media3.exoplayer.dash.manifest.DashManifest;
import androidx.media3.exoplayer.dash.manifest.DashManifestParser;
import androidx.media3.exoplayer.hls.HlsMediaSource;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.MergingMediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;

import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeOtfDashManifestCreator;
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.Stream;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.extractor.stream.VideoStream;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/**
 * Готує джерело для програвача з даних YouTube. Спосіб такий самий, як у NewPipe (GPL):
 * для окремих потоків відео і звуку створюється DASH-маніфест, мережа — через YtDataSource.
 */
final class Media {
    private Media() { }

    private static YtDataSource.Factory dash() {
        return new YtDataSource.Factory().setRangeParameterEnabled(true).setRnParameterEnabled(true);
    }

    private static YtDataSource.Factory progressive() {
        return new YtDataSource.Factory().setRangeParameterEnabled(false).setRnParameterEnabled(true);
    }

    private static YtDataSource.Factory hls() {
        return new YtDataSource.Factory().setRangeParameterEnabled(false).setRnParameterEnabled(false);
    }

    static MediaItem.Builder itemBuilder(Item it) {
        return new MediaItem.Builder()
                .setMediaId(it.url)
                .setMediaMetadata(new MediaMetadata.Builder()
                        .setTitle(it.title)
                        .setArtist(it.channel)
                        .setDisplayTitle(it.title)
                        .build());
    }

    /** Завантажений файл на телефоні. */
    static MediaSource local(Context c, Item it) {
        DataSource.Factory f = new DefaultDataSource.Factory(c);
        return new ProgressiveMediaSource.Factory(f).createMediaSource(itemBuilder(it).setUri(Uri.parse(it.extra)).build());
    }

    /** Що буде грати: опис для журналу. */
    static String lastChoice = "";

    static MediaSource build(Context c, StreamInfo s, Item it, boolean audioOnly) throws Exception {
        StreamType type = s.getStreamType();
        if ((type == StreamType.LIVE_STREAM || type == StreamType.AUDIO_LIVE_STREAM) && Yt.isYoutube(s.getUrl())) {
            String hlsUrl = s.getHlsUrl();
            if (hlsUrl == null || hlsUrl.isEmpty()) throw new IllegalStateException(L.t("Пряма трансляція без адреси HLS"));
            lastChoice = "пряма трансляція HLS";
            return new HlsMediaSource.Factory(hls()).createMediaSource(itemBuilder(it).setUri(Uri.parse(hlsUrl)).build());
        }
        AudioStream a = Yt.audio(s, Cfg.aq(c), null);
        if (audioOnly) {
            if (a == null) throw new IllegalStateException(L.t("У ролика немає звуку"));
            lastChoice = "звук " + a.getFormat() + " " + a.getAverageBitrate() + " кбіт/с";
            return source(s, a, it);
        }
        String vq = Cfg.vq(c);
        int maxH = Yt.wantedHeight(vq);
        if ("save".equals(vq) && a != null) a = Yt.audio(s, 0, null);
        VideoStream v = Yt.videoOnly(s, maxH, null);
        if (v != null && a != null) {
            lastChoice = "відео " + Yt.height(v) + "p " + v.getFormat() + ", звук " + a.getAverageBitrate() + " кбіт/с";
            return new MergingMediaSource(true, source(s, v, it), source(s, a, it));
        }
        VideoStream m = Yt.muxed(s, maxH);
        if (m != null) {
            lastChoice = "відео зі звуком " + Yt.height(m) + "p";
            return source(s, m, it);
        }
        if (a != null) {
            lastChoice = "лише звук (відео немає)";
            return source(s, a, it);
        }
        throw new IllegalStateException(L.t("Немає потоків для відтворення"));
    }

    private static DefaultHttpDataSource.Factory http(String ua, java.util.Map<String, String> headers) {
        DefaultHttpDataSource.Factory f = new DefaultHttpDataSource.Factory()
                .setUserAgent(ua).setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(20000).setReadTimeoutMs(30000);
        if (headers != null) f.setDefaultRequestProperties(headers);
        return f;
    }

    /** Версія 16: потік із запасного джерела (Piped, Invidious) — звичайне пряме посилання. */
    static MediaSource plain(String url, Item it) {
        return new ProgressiveMediaSource.Factory(http(NpDownloader.USER_AGENT, null))
                .createMediaSource(itemBuilder(it).setUri(Uri.parse(url)).build());
    }

    /** TikTok: пряме посилання на MP4 (з печивом і Referer, як у браузері). */
    static MediaSource tiktok(Tik.Info t, Item it) {
        lastChoice = "TikTok MP4";
        return new ProgressiveMediaSource.Factory(http(t.ua, t.headers()))
                .createMediaSource(itemBuilder(it).setUri(Uri.parse(t.video)).build());
    }

    /** Інші сайти (SoundCloud, PeerTube…): звичайна мережа без хитрощів YouTube. */
    private static MediaSource generic(Stream st, Item it) {
        String url = st.getContent();
        MediaItem item = itemBuilder(it).setUri(Uri.parse(url)).build();
        DefaultHttpDataSource.Factory f = http(NpDownloader.USER_AGENT, null);
        switch (st.getDeliveryMethod()) {
            case HLS: return new HlsMediaSource.Factory(f).createMediaSource(item);
            case DASH: return new DashMediaSource.Factory(f).createMediaSource(item);
            default: return new ProgressiveMediaSource.Factory(f).createMediaSource(item);
        }
    }

    private static MediaSource source(StreamInfo s, Stream st, Item it) throws Exception {
        if (!Yt.isYoutube(s.getUrl())) return generic(st, it);
        String url = st.getContent();
        MediaItem item = itemBuilder(it).setUri(Uri.parse(url)).setCustomCacheKey(url).build();
        DeliveryMethod dm = st.getDeliveryMethod();
        boolean separate = st instanceof AudioStream || (st instanceof VideoStream && ((VideoStream) st).isVideoOnly());
        if (dm == DeliveryMethod.PROGRESSIVE_HTTP && separate && st.getItagItem() != null) {
            try {
                String mpd = YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(url, st.getItagItem(), s.getDuration());
                return dashSource(mpd, st, item);
            } catch (Exception e) {
                // Як у NewPipe: якщо маніфест не вийшов — звичайне завантаження.
            }
        }
        if (dm == DeliveryMethod.DASH && st.getItagItem() != null) {
            String mpd = YoutubeOtfDashManifestCreator.fromOtfStreamingUrl(url, st.getItagItem(), s.getDuration());
            return dashSource(mpd, st, item);
        }
        if (dm == DeliveryMethod.HLS) {
            return new HlsMediaSource.Factory(hls()).createMediaSource(item);
        }
        return new ProgressiveMediaSource.Factory(progressive()).createMediaSource(item);
    }

    private static MediaSource dashSource(String mpd, Stream st, MediaItem item) throws Exception {
        String m = st.getManifestUrl();
        DashManifest manifest = new DashManifestParser().parse(Uri.parse(m == null ? "" : m),
                new ByteArrayInputStream(mpd.getBytes(StandardCharsets.UTF_8)));
        YtDataSource.Factory f = dash();
        return new DashMediaSource.Factory(new DefaultDashChunkSource.Factory(f), f).createMediaSource(manifest, item);
    }
}
