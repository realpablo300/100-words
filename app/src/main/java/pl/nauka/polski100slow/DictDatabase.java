package pl.nauka.polski100slow;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.PushbackInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * Offline SQLite + FTS4 Polish-Ukrainian dictionary database manager.
 * Unpacks assets/dict_pl_uk.db.bin once per DB_VERSION into internal storage
 * and serves sub-5ms queries to WebView via MainActivity.DictBridge.
 */
public class DictDatabase {

    private static final int DB_VERSION = 4;
    private static final String ASSET_NAME = "dict_pl_uk.db.bin";
    private static final String DB_NAME = "dict_pl_uk.db";
    private static final String PREFS_NAME = "polski_dict_db_prefs";
    private static final String PREF_VER_KEY = "installed_db_version";

    private final Context appContext;
    private SQLiteDatabase db;
    private volatile boolean ready = false;
    private volatile String initError = null;

    public DictDatabase(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public boolean isReady() {
        return ready && db != null && db.isOpen();
    }

    public String getInitError() {
        return initError;
    }

    public synchronized boolean initBlocking() {
        if (ready && db != null && db.isOpen()) {
            return true;
        }
        try {
            File dbFile = appContext.getDatabasePath(DB_NAME);
            File parent = dbFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }

            SharedPreferences prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            int installedVer = prefs.getInt(PREF_VER_KEY, 0);

            if (installedVer != DB_VERSION || !dbFile.exists() || dbFile.length() < 100_000L) {
                File tmpFile = new File(parent, DB_NAME + ".tmp");
                if (tmpFile.exists()) {
                    tmpFile.delete();
                }
                try (PushbackInputStream pbis = new PushbackInputStream(
                             new BufferedInputStream(appContext.getAssets().open(ASSET_NAME), 65536), 2);
                     BufferedOutputStream bos = new BufferedOutputStream(new FileOutputStream(tmpFile), 65536)) {
                    byte[] magic = new byte[2];
                    int mRead = pbis.read(magic, 0, 2);
                    if (mRead > 0) {
                        pbis.unread(magic, 0, mRead);
                    }
                    boolean isGzip = (mRead == 2 && (magic[0] & 0xFF) == 0x1F && (magic[1] & 0xFF) == 0x8B);
                    InputStream src = isGzip ? new GZIPInputStream(pbis, 65536) : pbis;
                    byte[] buf = new byte[65536];
                    int read;
                    while ((read = src.read(buf)) != -1) {
                        bos.write(buf, 0, read);
                    }
                    bos.flush();
                }
                if (dbFile.exists()) {
                    dbFile.delete();
                }
                if (!tmpFile.renameTo(dbFile)) {
                    throw new IllegalStateException("Failed to rename unpacked dictionary DB");
                }
                prefs.edit().putInt(PREF_VER_KEY, DB_VERSION).apply();
            }

            db = SQLiteDatabase.openDatabase(
                    dbFile.getAbsolutePath(),
                    null,
                    SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS
            );
            ready = true;
            initError = null;
            return true;
        } catch (Exception e) {
            initError = e.getMessage();
            ready = false;
            return false;
        }
    }

    public synchronized void close() {
        ready = false;
        if (db != null) {
            try {
                db.close();
            } catch (Exception ignored) {
            }
            db = null;
        }
    }

    private SQLiteDatabase requireDb() {
        if (!isReady()) {
            initBlocking();
        }
        return db;
    }

