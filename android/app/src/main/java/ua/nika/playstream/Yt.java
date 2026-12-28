package ua.nika.playstream;

import android.content.Context;

import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.ListExtractor;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.Page;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.StreamingService;
import org.schabi.newpipe.extractor.channel.ChannelInfo;
import org.schabi.newpipe.extractor.channel.ChannelInfoItem;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo;
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs;
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler;
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler;
import org.schabi.newpipe.extractor.localization.ContentCountry;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.playlist.PlaylistInfo;
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem;
import org.schabi.newpipe.extractor.search.SearchInfo;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.AudioTrackType;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;
import org.schabi.newpipe.extractor.stream.StreamType;
import org.schabi.newpipe.extractor.stream.VideoStream;
import org.schabi.newpipe.extractor.MediaFormat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Усе, що стосується NewPipeExtractor, — тільки тут. Якщо YouTube або бібліотека щось змінять,
 * виправляти треба лише цей файл.
 */
final class Yt {
    private static boolean inited = false;

    private Yt() { }

    static StreamingService yt() {
        return ServiceList.YouTube;
    }

    static StreamingService svc(String url) throws Exception {
        return url == null || isYoutube(url) ? yt() : NewPipe.getServiceByUrl(url);
    }

    static volatile Context appCtx;

    /** Версія 48 / 24: згода на cookies YouTube — інакше «Consent is required … Mix playlists». */
    private static void acceptConsent() {
        try {
            Class.forName("org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper")
                    .getMethod("setConsentAccepted", boolean.class).invoke(null, true);
        } catch (Throwable ignored) { }
    }

    static synchronized void init(Context c) {
        acceptConsent();
        appCtx = c.getApplicationContext();
        if (inited) return;
        L.init(c);
        String[] l = L.yt();
        NewPipe.init(NpDownloader.get(), new Localization(l[0], l[1]), new ContentCountry(l[1]));
        inited = true;
        Journal.add(c, "NewPipeExtractor " + BuildConfig.NPE_VERSION + " готовий");
    }

    /** Змінилася мова програми — пошук теж цією мовою. */
    static synchronized void relocalize() {
        if (!inited) return;
        String[] l = L.yt();
        NewPipe.setupLocalization(new Localization(l[0], l[1]), new ContentCountry(l[1]));
    }

    /** Чи вміє бібліотека цей сайт (YouTube, SoundCloud, PeerTube, Bandcamp, media.ccc.de). */
    static boolean supported(String url) {
        try {
            return NewPipe.getServiceByUrl(url) != null;
        } catch (Exception e) {
            return false;
        }
    }

    /** Що за посилання: "stream", "channel", "playlist" або "" (не підтримується). */
    static String linkType(String url) {
        try {
            StreamingService sv = NewPipe.getServiceByUrl(url);
            if (sv.getStreamLHFactory().acceptUrl(url)) return "stream";
            if (sv.getPlaylistLHFactory() != null && sv.getPlaylistLHFactory().acceptUrl(url)) return "playlist";
            if (sv.getChannelLHFactory() != null && sv.getChannelLHFactory().acceptUrl(url)) return "channel";
        } catch (Exception ignored) { }
        return "";
    }

    static boolean isYoutube(String url) {
        return url != null && (url.contains("youtube.com") || url.contains("youtu.be"));
    }

    /** Сторінка списку і спосіб отримати наступну. */
    static final class Result {
        final List<Item> items = new ArrayList<>();
        More more;
    }

    interface More {
        Result load() throws Exception;
    }

    static Item item(InfoItem i) {
        if (i instanceof StreamInfoItem) {
            StreamInfoItem s = (StreamInfoItem) i;
            Item v = Item.video(s.getUrl(), s.getName(), s.getUploaderName(), s.getUploaderUrl(), s.getDuration());
            try {
                v.views = s.getViewCount();
                String d = s.getTextualUploadDate();
                // Версія 53 / 29: SoundCloud дає дату числом («2024-05-01T…») — показуємо «2 роки тому», як у YouTube.
                if (d != null && isYoutube(s.getUrl())) v.date = d;
                else if (s.getUploadDate() != null) v.pub = s.getUploadDate().offsetDateTime().toInstant().toEpochMilli();
                else if (d != null) v.date = d;
                if (s.getStreamType() == StreamType.LIVE_STREAM) v.date = L.t("наживо зараз");
            } catch (Throwable ignored) { }
            return v;
        }
        if (i instanceof ChannelInfoItem) {
            Item c = new Item();
            c.kind = Item.CHANNEL;
            c.url = i.getUrl();
            c.title = i.getName();
            c.extra = Item.channelId(i.getUrl());
            return c;
        }
        if (i instanceof PlaylistInfoItem) {
            PlaylistInfoItem p = (PlaylistInfoItem) i;
            Item f = Item.folder(L.t("Плейлист: ") + p.getName()
                    + (p.getStreamCount() > 0 ? L.t(", роликів ") + p.getStreamCount() : ""), "pl:" + p.getUrl());
            f.url = p.getUrl();
            return f;
        }
        return null;
    }

