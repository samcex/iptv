package app.signalroom.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.AtomicFile;
import android.util.Base64;
import android.util.JsonReader;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

final class LibraryStore {
    private final File directory;
    private final SharedPreferences prefs;

    LibraryStore(Context context) {
        directory = context.getFilesDir();
        CatalogIndex.clearInterruptedImports(directory);
        prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE);
    }

    List<PlaylistClient.Source> sources() {
        List<PlaylistClient.Source> sources = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(prefs.getString("sources", "[]"));
            for (int i = 0; i < array.length(); i++) {
                JSONObject row = array.getJSONObject(i);
                sources.add(new PlaylistClient.Source(row.getString("id"), row.getString("name"),
                        row.getString("address"), row.getString("username"), row.getString("password"),
                        row.getBoolean("xtream")));
            }
        } catch (JSONException ignored) {
        }
        return sources;
    }

    boolean updateSources(List<PlaylistClient.Source> sources, String selected) {
        JSONArray array = new JSONArray();
        for (PlaylistClient.Source source : sources) {
            JSONObject row = new JSONObject();
            try {
                row.put("id", source.id());
                row.put("name", source.name());
                row.put("address", source.address());
                row.put("username", source.username());
                row.put("password", source.password());
                row.put("xtream", source.xtream());
            } catch (JSONException impossible) {
                throw new AssertionError(impossible);
            }
            array.put(row);
        }
        return prefs.edit().putString("sources", array.toString()).putString("selected", selected).commit();
    }

    synchronized String uploadAddress() {
        String address = prefs.getString("uploadAddress", null);
        if (address != null) return address;
        byte[] bytes = new byte[5];
        new SecureRandom().nextBytes(bytes);
        StringBuilder result = new StringBuilder("02");
        for (byte value : bytes) result.append(String.format(Locale.ROOT, ":%02X", value & 0xff));
        address = result.toString();
        prefs.edit().putString("uploadAddress", address).apply();
        return address;
    }

    String selected() { return prefs.getString("selected", ""); }

    CatalogIndex index(String sourceId) {
        return new CatalogIndex(new File(directory, "catalog-" + sourceId + ".sqlite"));
    }

    CatalogIndex replaceCatalog(String sourceId, CatalogIndex.Import source) throws Exception {
        CatalogIndex index = index(sourceId);
        index.replace(source);
        cacheFile(sourceId).delete();
        return index;
    }

    CatalogIndex openCatalog(String sourceId) throws Exception {
        CatalogIndex index = index(sourceId);
        if (index.exists()) return index;
        AtomicFile legacy = cacheFile(sourceId);
        try (JsonReader reader = new JsonReader(new InputStreamReader(legacy.openRead(), StandardCharsets.UTF_8))) {
            index.replace(entries -> {
                reader.beginArray();
                while (reader.hasNext()) {
                    reader.beginArray();
                    entries.add(new Catalog.Entry(reader.nextString(), reader.nextString(), reader.nextString(),
                            Catalog.Kind.valueOf(reader.nextString()), reader.nextString(), reader.nextInt(),
                            reader.nextString(), reader.nextString(), reader.nextString(), reader.nextBoolean()));
                    reader.endArray();
                }
                reader.endArray();
                return null;
            });
        } catch (FileNotFoundException missing) {
            if (!legacy.getBaseFile().exists()) return null;
            throw missing;
        }
        legacy.delete();
        return index;
    }

    void remove(String sourceId) {
        index(sourceId).remove();
        cacheFile(sourceId).delete();
        prefs.edit().remove("starred." + sourceId).remove("locked." + sourceId).apply();
    }

    Set<String> favorites(String sourceId) { return stringSet("starred." + sourceId); }
    Set<String> locked(String sourceId) { return stringSet("locked." + sourceId); }

    void favorites(String sourceId, Set<String> values) { saveSet("starred." + sourceId, values); }
    void locked(String sourceId, Set<String> values) { saveSet("locked." + sourceId, values); }

    Catalog.Sort sort() {
        return Catalog.Sort.valueOf(prefs.getString("sort", Catalog.Sort.PLAYLIST.name()));
    }

    void sort(Catalog.Sort sort) { prefs.edit().putString("sort", sort.name()).apply(); }

    boolean hasPin() { return prefs.contains("pin"); }

    void createPin(String value) {
        byte[] salt = new byte[16];
        new SecureRandom().nextBytes(salt);
        prefs.edit().putString("pinSalt", Base64.encodeToString(salt, Base64.NO_WRAP))
                .putString("pin", Base64.encodeToString(hash(value, salt), Base64.NO_WRAP)).apply();
    }

    boolean acceptsPin(String value) {
        if (!hasPin()) return false;
        byte[] salt = Base64.decode(prefs.getString("pinSalt", ""), Base64.NO_WRAP);
        byte[] original = Base64.decode(prefs.getString("pin", ""), Base64.NO_WRAP);
        return MessageDigest.isEqual(original, hash(value, salt));
    }

    private static byte[] hash(String value, byte[] salt) {
        PBEKeySpec spec = new PBEKeySpec(value.toCharArray(), salt, 60_000, 256);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException unavailable) {
            throw new IllegalStateException(unavailable);
        } finally {
            spec.clearPassword();
        }
    }

    private Set<String> stringSet(String key) {
        return new HashSet<>(prefs.getStringSet(key, new HashSet<>()));
    }

    private void saveSet(String key, Set<String> values) {
        prefs.edit().putStringSet(key, new HashSet<>(values)).apply();
    }

    private AtomicFile cacheFile(String sourceId) {
        return new AtomicFile(new File(directory, "catalog-" + sourceId + ".json"));
    }
}
