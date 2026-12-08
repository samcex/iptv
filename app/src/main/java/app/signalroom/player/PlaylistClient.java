package app.signalroom.player;

import android.util.JsonReader;
import android.util.JsonToken;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

final class PlaylistClient {
    private static final int MAX_DETAILS_BYTES = 32 * 1024 * 1024;
    private static final Pattern STREAM_ID = Pattern.compile("[0-9]+");

    record Source(String id, String name, String address, String username, String password, boolean xtream) {
        static Source create(String name, String address, String username, String password, boolean xtream)
                throws IOException {
            String url = address.trim();
            if (xtream) {
                if (!url.contains("://")) url = "https://" + url;
                while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
                if (url.endsWith("/player_api.php")) url = url.substring(0, url.length() - 15);
            }
            URI uri = Catalog.resolve(null, url);
            if (uri == null) throw new IOException("Enter a valid HTTP or HTTPS address.");
            if (xtream && (username.trim().isEmpty() || password.isEmpty())) {
                throw new IOException("Enter your provider username and password.");
            }
            if (xtream && (uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getRawUserInfo() != null)) {
                throw new IOException("Enter the provider server address and put your credentials in the fields below.");
            }
            return new Source(UUID.randomUUID().toString(), Catalog.first(name, uri.getHost()), url,
                    username.trim(), password, xtream);
        }
    }

    static Catalog.Entry load(Source source, Catalog.EntrySink entries) throws IOException, JSONException {
        if (source.xtream()) {
            loadXtream(source, entries);
            return null;
        }
        URI endpoint = URI.create(source.address());
        HttpURLConnection connection = connect(endpoint);
        try {
            return readM3u(connection.getInputStream(), URI.create(connection.getURL().toString()), entries);
        } finally {
            connection.disconnect();
        }
    }

    static Catalog.Entry readM3u(InputStream stream, URI base, Catalog.EntrySink entries) throws IOException {
        try (InputStreamReader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return Catalog.parseM3u(reader, base, entries);
        }
    }

    private static void loadXtream(Source source, Catalog.EntrySink entries) throws IOException {
        Map<String, String> user = account(source);
        if (new JSONObject(user).optInt("auth", 0) != 1) {
            throw new IOException("The provider rejected these sign-in details.");
        }
        if (!"Active".equalsIgnoreCase(user.getOrDefault("status", "Active"))) {
            throw new IOException("The provider reports that this account is inactive.");
        }
        boolean live = append(source, entries, Catalog.Kind.LIVE, "live", "live_streams");
        boolean movies = append(source, entries, Catalog.Kind.MOVIE, "vod", "vod_streams");
        boolean series = append(source, entries, Catalog.Kind.SERIES, "series", "series");
        if (!live && !movies && !series) throw new IOException("The provider returned an empty catalog.");
    }

    private static Map<String, String> account(Source source) throws IOException {
        Map<String, String> fields = new HashMap<>();
        HttpURLConnection connection = connect(URI.create(api(source, "")));
        try (JsonReader reader = jsonReader(connection)) {
            if (reader.peek() != JsonToken.BEGIN_OBJECT) return fields;
            reader.beginObject();
            while (reader.hasNext()) {
                if ("user_info".equals(reader.nextName())) {
                    readFields(reader, fields, "auth", "status");
                    return fields;
                }
                reader.skipValue();
            }
            reader.endObject();
            return fields;
        } finally {
            connection.disconnect();
        }
    }

    private static boolean append(Source source, Catalog.EntrySink entries, Catalog.Kind kind,
                                  String categoryAction, String streamAction) throws IOException {
        Map<String, String> names = new HashMap<>();
        HttpURLConnection connection = connect(URI.create(api(source, "get_" + streamAction)));
        try (JsonReader reader = jsonReader(connection)) {
            if (!beginCatalogArray(reader) || !reader.hasNext()) return false;
            readCategories(source, categoryAction, names);
            URI base = URI.create(source.address() + "/");
            String idField = kind == Catalog.Kind.SERIES ? "series_id" : "stream_id";
            String mediaBase = mediaBase(source, kind == Catalog.Kind.LIVE ? "live" : "movie");
            Map<String, String> row = new HashMap<>();
            int number = 0;
            boolean found = false;
            while (reader.hasNext()) {
                readFields(reader, row, idField, "name", "category_id", "container_extension", "stream_icon", "cover");
                String id = Catalog.first(row.get(idField));
                if (!STREAM_ID.matcher(id).matches()) continue;
                String url = "";
                if (kind == Catalog.Kind.LIVE) url = mediaBase + id + ".m3u8";
                if (kind == Catalog.Kind.MOVIE) url = mediaBase + id + "." + extension(row.get("container_extension"));
                entries.add(new Catalog.Entry(kind.name() + id,
                        Catalog.first(row.get("name"), "Untitled"),
                        Catalog.first(names.get(row.get("category_id")), "Uncategorized"), kind,
                        url, kind == Catalog.Kind.LIVE ? ++number : 0, "", "",
                        kind == Catalog.Kind.SERIES ? id : "", false,
                        Catalog.imageUrl(base, Catalog.first(row.get("cover"), row.get("stream_icon"))), 0));
                found = true;
            }
            reader.endArray();
            return found;
        } finally {
            connection.disconnect();
        }
    }