    private static void addAll(Result r, List<? extends InfoItem> items) {
        if (items == null) return;
        for (InfoItem i : items) {
            Item it = item(i);
            if (it != null) r.items.add(it);
        }
    }

    // ---------- Пошук ----------

    static Result search(String query) throws Exception {
        if (soundCloudOn()) return searchSoundCloud(query, "tracks");
        SearchQueryHandler q = yt().getSearchQHFactory().fromQuery(query, Collections.emptyList(), "");
        SearchInfo info = SearchInfo.getInfo(yt(), q);
        Result r = new Result();
        addAll(r, info.getRelatedItems());
        r.more = moreSearch(q, info.getNextPage());
        return r;
    }

    // ---------- Версія 40 / 16: пошук по SoundCloud ----------

    /** Чи вибрано в налаштуваннях пошук по SoundCloud. */
    static boolean soundCloudOn() {
        Context c = appCtx;
        return c != null && "soundcloud".equals(Cfg.p(c).getString("search_src", "youtube"));
    }

    /** Пошук SoundCloud через NewPipeExtractor: kind — «tracks» (треки) або «playlists» (плейлисти й альбоми). */
    static Result searchSoundCloud(String query, String kind) throws Exception {
        StreamingService sc = ServiceList.SoundCloud;
        SearchQueryHandler q = sc.getSearchQHFactory().fromQuery(query, Collections.singletonList(kind), "");
        SearchInfo info = SearchInfo.getInfo(sc, q);
        Result r = new Result();
        addAll(r, info.getRelatedItems());
        r.more = moreSearchSc(sc, q, info.getNextPage());
        if ("tracks".equals(kind) && !r.items.isEmpty()) {
            r.items.add(0, Item.folder(L.t("Плейлисти й альбоми SoundCloud: ") + query, "scp:" + query));
        }
        return r;
    }

    private static More moreSearchSc(StreamingService sc, SearchQueryHandler q, Page page) {
        if (page == null || !Page.isValid(page)) return null;
        return () -> {
            ListExtractor.InfoItemsPage<InfoItem> p = SearchInfo.getMoreItems(sc, q, page);
            Result r = new Result();
            addAll(r, p.getItems());
            r.more = moreSearchSc(sc, q, p.getNextPage());
            return r;
        };
    }

    private static More moreSearch(SearchQueryHandler q, Page page) {
        if (page == null || !Page.isValid(page)) return null;
        return () -> {
            ListExtractor.InfoItemsPage<InfoItem> p = SearchInfo.getMoreItems(yt(), q, page);
            Result r = new Result();
            addAll(r, p.getItems());
            r.more = moreSearch(q, p.getNextPage());
            return r;
        };
    }

    // ---------- Версія 13: прямі трансляції ----------

