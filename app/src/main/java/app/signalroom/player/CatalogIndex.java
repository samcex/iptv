package app.signalroom.player;

import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteFullException;
import android.database.sqlite.SQLiteStatement;
import android.os.CancellationSignal;
import android.system.ErrnoException;
import android.system.Os;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class CatalogIndex {
    private static final String STAGING_PREFIX = "catalog-pending-";
    // 80 rows with 12 values each stay below SQLite's older 999-parameter limit.
    private static final int BATCH_SIZE = 80;
    private static boolean stagingCleaned;
    private static final int OPEN_FLAGS = SQLiteDatabase.NO_LOCALIZED_COLLATORS;
    private static final String COLUMNS =
            "sequence,entry_id,title,category,kind,url,number,user_agent,referer,series_id,hls";
    private static final Catalog.Kind[] KINDS = Catalog.Kind.values();

    interface Import {
        Catalog.Entry writeTo(Catalog.EntrySink entries) throws Exception;
    }

    record Row(long sequence, Catalog.Entry entry) {}

    interface Rows {
        int size();
        List<Row> page(int offset, int limit);
        default int size(CancellationSignal signal) { return size(); }
        default List<Row> page(int offset, int limit, CancellationSignal signal) { return page(offset, limit); }
        Row adjacent(Row current, int direction);
    }

    private final File file;

    CatalogIndex(File file) { this.file = file; }

    static synchronized void clearInterruptedImports(File directory) {
        if (stagingCleaned) return;
        stagingCleaned = true;
        File[] orphaned = directory.listFiles((dir, name) ->
                name.startsWith(STAGING_PREFIX) && name.endsWith(".sqlite"));
        if (orphaned != null) {
            for (File orphan : orphaned) SQLiteDatabase.deleteDatabase(orphan);
        }
    }

    boolean exists() { return file.isFile(); }
    void remove() { file.delete(); }

    void replace(Import source) throws Exception {
        File staging = File.createTempFile(STAGING_PREFIX, ".sqlite", file.getParentFile());
        try {
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(staging.getPath(), null,
                    OPEN_FLAGS | SQLiteDatabase.CREATE_IF_NECESSARY)) {
                // The old catalog stays intact until the finished database replaces it.
                try (Cursor journal = db.rawQuery("PRAGMA journal_mode=OFF", null)) {
                    journal.moveToFirst();
                }
                db.execSQL("PRAGMA synchronous=OFF");
                db.execSQL("PRAGMA cache_size=-8192");
                db.beginTransaction();
                try {
                    db.execSQL("CREATE TABLE titles(sequence INTEGER PRIMARY KEY, entry_id TEXT NOT NULL,"
                            + "title TEXT NOT NULL, category TEXT NOT NULL, kind INTEGER NOT NULL, url TEXT NOT NULL,"
                            + "number INTEGER NOT NULL, user_agent TEXT NOT NULL, referer TEXT NOT NULL,"
                            + "series_id TEXT NOT NULL, hls INTEGER NOT NULL, title_key TEXT NOT NULL, artwork TEXT NOT NULL)");
                    try (BatchWriter writer = new BatchWriter(db)) {
                        Catalog.Entry manifest = source.writeTo(writer);
                        if (manifest != null) {
                            db.execSQL("DELETE FROM titles");
                            writer.batch.clear();
                            writer.add(manifest);
                        }
                        writer.finish();
                    }
                    // Sequence is the rowid and is already the tie-breaker in each index.
                    db.execSQL("CREATE INDEX titles_kind ON titles(kind)");
                    db.execSQL("CREATE INDEX titles_category ON titles(kind,category)");
                    db.execSQL("CREATE INDEX titles_name ON titles(kind,title_key)");
                    db.execSQL("CREATE INDEX titles_category_name ON titles(kind,category,title_key)");
                    db.execSQL("CREATE INDEX titles_id ON titles(entry_id)");
                    db.execSQL("CREATE INDEX titles_number ON titles(number) WHERE kind=0");
                    db.setVersion(1);
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            }
            checkInterrupted();
            try (FileOutputStream output = new FileOutputStream(staging, true)) {
                output.getFD().sync();
            }
            Os.rename(staging.getPath(), file.getPath());
        } catch (SQLiteFullException error) {
            throw new IOException("This device is out of space for the playlist. Free some storage and try again.", error);
        } catch (ErrnoException error) {
            throw new IOException("Could not save the playlist on this device.", error);
        } finally {
            SQLiteDatabase.deleteDatabase(staging);
        }
    }

    private static final class BatchWriter implements Catalog.EntrySink, AutoCloseable {
        private static final String INSERT = "INSERT INTO titles("
                + "entry_id,title,category,kind,url,number,user_agent,referer,series_id,hls,title_key,artwork) VALUES ";
        private static final String VALUES = "(?,?,?,?,?,?,?,?,?,?,?,?)";
        private static final String BATCH_SQL = sql(BATCH_SIZE);

        private final SQLiteDatabase db;
        private final SQLiteStatement fullBatch;
        private final List<Catalog.Entry> batch = new ArrayList<>(BATCH_SIZE);

        BatchWriter(SQLiteDatabase db) {
            this.db = db;
            fullBatch = db.compileStatement(BATCH_SQL);
        }

        @Override public void add(Catalog.Entry entry) throws IOException {
            checkInterrupted();
            batch.add(entry);
            if (batch.size() == BATCH_SIZE) write(fullBatch);
        }

        void finish() {
            if (batch.isEmpty()) return;
            try (SQLiteStatement remainder = db.compileStatement(sql(batch.size()))) {
                write(remainder);
            }
        }

        @Override public void close() {
            fullBatch.close();
        }

        private static String sql(int size) {
            StringBuilder sql = new StringBuilder(INSERT);
            for (int i = 0; i < size; i++) {
                if (i > 0) sql.append(',');
                sql.append(VALUES);
            }
            return sql.toString();
        }

        private void write(SQLiteStatement statement) {
            int i = 0;
            for (Catalog.Entry entry : batch) {
                statement.bindString(++i, entry.id());
                statement.bindString(++i, entry.title());
                statement.bindString(++i, entry.group());
                statement.bindLong(++i, entry.kind().ordinal());
                statement.bindString(++i, entry.url());
                statement.bindLong(++i, entry.number());
                statement.bindString(++i, entry.userAgent());
                statement.bindString(++i, entry.referer());
                statement.bindString(++i, entry.seriesId());
                statement.bindLong(++i, entry.hls() ? 1 : 0);
                statement.bindString(++i, entry.title().toLowerCase(Locale.ROOT));
                statement.bindString(++i, entry.artwork());
            }
            statement.execute();
            batch.clear();
        }
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException("The import was interrupted.");
    }

    private SQLiteDatabase open() {
        return SQLiteDatabase.openDatabase(file.getPath(), null, OPEN_FLAGS | SQLiteDatabase.OPEN_READONLY);
    }

    Catalog.Kind firstKind() {
        try (SQLiteDatabase db = open();
             Cursor kinds = db.rawQuery("SELECT kind FROM titles ORDER BY kind LIMIT 1", null)) {
            return kinds.moveToFirst() ? KINDS[kinds.getInt(0)] : Catalog.Kind.LIVE;
        }
    }

    List<String> categories(Catalog.Kind kind, Set<String> favorites) {
        StringBuilder where = new StringBuilder("1");
        appendTab(where, kind, favorites);
        List<String> groups = new ArrayList<>();
        try (SQLiteDatabase db = open();
             Cursor result = db.rawQuery("SELECT category FROM titles WHERE " + where
                     + " GROUP BY category ORDER BY min(sequence)", null)) {
            while (result.moveToNext()) groups.add(result.getString(0));
        }
        return groups;
    }

    Row channel(long number) {
        return first("kind=0 AND number=?", new String[]{Long.toString(number)}, "sequence");
    }

    Rows rows(Catalog.Kind kind, Set<String> favorites, String group, String text,
              Set<String> hiddenGroups, Catalog.Sort sort) {
        StringBuilder where = new StringBuilder("1");
        appendTab(where, kind, favorites);
        List<String> args = new ArrayList<>();
        if (group != null) {
            where.append(" AND category=?");
            args.add(group);
        }
        if (!text.isEmpty()) {
            where.append(" AND instr(title_key,?)>0");
            args.add(text.toLowerCase(Locale.ROOT));
            appendSet(where, "category NOT IN", hiddenGroups);
        }
        return new Selection(where.toString(), args.toArray(new String[0]), sort);
    }

    private static void appendTab(StringBuilder where, Catalog.Kind kind, Set<String> favorites) {
        if (kind != null) where.append(" AND kind=").append(kind.ordinal());
        else if (favorites.isEmpty()) where.append(" AND 0");
        else appendSet(where, "entry_id IN", favorites);
    }

    private static void appendSet(StringBuilder where, String condition, Set<String> values) {
        if (values.isEmpty()) return;
        where.append(" AND ").append(condition).append('(');
        boolean first = true;
        for (String value : values) {
            if (!first) where.append(',');
            int start = 0;
            for (int separator; (separator = value.indexOf(0, start)) >= 0; start = separator + 1) {
                DatabaseUtils.appendEscapedSQLString(where, value.substring(start, separator));
                where.append("||char(0)||");
            }
            DatabaseUtils.appendEscapedSQLString(where, value.substring(start));
            first = false;
        }
        where.append(')');
    }

    private Row first(String where, String[] args, String order) {
        try (SQLiteDatabase db = open();
             Cursor result = db.rawQuery("SELECT " + columns(db) + " FROM titles WHERE " + where
                     + " ORDER BY " + order + " LIMIT 1", args)) {
            return result.moveToFirst() ? read(result) : null;
        }
    }

    private static String columns(SQLiteDatabase db) {
        return COLUMNS + (db.getVersion() >= 1 ? ",artwork" : ",''");
    }

    private static Row read(Cursor row) {
        return new Row(row.getLong(0), new Catalog.Entry(row.getString(1), row.getString(2), row.getString(3),
                KINDS[row.getInt(4)], row.getString(5), row.getInt(6), row.getString(7), row.getString(8),
                row.getString(9), row.getInt(10) != 0, row.getString(11), 0));
    }

    private final class Selection implements Rows {
        private final String where;
        private final String[] args;
        private final Catalog.Sort sort;

        Selection(String where, String[] args, Catalog.Sort sort) {
            this.where = where;
            this.args = args;
            this.sort = sort;
        }

        @Override public int size() { return size(null); }

        @Override public int size(CancellationSignal signal) {
            try (SQLiteDatabase db = open();
                 Cursor count = db.rawQuery("SELECT count(*) FROM titles WHERE " + where, args, signal)) {
                count.moveToFirst();
                return Math.toIntExact(count.getLong(0));
            }
        }

        @Override public List<Row> page(int offset, int limit) { return page(offset, limit, null); }

        @Override public List<Row> page(int offset, int limit, CancellationSignal signal) {
            List<Row> rows = new ArrayList<>(limit);
            try (SQLiteDatabase db = open();
                 Cursor result = db.rawQuery("SELECT " + columns(db) + " FROM titles WHERE " + where
                         + " ORDER BY " + order(true) + " LIMIT " + limit + " OFFSET " + offset, args, signal)) {
                while (result.moveToNext()) rows.add(read(result));
            }
            return rows;
        }

        @Override public Row adjacent(Row current, int direction) {
            boolean forward = direction > 0;
            String sequenceCondition = "sequence" + (forward ? ">?" : "<?");
            String comparison = sequenceCondition;
            List<String> seek = new ArrayList<>(java.util.Arrays.asList(args));
            if (sort != Catalog.Sort.PLAYLIST) {
                String titleKey = current.entry().title().toLowerCase(Locale.ROOT);
                boolean above = forward == (sort == Catalog.Sort.ASCENDING);
                comparison = "(title_key" + (above ? ">?" : "<?") + " OR (title_key=? AND "
                        + sequenceCondition + "))";
                seek.add(titleKey);
                seek.add(titleKey);
            }
            seek.add(Long.toString(current.sequence()));
            return first(where + " AND kind=" + current.entry().kind().ordinal()
                    + " AND url<>'' AND " + comparison, seek.toArray(new String[0]), order(forward));
        }

        private String order(boolean forward) {
            String sequence = forward ? "sequence" : "sequence DESC";
            if (sort == Catalog.Sort.PLAYLIST) return sequence;
            boolean ascending = (sort == Catalog.Sort.ASCENDING) == forward;
            return "title_key " + (ascending ? "ASC," : "DESC,") + sequence;
        }
    }
}