    private static void readCategories(Source source, String action, Map<String, String> names) throws IOException {
        HttpURLConnection connection = connect(URI.create(api(source, "get_" + action + "_categories")));
        try (JsonReader reader = jsonReader(connection)) {
            if (!beginCatalogArray(reader)) return;
            Map<String, String> row = new HashMap<>();
            while (reader.hasNext()) {
                readFields(reader, row, "category_id", "category_name");
                String id = row.get("category_id");
                String name = row.get("category_name");
                if (id != null && name != null) names.put(id, name.trim());
            }
            reader.endArray();
        } finally {
            connection.disconnect();
        }
    }

    private static JsonReader jsonReader(HttpURLConnection connection) throws IOException {
        return new JsonReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8));
    }

    private static boolean beginCatalogArray(JsonReader reader) throws IOException {
        if (reader.peek() == JsonToken.BEGIN_ARRAY) {
            reader.beginArray();
            return true;
        }
        if (reader.peek() == JsonToken.BEGIN_OBJECT) {
            reader.beginObject();
            if (!reader.hasNext()) {
                reader.endObject();
                return false;
            }
        }
        throw new IOException("The provider returned an invalid catalog response.");
    }

    private static void readFields(JsonReader reader, Map<String, String> row, String... fields) throws IOException {
        row.clear();
        if (reader.peek() != JsonToken.BEGIN_OBJECT) {
            reader.skipValue();
            return;
        }
        reader.beginObject();
        while (reader.hasNext()) {
            String field = reader.nextName();
            boolean keep = false;
            for (String key : fields) {
                if (key.equals(field)) {
                    keep = true;
                    break;
                }
            }
            if (keep && (reader.peek() == JsonToken.STRING || reader.peek() == JsonToken.NUMBER)) {
                row.put(field, reader.nextString());
            } else {
                reader.skipValue();
            }
        }
        reader.endObject();
    }

    static String liveTransportStream(String url) {
        return url.endsWith(".m3u8") ? url.substring(0, url.length() - 5) + ".ts" : url;
    }

    record Details(String description, String genre, String year, String rating, String cast) {
        static final Details EMPTY = new Details("", "", "", "", "");
    }

    record Series(Details details, List<Catalog.Entry> episodes) {}

    record Program(String time, String title) {}

    static List<Program> guide(Source source, Catalog.Entry channel) throws IOException, JSONException {
        String id = xtreamId(channel);
        if (!source.xtream() || id.isEmpty()) return java.util.Collections.emptyList();
        JSONObject result = new JSONObject(get(api(source, "get_short_epg&stream_id=" + id + "&limit=6")));
        JSONArray listings = result.optJSONArray("epg_listings");
        if (listings == null) return java.util.Collections.emptyList();
        java.text.DateFormat timeFormat = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT);
        List<Program> programs = new ArrayList<>();
        for (int i = 0; i < listings.length() && programs.size() < 6; i++) {
            JSONObject listing = listings.optJSONObject(i);
            if (listing == null) continue;
            String title = programTitle(listing.optString("title"));
            if (title.trim().isEmpty()) continue;
            long timestamp = listing.optLong("start_timestamp", 0);
            String time = timestamp > 0 && timestamp < 253402300800L
                    ? timeFormat.format(new java.util.Date(timestamp * 1000)) : listing.optString("start");
            programs.add(new Program(time, title));
        }
        return programs;
    }

    private static String programTitle(String title) {
        try {
            byte[] bytes = android.util.Base64.decode(title, android.util.Base64.DEFAULT);
            String decoded = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            if (!decoded.trim().isEmpty() && decoded.codePoints().noneMatch(Character::isISOControl)) return decoded;
        } catch (IllegalArgumentException | java.nio.charset.CharacterCodingException ignored) {
            // Some providers return plain titles.
        }
        return title;
    }

    private static String xtreamId(Catalog.Entry entry) {
        String kind = entry.kind().name();
        if (!entry.id().startsWith(kind)) return "";
        String id = entry.id().substring(kind.length());
        return STREAM_ID.matcher(id).matches() ? id : "";
    }

    static Details movieDetails(Source source, Catalog.Entry movie) throws IOException, JSONException {
        String id = xtreamId(movie);
        if (!source.xtream() || id.isEmpty()) return Details.EMPTY;
        return details(new JSONObject(get(api(source, "get_vod_info&vod_id=" + id))).optJSONObject("info"));
    }

    private static Details details(JSONObject info) {
        if (info == null) return Details.EMPTY;
        return new Details(Catalog.first(info.optString("plot"), info.optString("description")),
                info.optString("genre"), Catalog.first(info.optString("releaseDate"), info.optString("releasedate"),
                info.optString("year")), info.optString("rating"), Catalog.first(info.optString("cast"), info.optString("actors")));
    }

    static Series series(Source source, Catalog.Entry show) throws IOException, JSONException {
        String action = "get_series_info&series_id=" + show.seriesId();
        JSONObject data = new JSONObject(get(api(source, action)));
        JSONObject seasons = data.optJSONObject("episodes");
        JSONArray flat = data.optJSONArray("episodes");
        List<Catalog.Entry> episodes = new ArrayList<>();
        if (seasons != null) {
            Iterator<String> keys = seasons.keys();
            List<String> ordered = new ArrayList<>();
            while (keys.hasNext()) ordered.add(keys.next());
            ordered.sort((a, b) -> Integer.compare(integer(a), integer(b)));
            for (String key : ordered) addEpisodes(source, episodes, seasons.optJSONArray(key), integer(key));
        }
        if (flat != null) {
            boolean grouped = false;
            for (int i = 0; i < flat.length(); i++) {
                JSONArray season = flat.optJSONArray(i);
                if (season != null) {
                    grouped = true;
                    addEpisodes(source, episodes, season, i);
                }
            }
            if (!grouped) addEpisodes(source, episodes, flat, 1);
        }
        if (episodes.isEmpty()) throw new IOException("The provider returned no episodes for this series.");
        return new Series(details(data.optJSONObject("info")), episodes);
    }

    private static void addEpisodes(Source source, List<Catalog.Entry> entries, JSONArray items, int season) {
        if (items == null) return;
        String mediaBase = mediaBase(source, "series");
        for (int i = 0; i < items.length(); i++) {
            JSONObject episode = items.optJSONObject(i);
            if (episode == null) continue;
            String id = episode.optString("id");
            if (!STREAM_ID.matcher(id).matches()) continue;
            int seriesSeason = episode.optInt("season", season);
            int number = episode.optInt("episode_num", i + 1);
            entries.add(new Catalog.Entry("EPISODE" + id,
                    Catalog.first(episode.optString("title"), "Episode " + number),
                    String.format(Locale.ROOT, "Season %d · Episode %d", seriesSeason, number),
                    Catalog.Kind.EPISODE, mediaBase + id + "." + extension(episode.optString("container_extension")),
                    0, "", "", "", false, "", seriesSeason));
        }
    }

    private static int integer(String number) {
        try { return Integer.parseInt(number); }
        catch (NumberFormatException ignored) { return 0; }
    }

    private static String extension(String extension) {
        return extension != null && extension.matches("[A-Za-z0-9]{1,8}") ? extension : "mp4";
    }

    private static String get(String address) throws IOException {
        HttpURLConnection connection = connect(URI.create(address));
        try (InputStream stream = new LimitedStream(connection.getInputStream());
             ByteArrayOutputStream contents = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[16384];
            for (int count; (count = stream.read(buffer)) != -1;) contents.write(buffer, 0, count);
            return new String(contents.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            connection.disconnect();
        }
    }

    private static HttpURLConnection connect(URI address) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) address.toURL().openConnection();
        connection.setConnectTimeout(12000);
        connection.setReadTimeout(20000);
        connection.setRequestProperty("User-Agent", "Signalroom/0.1");
        try {
            int status = connection.getResponseCode();
            if (status >= 200 && status < 300) return connection;
            throw new IOException("The source returned HTTP " + status + ".");
        } catch (IOException error) {
            connection.disconnect();
            throw error;
        }
    }

    private static String api(Source source, String action) {
        return source.address() + "/player_api.php?username=" + encode(source.username())
                + "&password=" + encode(source.password()) + (action.isEmpty() ? "" : "&action=" + action);
    }

    private static String mediaBase(Source source, String type) {
        return source.address() + "/" + type + "/" + encode(source.username()) + "/"
                + encode(source.password()) + "/";
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static final class LimitedStream extends java.io.FilterInputStream {
        private long received;

        LimitedStream(InputStream input) { super(input); }

        @Override public int read() throws IOException {
            int value = in.read();
            if (value >= 0) track(1);
            return value;
        }

        @Override public int read(byte[] buffer, int offset, int length) throws IOException {
            int count = in.read(buffer, offset, length);
            if (count > 0) track(count);
            return count;
        }

        private void track(int count) throws IOException {
            received += count;
            if (received > MAX_DETAILS_BYTES) throw new IOException("The provider returned over 32 MB of details.");
        }
    }
}