    private static boolean isLive(InfoItem i) {
        try {
            return i instanceof StreamInfoItem && ((StreamInfoItem) i).getStreamType() == StreamType.LIVE_STREAM;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Тільки ті, що йдуть наживо зараз (шукаємо на кількох сторінках пошуку). */
    static Result live(String query) throws Exception {
        SearchQueryHandler q = yt().getSearchQHFactory().fromQuery(query, Collections.emptyList(), "");
        SearchInfo info = SearchInfo.getInfo(yt(), q);
        Result r = new Result();
        List<InfoItem> got = new ArrayList<>(info.getRelatedItems());
        Page page = info.getNextPage();
        for (int k = 0; k < 4; k++) {
            for (InfoItem i : got) {
                if (!isLive(i)) continue;
                Item it = item(i);
                if (it != null) r.items.add(it);
            }
            got.clear();
            if (r.items.size() >= 15 || page == null || !Page.isValid(page)) break;
            ListExtractor.InfoItemsPage<InfoItem> p = SearchInfo.getMoreItems(yt(), q, page);
            got.addAll(p.getItems());
            page = p.getNextPage();
        }
        return r;
    }

    /** Версія 27: Shorts з каналів-підписок (по кілька з кожного, вперемішку); коли їх мало — докладаємо пошук за темою. */
    static Result shortsMix(Context c, String query) throws Exception {
        Result r = new Result();
        if (query != null && !query.trim().isEmpty()) return shorts(query.trim());
        if (!Cfg.shortsFromSubs(c)) return shorts(Cfg.shortsQuery(c));
        List<Item> subs = new ArrayList<>(Subs.list(c));
        if (!subs.isEmpty()) {
            Collections.shuffle(subs);
            final List<Item> pick = subs.subList(0, Math.min(30, subs.size()));
            final List<List<Item>> got = Collections.synchronizedList(new ArrayList<>());
            java.util.concurrent.ExecutorService ex = java.util.concurrent.Executors.newFixedThreadPool(6);
            final int[] fail = {0};
            for (Item ch : pick) {
                ex.execute(() -> {
                    try {
                        Result t = channelTab(ch.url, "shorts");
                        List<Item> vids = new ArrayList<>();
                        for (Item i : t.items) {
                            if (i.kind == Item.VIDEO && vids.size() < 4) vids.add(i);
                        }
                        if (!vids.isEmpty()) got.add(vids);
                    } catch (Throwable e) {
                        synchronized (fail) { fail[0]++; }
                    }
                });
            }
            ex.shutdown();
            try { ex.awaitTermination(40, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            java.util.Set<String> seen = new java.util.HashSet<>();
            List<List<Item>> copy;
            synchronized (got) { copy = new ArrayList<>(got); }
            for (int k = 0; k < 4; k++) {
                for (List<Item> l : copy) {
                    if (k < l.size() && seen.add(l.get(k).url)) r.items.add(l.get(k));
                }
            }
            Journal.add(c, "Shorts з підписок: каналів перевірено " + pick.size() + ", з Shorts " + copy.size() + ", помилок " + fail[0] + ", роликів " + r.items.size());
        }
        if (r.items.size() < 10) {
            Result s = shorts(Cfg.shortsQuery(c));
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (Item i : r.items) seen.add(i.url);
            for (Item i : s.items) if (seen.add(i.url)) r.items.add(i);
        }
        return r;
    }

    /** Версія 22: Shorts — короткі ролики (до 3 хвилин) з пошуку. Версія 25: кілька запитів, запис у журнал. */
    static Result shorts(String query) throws Exception {
        Result r = new Result();
        java.util.Set<String> seen = new java.util.HashSet<>();
        String[] queries = {query, "#shorts", "shorts", "#shorts смартфон", "короткі відео #shorts"};
        StringBuilder log = new StringBuilder();
        for (String qs : queries) {
            if (r.items.size() >= 25) break;
            int total = 0, kept = 0;
            try {
                SearchQueryHandler q = yt().getSearchQHFactory().fromQuery(qs, Collections.emptyList(), "");
                SearchInfo info = SearchInfo.getInfo(yt(), q);
                List<InfoItem> got = new ArrayList<>(info.getRelatedItems());
                Page page = info.getNextPage();
                for (int k = 0; k < 4; k++) {
                    for (InfoItem i : got) {
                        if (!(i instanceof StreamInfoItem)) continue;
                        total++;
                        long d = ((StreamInfoItem) i).getDuration();
                        String u = i.getUrl() == null ? "" : i.getUrl();
                        String n = i.getName() == null ? "" : i.getName().toLowerCase();
                        boolean short1 = u.contains("/shorts/") || (d > 0 && d <= 200) || (d <= 0 && n.contains("#shorts"));
                        if (!short1) continue;
                        if (!seen.add(u)) continue;
                        Item it = item(i);
                        if (it != null) {
                            r.items.add(it);
                            kept++;
                        }
                    }
                    got.clear();
                    if (r.items.size() >= 25 || page == null || !Page.isValid(page)) break;
                    ListExtractor.InfoItemsPage<InfoItem> p = SearchInfo.getMoreItems(yt(), q, page);
                    got.addAll(p.getItems());
                    page = p.getNextPage();
                }
            } catch (Exception e) {
                log.append(" [").append(qs).append(": помилка ").append(e).append("]");
            }
            log.append(" [").append(qs).append(": ").append(total).append(" з них коротких ").append(kept).append("]");
        }
        Context c = appCtx;
        if (c != null) Journal.add(c, "Shorts: знайдено " + r.items.size() + "." + log);
        return r;
    }

    // ---------- Канал ----------

    /** Назва розділу каналу за фільтром NewPipe. */
    static String tabName(String filter) {
        switch (filter) {
            case "videos": return L.t("Відео");
            case "shorts": return "Shorts";
            case "livestreams": return L.t("Прямі трансляції");
            case "playlists": return L.t("Плейлисти");
            case "albums": return L.t("Альбоми");
            case "tracks": return L.t("Треки");
            case "channels": return L.t("Канали");
            default: return filter;
        }
    }

    /**
     * Версія 13: сторінка каналу — «Про канал», підписка, розділи (Shorts, трансляції, плейлисти…),
     * а нижче ролики з розділу «Відео».
     */
    static Result channelPage(Context c, String url) throws Exception {
        StreamingService sv = svc(url);
        ChannelInfo info = ChannelInfo.getInfo(sv, url);
        String name = info.getName();
        String curl = info.getUrl() == null || info.getUrl().isEmpty() ? url : info.getUrl();
        ListLinkHandler videos = null;
        for (ListLinkHandler h : info.getTabs()) {
            if (h.getContentFilters().contains(ChannelTabs.VIDEOS)) {
                videos = h;
                break;
            }
        }
        if (videos == null && !info.getTabs().isEmpty()) videos = info.getTabs().get(0);
        Result r = new Result();
        boolean sub = Subs.subscribed(c, curl) || Subs.subscribed(c, url);
        Item s = Item.action(sub ? L.t("Відписатися від каналу") : L.t("Підписатися на канал"), "chsub");
        s.channel = name;
        s.channelUrl = curl;
        r.items.add(s);
        StringBuilder about = new StringBuilder(name).append(". ");
        try {
            long n = info.getSubscriberCount();
            if (n >= 0) about.append(L.t("Підписників: ")).append(n).append(". ");
        } catch (Throwable ignored) { }
        try {
            String d = info.getDescription();
            if (d != null) about.append(d.trim());
        } catch (Throwable ignored) { }
        r.items.add(Item.action(L.t("Про канал"), "about:" + about.toString().trim()));
        for (ListLinkHandler h : info.getTabs()) {
            if (h == videos || h.getContentFilters().isEmpty()) continue;
            String f = h.getContentFilters().get(0);
            if ("likes".equals(f)) continue;
            Item folder = Item.folder(tabName(f), "ctab:" + f + "|" + curl);
            r.items.add(folder);
        }
        if (videos == null) return r;
        ChannelTabInfo tab = ChannelTabInfo.getInfo(sv, videos);
        int from = r.items.size();
        addAll(r, tab.getRelatedItems());
        for (int k = from; k < r.items.size(); k++) {
            Item i = r.items.get(k);
            if (i.channel.isEmpty()) i.channel = name;
            if (i.channelUrl.isEmpty()) i.channelUrl = curl;
        }
        r.more = moreChannel(sv, videos, tab.getNextPage(), name, curl);
        return r;
    }

    /** Версія 13: один розділ каналу (filter — ChannelTabs.SHORTS, PLAYLISTS тощо). */
    static Result channelTab(String url, String filter) throws Exception {
        StreamingService sv = svc(url);
        ChannelInfo info = ChannelInfo.getInfo(sv, url);
        ListLinkHandler h = null;
        for (ListLinkHandler t : info.getTabs()) {
            if (t.getContentFilters().contains(filter)) {
                h = t;
                break;
            }
        }
        Result r = new Result();
        if (h == null) return r;
        ChannelTabInfo tab = ChannelTabInfo.getInfo(sv, h);
        addAll(r, tab.getRelatedItems());
        for (Item i : r.items) {
            if (i.kind != Item.VIDEO) continue;
            if (i.channel.isEmpty()) i.channel = info.getName();
            if (i.channelUrl.isEmpty()) i.channelUrl = url;
        }
        r.more = moreChannel(sv, h, tab.getNextPage(), info.getName(), url);
        return r;
    }

    /** Ролики каналу (вкладка «Відео»). */
    static Result channel(String url) throws Exception {
        StreamingService sv = svc(url);
        ChannelInfo info = ChannelInfo.getInfo(sv, url);
        ListLinkHandler videos = null;
        for (ListLinkHandler h : info.getTabs()) {
            if (h.getContentFilters().contains(ChannelTabs.VIDEOS)) {
                videos = h;
                break;
            }
        }
        if (videos == null && !info.getTabs().isEmpty()) videos = info.getTabs().get(0);
        Result r = new Result();
        if (videos == null) return r;
        ChannelTabInfo tab = ChannelTabInfo.getInfo(sv, videos);
        addAll(r, tab.getRelatedItems());
        for (Item i : r.items) {
            if (i.channel.isEmpty()) i.channel = info.getName();
            if (i.channelUrl.isEmpty()) i.channelUrl = url;
        }
        r.more = moreChannel(sv, videos, tab.getNextPage(), info.getName(), url);
        return r;
    }

    private static More moreChannel(StreamingService sv, ListLinkHandler h, Page page, String name, String url) {
        if (page == null || !Page.isValid(page)) return null;
        return () -> {
            ListExtractor.InfoItemsPage<InfoItem> p = ChannelTabInfo.getMoreItems(sv, h, page);
            Result r = new Result();
            addAll(r, p.getItems());
            for (Item i : r.items) {
                if (i.channel.isEmpty()) i.channel = name;
                if (i.channelUrl.isEmpty()) i.channelUrl = url;
            }
            r.more = moreChannel(sv, h, p.getNextPage(), name, url);
            return r;
        };
    }

    /** Назва та ідентифікатор каналу (UC…) для підписки. */
    static Item channelInfo(String url) throws Exception {
        ChannelInfo info = ChannelInfo.getInfo(svc(url), url);
        Item c = new Item();
        c.kind = Item.CHANNEL;
        c.url = info.getUrl();
        c.title = info.getName();
        c.extra = info.getId();
        return c;
    }

    // ---------- Плейлист ----------

    static Result playlist(String url) throws Exception {
        PlaylistInfo info = PlaylistInfo.getInfo(svc(url), url);
        Result r = new Result();
        addAll(r, info.getRelatedItems());
        r.more = morePlaylist(url, info.getNextPage());
        return r;
    }

    private static More morePlaylist(String url, Page page) {
        if (page == null || !Page.isValid(page)) return null;
        return () -> {
            ListExtractor.InfoItemsPage<StreamInfoItem> p = PlaylistInfo.getMoreItems(svc(url), url, page);
            Result r = new Result();
            addAll(r, p.getItems());
            r.more = morePlaylist(url, p.getNextPage());
            return r;
        };
    }

    // ---------- Ролик ----------

    static StreamInfo stream(String url) throws Exception {
        return StreamInfo.getInfo(isYoutube(url) ? yt() : NewPipe.getServiceByUrl(url), url);
    }

    static List<Item> related(StreamInfo info) {
        Result r = new Result();
        try {
            addAll(r, info.getRelatedItems());
        } catch (Exception ignored) { }
        List<Item> out = new ArrayList<>();
        for (Item i : r.items) if (i.kind == Item.VIDEO) out.add(i);
        return out;
    }

    static Item itemOf(StreamInfo s) {
        Item v = Item.video(s.getUrl(), s.getName(), s.getUploaderName(), s.getUploaderUrl(), s.getDuration());
        try {
            v.views = s.getViewCount();
            String d = s.getTextualUploadDate();
            if (d != null && !d.isEmpty() && (isYoutube(s.getUrl()) || s.getUploadDate() == null)) v.date = d;
            else if (s.getUploadDate() != null) v.pub = s.getUploadDate().offsetDateTime().toInstant().toEpochMilli();
        } catch (Throwable ignored) { }
        return v;
    }

    // ---------- Вибір потоків ----------

    /** Бажана висота відео за налаштуванням. */
    static int wantedHeight(String vq) {
        switch (vq) {
            case "save": return 144;
            case "auto": return 720;
            default:
                try {
                    return Integer.parseInt(vq);
                } catch (NumberFormatException e) {
                    return 720;
                }
        }
    }

    static int height(VideoStream v) {
        int h = v.getHeight();
        if (h > 0) return h;
        try {
            return Integer.parseInt(v.getResolution().replaceAll("p.*", "").replaceAll("[^0-9]", ""));
        } catch (Exception e) {
            return 0;
        }
    }

    private static boolean dubbed(AudioStream a) {
        try {
            return a.getAudioTrackType() != null && a.getAudioTrackType() != AudioTrackType.ORIGINAL;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Звук: q 0 — найменший бітрейт, 1 — близько 128 кбіт/с, 2 — найбільший.
     * format — бажаний формат (M4A, WEBMA_OPUS) або null.
     */
    static AudioStream audio(StreamInfo s, int q, MediaFormat format) {
        List<AudioStream> list = new ArrayList<>();
        for (AudioStream a : s.getAudioStreams()) if (!dubbed(a)) list.add(a);
        if (list.isEmpty()) list.addAll(s.getAudioStreams());
        if (format != null) {
            List<AudioStream> f = new ArrayList<>();
            for (AudioStream a : list) if (a.getFormat() == format) f.add(a);
            if (format == MediaFormat.WEBMA_OPUS && f.isEmpty()) {
                for (AudioStream a : list) if (a.getFormat() == MediaFormat.WEBMA || a.getFormat() == MediaFormat.OPUS) f.add(a);
            }
            if (!f.isEmpty()) list = f;
        }
        if (list.isEmpty()) return null;
        AudioStream best = null;
        for (AudioStream a : list) {
            int b = a.getAverageBitrate();
            if (best == null) { best = a; continue; }
            int bb = best.getAverageBitrate();
            if (q == 0 && b < bb) best = a;
            else if (q == 2 && b > bb) best = a;
            else if (q == 1 && Math.abs(b - 128) < Math.abs(bb - 128)) best = a;
        }
        return best;
    }

    /** Відео без звуку не вище бажаної висоти (якщо таких немає — найменше). want — потрібний формат або null. */
    static VideoStream videoOnly(StreamInfo s, int maxH, MediaFormat want) {
        VideoStream best = null, lowest = null;
        for (VideoStream v : s.getVideoOnlyStreams()) {
            if (want != null && v.getFormat() != want) continue;
            String codec = v.getCodec() == null ? "" : v.getCodec();
            if (want == MediaFormat.MPEG_4 && codec.startsWith("av01")) continue;
            int h = height(v);
            if (lowest == null || h < height(lowest)) lowest = v;
            if (h <= maxH && (best == null || h > height(best)
                    || (h == height(best) && v.getFormat() == MediaFormat.MPEG_4 && best.getFormat() != MediaFormat.MPEG_4))) {
                best = v;
            }
        }
        return best != null ? best : lowest;
    }

    /** Відео разом зі звуком (старі формати, звичайно 360p). */
    static VideoStream muxed(StreamInfo s, int maxH) {
        VideoStream best = null;
        for (VideoStream v : s.getVideoStreams()) {
            if (v.getFormat() != MediaFormat.MPEG_4) continue;
            if (best == null || (height(v) <= maxH && height(v) > height(best))) best = v;
        }
        if (best == null && !s.getVideoStreams().isEmpty()) best = s.getVideoStreams().get(0);
        return best;
    }

    static String userAgentFor(String url) {
        try {
            // Версія 53 / 29: у бібліотеці 0.27 клієнтів Android та iOS більше немає, лишився visionOS.
            if (org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.isVisionOsStreamingUrl(url)) {
                return org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper.getVisionOsUserAgent(null);
            }
        } catch (Throwable ignored) { }
        return NpDownloader.USER_AGENT;
    }

    /** Коротке пояснення помилки людською мовою. */
    static String why(Throwable e) {
        String n = e.getClass().getSimpleName();
        String m = String.valueOf(e.getMessage());
        if (n.contains("NeedLogin")) return L.t("Вхід у YouTube закінчився. Увійдіть ще раз у налаштуваннях.");
        if (n.contains("AgeRestricted")) return L.t("Ролик для дорослих, без входу його не відкрити.");
        if (n.contains("Private")) return L.t("Ролик приватний.");
        if (n.contains("SoundCloudGoPlus")) return L.t("Цей запис доступний лише з платною підпискою SoundCloud.");
        if (n.contains("NothingFound")) return L.t("Нічого не знайдено");
        if (n.contains("HttpResponse")) return L.t("Сайт не відповів. Спробуйте пізніше.");
        if (n.contains("GeographicRestriction")) return L.t("Ролик недоступний у вашій країні.");
        if (n.contains("Paid") || n.contains("YoutubeMusicPremium")) return L.t("Ролик платний.");
        if (n.contains("SignInConfirmNotBot") || n.contains("ReCaptcha")) return L.t("YouTube тимчасово обмежив доступ. Спробуйте пізніше.");
        if (n.contains("ContentNotAvailable")) return L.t("Ролик недоступний.");
        if (e instanceof java.io.IOException) return L.t("Немає зв'язку з інтернетом або YouTube не відповідає.");
        return L.t("Помилка: ") + n + (m.equals("null") ? "" : " " + m);
    }
}