    private static String normalizePl(String s) {
        if (s == null) return "";
        String lower = s.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            switch (c) {
                case 'ą': sb.append('a'); break;
                case 'ć': sb.append('c'); break;
                case 'ę': sb.append('e'); break;
                case 'ł': sb.append('l'); break;
                case 'ń': sb.append('n'); break;
                case 'ó': sb.append('o'); break;
                case 'ś': sb.append('s'); break;
                case 'ź':
                case 'ż': sb.append('z'); break;
                case '\u0301': break; // strip Ukrainian stress mark
                default: sb.append(c);
            }
        }
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    private static String sanitizeFtsToken(String s) {
        if (s == null) return "";
        // Keep only letters, digits, spaces
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c) || c == ' ') {
                sb.append(c);
            } else {
                sb.append(' ');
            }
        }
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    private static JSONObject rowToEntryJson(Cursor c) {
        JSONObject o = new JSONObject();
        try {
            o.put("id", c.getInt(0));
            o.put("pl", c.getString(1));
            o.put("ua", c.getString(2));
            o.put("pos", c.getString(3));
            o.put("gram", c.getString(4));
            o.put("freq", c.getInt(5));
            o.put("tier", c.getInt(6));
            o.put("block", c.getInt(7));
            o.put("inTrainer", c.getInt(8) == 1);
            o.put("tr", c.getString(9));
            o.put("exPl", c.getString(10));
            o.put("exUa", c.getString(11));
            o.put("note", c.getString(12));
            o.put("allUa", c.getString(13));
            o.put("emoji", c.getString(14));
            o.put("color", c.getString(15));
        } catch (Exception ignored) {
        }
        return o;
    }

    private static final String ENTRY_COLS =
            "e.id, e.pl, e.ua, e.pos, e.gram, e.freq, e.tier, e.block_num, e.in_trainer, " +
            "e.tr, e.ex_pl, e.ex_ua, e.note, e.all_ua, e.emoji, e.color";

    public String getStats() {
        SQLiteDatabase d = requireDb();
        if (d == null) return "{}";
        try (Cursor c = d.rawQuery("SELECT val FROM meta WHERE key='stats'", null)) {
            if (c.moveToFirst()) {
                return c.getString(0);
            }
        } catch (Exception ignored) {
        }
        return "{}";
    }

    public String getPosCounts() {
        SQLiteDatabase d = requireDb();
        JSONObject out = new JSONObject();
        if (d == null) return out.toString();
        try (Cursor c = d.rawQuery(
                "SELECT pos, COUNT(*) FROM entries WHERE in_trainer = 1 GROUP BY pos", null)) {
            while (c.moveToNext()) {
                out.put(c.getString(0), c.getInt(1));
            }
        } catch (Exception ignored) {
        }
        return out.toString();
    }

    public String getWord(int id) {
        SQLiteDatabase d = requireDb();
        if (d == null) return "{}";
        try (Cursor c = d.rawQuery("SELECT " + ENTRY_COLS + " FROM entries e WHERE e.id = ?",
                new String[]{String.valueOf(id)})) {
            if (c.moveToFirst()) {
                return rowToEntryJson(c).toString();
            }
        } catch (Exception ignored) {
        }
        return "{}";
    }

    public String getWordsByIds(String idsCsv) {
        SQLiteDatabase d = requireDb();
        JSONArray arr = new JSONArray();
        if (d == null || idsCsv == null || idsCsv.trim().isEmpty()) return "[]";
        List<Integer> ids = parseIntList(idsCsv);
        if (ids.isEmpty()) return "[]";

        Map<Integer, JSONObject> map = new HashMap<>();
        for (int start = 0; start < ids.size(); start += 450) {
            int end = Math.min(ids.size(), start + 450);
            StringBuilder sb = new StringBuilder();
            String[] args = new String[end - start];
            for (int i = start; i < end; i++) {
                if (i > start) sb.append(',');
                sb.append('?');
                args[i - start] = String.valueOf(ids.get(i));
            }
            try (Cursor c = d.rawQuery(
                    "SELECT " + ENTRY_COLS + " FROM entries e WHERE e.id IN (" + sb + ")", args)) {
                while (c.moveToNext()) {
                    JSONObject obj = rowToEntryJson(c);
                    map.put(obj.optInt("id"), obj);
                }
            } catch (Exception ignored) {
            }
        }
        for (Integer id : ids) {
            JSONObject obj = map.get(id);
            if (obj != null) arr.put(obj);
        }
        return arr.toString();
    }

    public String search(String rawQuery, String dir, String posFilter, int limit, int offset) {
        SQLiteDatabase d = requireDb();
        JSONObject res = new JSONObject();
        JSONArray items = new JSONArray();
        JSONArray formMatches = new JSONArray();
        if (d == null) {
            try { res.put("items", items); res.put("formMatches", formMatches); } catch (Exception ignored) {}
            return res.toString();
        }
        int safeLimit = Math.max(1, Math.min(limit, 100));
        int safeOffset = Math.max(0, offset);
        String qNorm = normalizePl(rawQuery);
        String qClean = sanitizeFtsToken(qNorm);
        boolean hasPos = posFilter != null && !posFilter.isEmpty() && !"all".equals(posFilter);
        String posClause = hasPos ? " AND e.pos = ? " : "";

        try {
            if (qNorm.isEmpty()) {
                // Browse mode: top frequent entries
                List<String> args = new ArrayList<>();
                String sql = "SELECT " + ENTRY_COLS + " FROM entries e WHERE 1=1 " + posClause +
                        " ORDER BY e.freq DESC, e.id ASC LIMIT ? OFFSET ?";
                if (hasPos) args.add(posFilter);
                args.add(String.valueOf(safeLimit));
                args.add(String.valueOf(safeOffset));
                try (Cursor c = d.rawQuery(sql, args.toArray(new String[0]))) {
                    while (c.moveToNext()) items.put(rowToEntryJson(c));
                }
            } else {
                boolean allowPl = !"ua2pl".equals(dir);
                boolean allowUa = !"pl2ua".equals(dir);

                // 1. Inflected form lookup (on first page only, when Polish search allowed)
                if (safeOffset == 0 && allowPl && !qNorm.contains(" ") && qNorm.length() >= 2) {
                    List<String> fArgs = new ArrayList<>();
                    fArgs.add(qNorm);
                    if (hasPos) fArgs.add(posFilter);
                    String fSql = "SELECT f.form_pl, f.tag, " + ENTRY_COLS +
                            " FROM forms f JOIN entries e ON e.id = f.entry_id" +
                            " WHERE f.form_norm = ? " + posClause +
                            " ORDER BY e.freq DESC, e.id ASC LIMIT 8";
                    try (Cursor c = d.rawQuery(fSql, fArgs.toArray(new String[0]))) {
                        Set<Integer> seenFormEntry = new HashSet<>();
                        while (c.moveToNext()) {
                            int eid = c.getInt(2);
                            if (seenFormEntry.add(eid)) {
                                JSONObject fm = new JSONObject();
                                fm.put("formPl", c.getString(0));
                                fm.put("tag", c.getString(1));
                                JSONObject entry = new JSONObject();
                                entry.put("id", eid);
                                entry.put("pl", c.getString(3));
                                entry.put("ua", c.getString(4));
                                entry.put("pos", c.getString(5));
                                entry.put("gram", c.getString(6));
                                entry.put("freq", c.getInt(7));
                                entry.put("tier", c.getInt(8));
                                entry.put("block", c.getInt(9));
                                entry.put("inTrainer", c.getInt(10) == 1);
                                entry.put("tr", c.getString(11));
                                entry.put("exPl", c.getString(12));
                                entry.put("exUa", c.getString(13));
                                entry.put("note", c.getString(14));
                                entry.put("allUa", c.getString(15));
                                entry.put("emoji", c.getString(16));
                                entry.put("color", c.getString(17));
                                fm.put("entry", entry);
                                formMatches.put(fm);
                            }
                        }
                    }
                }

                // 2. FTS4 prefix query
                Set<Integer> seenIds = new HashSet<>();
                if (!qClean.isEmpty()) {
                    String[] toks = qClean.split(" ");
                    StringBuilder ftsExpr = new StringBuilder();
                    for (int i = 0; i < toks.length; i++) {
                        if (toks[i].isEmpty()) continue;
                        if (ftsExpr.length() > 0) ftsExpr.append(' ');
                        if (!allowUa) {
                            ftsExpr.append("pl_norm:").append(toks[i]).append('*');
                        } else if (!allowPl) {
                            ftsExpr.append("ua_norm:").append(toks[i]).append('*');
                        } else {
                            ftsExpr.append(toks[i]).append('*');
                        }
                    }
                    if (ftsExpr.length() > 0) {
                        List<String> args = new ArrayList<>();
                        args.add(ftsExpr.toString());
                        if (hasPos) args.add(posFilter);
                        args.add(qNorm);
                        args.add(qNorm);
                        args.add(qNorm + "%");
                        args.add(qNorm + "%");
                        args.add(String.valueOf(safeLimit));
                        args.add(String.valueOf(safeOffset));

                        String sql = "SELECT " + ENTRY_COLS +
                                " FROM entries_fts f JOIN entries e ON e.id = f.docid" +
                                " WHERE entries_fts MATCH ? " + posClause +
                                " ORDER BY (e.pl_norm = ? OR e.ua_norm = ?) DESC," +
                                "          (e.pl_norm LIKE ? OR e.ua_norm LIKE ?) DESC," +
                                "          e.freq DESC, e.id ASC" +
                                " LIMIT ? OFFSET ?";
                        try (Cursor c = d.rawQuery(sql, args.toArray(new String[0]))) {
                            while (c.moveToNext()) {
                                JSONObject obj = rowToEntryJson(c);
                                if (seenIds.add(obj.optInt("id"))) {
                                    items.put(obj);
                                }
                            }
                        }
                    }
                }

                // 3. Fallback LIKE prefix search if FTS returned 0 (e.g. punctuation or hyphenated query)
                if (items.length() == 0 && safeOffset == 0) {
                    List<String> args = new ArrayList<>();
                    StringBuilder where = new StringBuilder("(");
                    if (allowPl) {
                        where.append("e.pl_norm LIKE ?");
                        args.add(qNorm + "%");
                    }
                    if (allowUa) {
                        if (allowPl) where.append(" OR ");
                        where.append("e.ua_norm LIKE ?");
                        args.add("%" + qNorm + "%");
                    }
                    where.append(")");
                    if (hasPos) args.add(posFilter);
                    args.add(String.valueOf(safeLimit));

                    String sql = "SELECT " + ENTRY_COLS + " FROM entries e WHERE " + where + posClause +
                            " ORDER BY e.freq DESC, e.id ASC LIMIT ?";
                    try (Cursor c = d.rawQuery(sql, args.toArray(new String[0]))) {
                        while (c.moveToNext()) {
                            JSONObject obj = rowToEntryJson(c);
                            if (seenIds.add(obj.optInt("id"))) {
                                items.put(obj);
                            }
                        }
                    }
                }
            }

            res.put("items", items);
            res.put("formMatches", formMatches);
        } catch (Exception e) {
            try {
                res.put("items", items);
                res.put("formMatches", formMatches);
                res.put("error", e.getMessage());
            } catch (Exception ignored) {
            }
        }
        return res.toString();
    }

    /**
     * Fetch trainer words for a scope:
     *   - "tier:0".."tier:5" with blockNum > 0 -> exact 50-word block
     *   - "tier:0".."tier:5" with blockNum == 0 -> smart round from whole tier
     *   - "pos:noun" / "pos:verb" / "pos:adj" / "pos:adv" -> smart round or 50-word slice
     *   - "all" -> smart round across all clean trainer lemmas (in_trainer = 1)
     */
    public String getTrainerPool(String scope, int blockNum, int limit, String learnedIdsCsv) {
        SQLiteDatabase d = requireDb();
        JSONArray out = new JSONArray();
        if (d == null) return "[]";

        Set<Integer> learned = new HashSet<>(parseIntList(learnedIdsCsv));
        int safeLimit = limit <= 0 ? 50 : Math.min(limit, 200);

        try {
            if (scope != null && scope.startsWith("tier:")) {
                int tier = Integer.parseInt(scope.substring(5));
                if (blockNum > 0) {
                    try (Cursor c = d.rawQuery(
                            "SELECT " + ENTRY_COLS + " FROM entries e WHERE e.tier = ? AND e.block_num = ? ORDER BY e.id ASC",
                            new String[]{String.valueOf(tier), String.valueOf(blockNum)})) {
                        while (c.moveToNext()) out.put(rowToEntryJson(c));
                    }
                    return out.toString();
                } else {
                    // Whole tier smart round: sample candidates and prioritize unlearned
                    int fetchN = Math.min(300, safeLimit * 5);
                    List<JSONObject> unlearned = new ArrayList<>();
                    List<JSONObject> rest = new ArrayList<>();
                    try (Cursor c = d.rawQuery(
                            "SELECT " + ENTRY_COLS + " FROM entries e WHERE e.tier = ? ORDER BY RANDOM() LIMIT ?",
                            new String[]{String.valueOf(tier), String.valueOf(fetchN)})) {
                        while (c.moveToNext()) {
                            JSONObject obj = rowToEntryJson(c);
                            if (learned.contains(obj.optInt("id"))) rest.add(obj);
                            else unlearned.add(obj);
                        }
                    }
                    return mergePrioritized(unlearned, rest, safeLimit).toString();
                }
            }

            if (scope != null && scope.startsWith("pos:")) {
                String pos = scope.substring(4);
                if (blockNum > 0) {
                    int off = (blockNum - 1) * 50;
                    try (Cursor c = d.rawQuery(
                            "SELECT " + ENTRY_COLS + " FROM entries e WHERE e.in_trainer = 1 AND e.pos = ? ORDER BY e.tier ASC, e.id ASC LIMIT 50 OFFSET ?",
                            new String[]{pos, String.valueOf(off)})) {
                        while (c.moveToNext()) out.put(rowToEntryJson(c));
                    }
                    return out.toString();
                } else {
                    int fetchN = Math.min(300, safeLimit * 5);
                    List<JSONObject> unlearned = new ArrayList<>();
                    List<JSONObject> rest = new ArrayList<>();
                    try (Cursor c = d.rawQuery(
                            "SELECT " + ENTRY_COLS + " FROM entries e WHERE e.in_trainer = 1 AND e.pos = ? ORDER BY RANDOM() LIMIT ?",
                            new String[]{pos, String.valueOf(fetchN)})) {
                        while (c.moveToNext()) {
                            JSONObject obj = rowToEntryJson(c);
                            if (learned.contains(obj.optInt("id"))) rest.add(obj);
                            else unlearned.add(obj);
                        }
                    }
                    return mergePrioritized(unlearned, rest, safeLimit).toString();
                }
            }

            // Default: "all" clean trainer lemmas
            int fetchN = Math.min(300, safeLimit * 5);
            List<JSONObject> unlearned = new ArrayList<>();
            List<JSONObject> rest = new ArrayList<>();
            try (Cursor c = d.rawQuery(
                    "SELECT " + ENTRY_COLS + " FROM entries e WHERE e.in_trainer = 1 ORDER BY RANDOM() LIMIT ?",
                    new String[]{String.valueOf(fetchN)})) {
                while (c.moveToNext()) {
                    JSONObject obj = rowToEntryJson(c);
                    if (learned.contains(obj.optInt("id"))) rest.add(obj);
                    else unlearned.add(obj);
                }
            }
            return mergePrioritized(unlearned, rest, safeLimit).toString();
        } catch (Exception ignored) {
            return "[]";
        }
    }

    private static JSONArray mergePrioritized(List<JSONObject> unlearned, List<JSONObject> rest, int limit) {
        Collections.shuffle(unlearned);
        Collections.shuffle(rest);
        JSONArray arr = new JSONArray();
        for (JSONObject o : unlearned) {
            if (arr.length() >= limit) break;
            arr.put(o);
        }
        for (JSONObject o : rest) {
            if (arr.length() >= limit) break;
            arr.put(o);
        }
        return arr;
    }

    /**
     * Pick smart distractors for Quiz: same part of speech and nearby frequency tier.
     */
    public String getDistractors(int entryId, String pos, int tier, int count) {
        SQLiteDatabase d = requireDb();
        JSONArray out = new JSONArray();
        if (d == null) return "[]";
        int want = Math.max(1, Math.min(count, 6));
        Set<Integer> usedIds = new HashSet<>();
        Set<String> usedUa = new HashSet<>();
        usedIds.add(entryId);

        // Fetch target UA so we never pick a synonym with identical Ukrainian label
        try (Cursor c = d.rawQuery("SELECT ua FROM entries WHERE id = ?", new String[]{String.valueOf(entryId)})) {
            if (c.moveToFirst()) usedUa.add(c.getString(0).toLowerCase(Locale.ROOT));
        } catch (Exception ignored) {
        }

        int minTier = Math.max(0, tier - 1);
        int maxTier = Math.min(5, Math.max(1, tier + 1));

        // Pass 1: same POS + nearby frequency tier
        if (pos != null && !pos.isEmpty() && !"other".equals(pos)) {
            collectDistractors(d,
                    "SELECT " + ENTRY_COLS + " FROM entries e WHERE e.in_trainer = 1 AND e.pos = ? AND e.tier BETWEEN ? AND ? AND e.id != ? ORDER BY RANDOM() LIMIT ?",
                    new String[]{pos, String.valueOf(minTier), String.valueOf(maxTier), String.valueOf(entryId), String.valueOf(want * 4)},
                    usedIds, usedUa, out, want);
        }
        // Pass 2: same POS any tier
        if (out.length() < want && pos != null && !pos.isEmpty() && !"other".equals(pos)) {
            collectDistractors(d,
                    "SELECT " + ENTRY_COLS + " FROM entries e WHERE e.in_trainer = 1 AND e.pos = ? AND e.id != ? ORDER BY RANDOM() LIMIT ?",
                    new String[]{pos, String.valueOf(entryId), String.valueOf(want * 4)},
                    usedIds, usedUa, out, want);
        }
        // Pass 3: any clean trainer lemma
        if (out.length() < want) {
            collectDistractors(d,
                    "SELECT " + ENTRY_COLS + " FROM entries e WHERE e.in_trainer = 1 AND e.id != ? ORDER BY RANDOM() LIMIT ?",
                    new String[]{String.valueOf(entryId), String.valueOf(want * 4)},
                    usedIds, usedUa, out, want);
        }
        return out.toString();
    }

    private static void collectDistractors(SQLiteDatabase d, String sql, String[] args,
                                           Set<Integer> usedIds, Set<String> usedUa,
                                           JSONArray out, int want) {
        try (Cursor c = d.rawQuery(sql, args)) {
            while (c.moveToNext() && out.length() < want) {
                int id = c.getInt(0);
                String ua = c.getString(2).toLowerCase(Locale.ROOT);
                if (!usedIds.contains(id) && !usedUa.contains(ua)) {
                    usedIds.add(id);
                    usedUa.add(ua);
                    out.put(rowToEntryJson(c));
                }
            }
        } catch (Exception ignored) {
        }
    }

    /**
     * Compute learned counts per tier, per POS, and per (tier:block) in <3ms.
     */
    public String getProgressSummary(String learnedIdsCsv) {
        SQLiteDatabase d = requireDb();
        JSONObject res = new JSONObject();
        JSONObject byTier = new JSONObject();
        JSONObject byPos = new JSONObject();
        JSONObject byTierBlock = new JSONObject();
        int totalMatched = 0;

        if (d != null && learnedIdsCsv != null && !learnedIdsCsv.trim().isEmpty()) {
            List<Integer> ids = parseIntList(learnedIdsCsv);
            Map<Integer, Integer> tierMap = new HashMap<>();
            Map<String, Integer> posMap = new HashMap<>();
            Map<String, Integer> tbMap = new HashMap<>();

            for (int start = 0; start < ids.size(); start += 450) {
                int end = Math.min(ids.size(), start + 450);
                StringBuilder sb = new StringBuilder();
                String[] args = new String[end - start];
                for (int i = start; i < end; i++) {
                    if (i > start) sb.append(',');
                    sb.append('?');
                    args[i - start] = String.valueOf(ids.get(i));
                }
                try (Cursor c = d.rawQuery(
                        "SELECT tier, block_num, pos FROM entries WHERE id IN (" + sb + ")", args)) {
                    while (c.moveToNext()) {
                        totalMatched++;
                        int t = c.getInt(0);
                        int b = c.getInt(1);
                        String p = c.getString(2);
                        tierMap.put(t, tierMap.getOrDefault(t, 0) + 1);
                        posMap.put(p, posMap.getOrDefault(p, 0) + 1);
                        if (t >= 0 && b > 0) {
                            String tb = t + ":" + b;
                            tbMap.put(tb, tbMap.getOrDefault(tb, 0) + 1);
                        }
                    }
                } catch (Exception ignored) {
                }
            }
            try {
                for (Map.Entry<Integer, Integer> e : tierMap.entrySet()) byTier.put(String.valueOf(e.getKey()), e.getValue());
                for (Map.Entry<String, Integer> e : posMap.entrySet()) byPos.put(e.getKey(), e.getValue());
                for (Map.Entry<String, Integer> e : tbMap.entrySet()) byTierBlock.put(e.getKey(), e.getValue());
            } catch (Exception ignored) {
            }
        }
        try {
            res.put("totalLearned", totalMatched);
            res.put("byTier", byTier);
            res.put("byPos", byPos);
            res.put("byTierBlock", byTierBlock);
        } catch (Exception ignored) {
        }
        return res.toString();
    }

    /**
     * Fetch inflected forms / declension / conjugation rows for a single entry (uses idx_forms_entry_id).
     */
    public String getFormsForEntry(int entryId) {
        SQLiteDatabase d = requireDb();
        JSONArray out = new JSONArray();
        if (d == null) return "[]";
        String sql = "SELECT form_pl, tag FROM forms WHERE entry_id = ? "
                + "ORDER BY CASE "
                + "WHEN tag LIKE 'теп.%' THEN 1 "
                + "WHEN tag LIKE 'майб.%' THEN 2 "
                + "WHEN tag LIKE 'мин.%' THEN 3 "
                + "WHEN tag LIKE 'нак.%' THEN 4 "
                + "WHEN tag LIKE 'наз.%' THEN 5 "
                + "WHEN tag LIKE 'род.%' THEN 6 "
                + "WHEN tag LIKE 'дав.%' THEN 7 "
                + "WHEN tag LIKE 'знах.%' THEN 8 "
                + "WHEN tag LIKE 'ор.%' THEN 9 "
                + "WHEN tag LIKE 'місц.%' THEN 10 "
                + "WHEN tag LIKE 'кл.%' THEN 11 "
                + "WHEN tag LIKE 'ум.%' THEN 12 "
                + "WHEN tag != '' THEN 13 "
                + "ELSE 14 END ASC, tag ASC, form_pl ASC LIMIT 250";
        try (Cursor c = d.rawQuery(sql, new String[]{String.valueOf(entryId)})) {
            Set<String> seen = new HashSet<>();
            while (c.moveToNext()) {
                String fpl = c.getString(0);
                String tag = c.getString(1);
                String key = fpl + "|" + tag;
                if (seen.add(key)) {
                    JSONObject o = new JSONObject();
                    o.put("formPl", fpl);
                    o.put("tag", tag);
                    out.put(o);
                }
            }
        } catch (Exception ignored) {
        }
        return out.toString();
    }

    /**
     * Fetch clean trainer entries that have real bilingual example sentences (ex_pl != '') for Context/Cloze mode.
     */
    public String getContextPool(String scope, int blockNum, int limit, String learnedIdsCsv) {
        SQLiteDatabase d = requireDb();
        if (d == null) return "[]";
        Set<Integer> learned = new HashSet<>(parseIntList(learnedIdsCsv));
        int safeLimit = limit <= 0 ? 20 : Math.min(limit, 80);
        int fetchN = Math.min(300, safeLimit * 5);
        List<JSONObject> unlearned = new ArrayList<>();
        List<JSONObject> rest = new ArrayList<>();

        try {
            String sql;
            String[] args;
            if (scope != null && scope.startsWith("tier:")) {
                int tier = Integer.parseInt(scope.substring(5));
                if (blockNum > 0) {
                    sql = "SELECT " + ENTRY_COLS + " FROM entries e WHERE e.tier = ? AND e.block_num = ? AND e.ex_pl != '' ORDER BY e.id ASC";
                    args = new String[]{String.valueOf(tier), String.valueOf(blockNum)};
                } else {
                    sql = "SELECT " + ENTRY_COLS + " FROM entries e WHERE e.tier = ? AND e.ex_pl != '' ORDER BY RANDOM() LIMIT ?";
                    args = new String[]{String.valueOf(tier), String.valueOf(fetchN)};
                }
            } else if (scope != null && scope.startsWith("pos:")) {
                String pos = scope.substring(4);
                sql = "SELECT " + ENTRY_COLS + " FROM entries e WHERE e.in_trainer = 1 AND e.pos = ? AND e.ex_pl != '' ORDER BY RANDOM() LIMIT ?";
                args = new String[]{pos, String.valueOf(fetchN)};
            } else {
                sql = "SELECT " + ENTRY_COLS + " FROM entries e WHERE e.in_trainer = 1 AND e.ex_pl != '' ORDER BY RANDOM() LIMIT ?";
                args = new String[]{String.valueOf(fetchN)};
            }

            try (Cursor c = d.rawQuery(sql, args)) {
                while (c.moveToNext()) {
                    JSONObject obj = rowToEntryJson(c);
                    if (learned.contains(obj.optInt("id"))) rest.add(obj);
                    else unlearned.add(obj);
                }
            }
            // Fallback to all examples if a specific 50-word high-tier block had 0 Tatoeba sentences
            if (unlearned.isEmpty() && rest.isEmpty() && scope != null && scope.startsWith("tier:")) {
                int tier = Integer.parseInt(scope.substring(5));
                try (Cursor c = d.rawQuery(
                        "SELECT " + ENTRY_COLS + " FROM entries e WHERE e.tier = ? AND e.ex_pl != '' ORDER BY RANDOM() LIMIT ?",
                        new String[]{String.valueOf(tier), String.valueOf(fetchN)})) {
                    while (c.moveToNext()) {
                        JSONObject obj = rowToEntryJson(c);
                        if (learned.contains(obj.optInt("id"))) rest.add(obj);
                        else unlearned.add(obj);
                    }
                }
            }
            return mergePrioritized(unlearned, rest, safeLimit).toString();
        } catch (Exception ignored) {
            return "[]";
        }
    }

    private static List<Integer> parseIntList(String csv) {
        List<Integer> list = new ArrayList<>();
        if (csv == null || csv.trim().isEmpty()) return list;
        String[] parts = csv.split(",");
        for (String p : parts) {
            String t = p.trim();
            if (t.isEmpty()) continue;
            try {
                list.add(Integer.parseInt(t));
            } catch (NumberFormatException ignored) {
            }
        }
        return list;
    }
}
