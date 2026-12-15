package com.blockpanel.app.ai;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import com.mccontroller.mc.Json;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 本地 SQLite + FTS5 长期记忆库（按 profile_id 隔离，不支持 FTS5 的设备自动降级 LIKE + tags 检索）。
 * 写入前严格脱敏过滤 apiKey / authmePassword / token 等敏感凭据。
 */
public final class AiMemoryStore extends SQLiteOpenHelper {

    private static final String DB_NAME = "bp_ai_memory.db";
    private static final int DB_VERSION = 1;
    private static final String TABLE_MEM = "ai_memories";
    private static final String TABLE_FTS = "ai_memories_fts";

    private static final Pattern PAT_KEY_VALUE_SECRET = Pattern.compile(
            "(?i)(api[_-]?key|authme[_-]?password|password|passwd|secret|access[_-]?token|authorization)\\s*([:=])\\s*\"?([^\\s\",;}\\]]{3,})\"?"
    );
    private static final Pattern PAT_SK_TOKEN = Pattern.compile("\\bsk-[A-Za-z0-9_-]{12,}\\b");
    private static final Pattern PAT_BEARER = Pattern.compile("(?i)\\bBearer\\s+[A-Za-z0-9._-]{12,}\\b");
    private static final Pattern PAT_AUTHME_CMD = Pattern.compile("(?i)(/(?:login|l|register|reg|changepassword)\\s+)\\S+(?:\\s+\\S+)?");

    private final Context appContext;
    private final Object dbLock = new Object();
    private volatile boolean fts5Available = false;

    public AiMemoryStore(Context ctx) {
        super(ctx.getApplicationContext(), DB_NAME, null, DB_VERSION);
        this.appContext = ctx.getApplicationContext();
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE_MEM + " ("
                + "id TEXT PRIMARY KEY, "
                + "profile_id TEXT NOT NULL, "
                + "category TEXT NOT NULL, "
                + "tags TEXT DEFAULT '', "
                + "content TEXT NOT NULL, "
                + "updated_at INTEGER NOT NULL, "
                + "hit_count INTEGER DEFAULT 0"
                + ")");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_ai_mem_prof_cat "
                + "ON " + TABLE_MEM + " (profile_id, category, updated_at DESC)");
        ensureFts5(db);
    }

    @Override
    public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        ensureFts5(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        onCreate(db);
    }

    private void ensureFts5(SQLiteDatabase db) {
        try {
            db.execSQL("CREATE VIRTUAL TABLE IF NOT EXISTS " + TABLE_FTS
                    + " USING fts5(id UNINDEXED, profile_id UNINDEXED, category UNINDEXED, tags, content)");
            fts5Available = true;
        } catch (Throwable ignored) {
            fts5Available = false;
        }
    }

    public boolean isFts5Available() {
        synchronized (dbLock) {
            getReadableDatabase();
            return fts5Available;
        }
    }

    public List<Map<String, Object>> listMemories(String profileId, String category) {
        String pid = normalizeProfileId(profileId);
        String cat = category == null ? "" : category.trim().toLowerCase(Locale.ROOT);
        List<Map<String, Object>> out = new ArrayList<>();
        synchronized (dbLock) {
            SQLiteDatabase db = getReadableDatabase();
            String sql = cat.isEmpty()
                    ? "SELECT id, profile_id, category, tags, content, updated_at, hit_count FROM " + TABLE_MEM
                      + " WHERE profile_id = ? ORDER BY CASE category WHEN 'core' THEN 0 WHEN 'playbook' THEN 1 ELSE 2 END, updated_at DESC"
                    : "SELECT id, profile_id, category, tags, content, updated_at, hit_count FROM " + TABLE_MEM
                      + " WHERE profile_id = ? AND category = ? ORDER BY updated_at DESC";
            String[] args = cat.isEmpty() ? new String[]{pid} : new String[]{pid, cat};
            try (Cursor c = db.rawQuery(sql, args)) {
                while (c.moveToNext()) {
                    out.add(readRow(c));
                }
            }
        }
        return out;
    }

    public List<Map<String, Object>> searchMemories(String profileId, String query, int limit) {
        String pid = normalizeProfileId(profileId);
        int maxRows = Math.max(1, Math.min(50, limit <= 0 ? 5 : limit));
        String rawQ = query == null ? "" : query.trim();
        if (rawQ.isEmpty()) {
            List<Map<String, Object>> all = listMemories(pid, "");
            return all.size() > maxRows ? new ArrayList<>(all.subList(0, maxRows)) : all;
        }

        List<String> tokens = extractSearchTokens(rawQ);
        Map<String, ScoredRow> candidates = new LinkedHashMap<>();

        synchronized (dbLock) {
            SQLiteDatabase db = getWritableDatabase();

            // 1) FTS5 检索（若可用）
            if (fts5Available && !tokens.isEmpty()) {
                String ftsQuery = buildFtsQuery(tokens);
                if (!ftsQuery.isEmpty()) {
                    String sql = "SELECT m.id, m.profile_id, m.category, m.tags, m.content, m.updated_at, m.hit_count "
                            + "FROM " + TABLE_FTS + " f JOIN " + TABLE_MEM + " m ON f.id = m.id "
                            + "WHERE m.profile_id = ? AND " + TABLE_FTS + " MATCH ? LIMIT ?";
                    try (Cursor c = db.rawQuery(sql, new String[]{pid, ftsQuery, String.valueOf(maxRows * 3)})) {
                        while (c.moveToNext()) {
                            Map<String, Object> row = readRow(c);
                            String id = String.valueOf(row.get("id"));
                            candidates.put(id, new ScoredRow(row, scoreRow(row, tokens, true)));
                        }
                    } catch (Throwable ignored) {
                        // FTS5 查询语法异常或设备兼容问题时静默降级至 LIKE
                    }
                }
            }

            // 2) LIKE + tags 检索（兼容无 FTS5 设备及中文短语子串匹配）
            if (candidates.size() < maxRows) {
                StringBuilder where = new StringBuilder("profile_id = ? AND (");
                List<String> args = new ArrayList<>();
                args.add(pid);
                List<String> likeTokens = tokens.isEmpty() ? Collections.singletonList(rawQ) : tokens;
                int used = 0;
                for (String tk : likeTokens) {
                    if (tk.isEmpty()) continue;
                    if (used >= 8) break;
                    if (used > 0) where.append(" OR ");
                    where.append("LOWER(content) LIKE ? OR LOWER(tags) LIKE ?");
                    String pattern = "%" + tk.toLowerCase(Locale.ROOT) + "%";
                    args.add(pattern);
                    args.add(pattern);
                    used++;
                }
                if (used > 0) {
                    where.append(") ORDER BY hit_count DESC, updated_at DESC LIMIT ?");
                    args.add(String.valueOf(maxRows * 4));
                    String sql = "SELECT id, profile_id, category, tags, content, updated_at, hit_count FROM "
                            + TABLE_MEM + " WHERE " + where;
                    try (Cursor c = db.rawQuery(sql, args.toArray(new String[0]))) {
                        while (c.moveToNext()) {
                            Map<String, Object> row = readRow(c);
                            String id = String.valueOf(row.get("id"));
                            if (!candidates.containsKey(id)) {
                                candidates.put(id, new ScoredRow(row, scoreRow(row, likeTokens, false)));
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            }

            List<ScoredRow> ranked = new ArrayList<>(candidates.values());
            Collections.sort(ranked, new Comparator<ScoredRow>() {
                @Override
                public int compare(ScoredRow a, ScoredRow b) {
                    return Double.compare(b.score, a.score);
                }
            });

            List<Map<String, Object>> result = new ArrayList<>();
            int take = Math.min(maxRows, ranked.size());
            for (int i = 0; i < take; i++) {
                Map<String, Object> row = ranked.get(i).row;
                String id = String.valueOf(row.get("id"));
                long newHits = ((Number) row.get("hit_count")).longValue() + 1L;
                row.put("hit_count", newHits);
                try {
                    db.execSQL("UPDATE " + TABLE_MEM + " SET hit_count = hit_count + 1 WHERE id = ?", new Object[]{id});
                } catch (Throwable ignored) {}
                result.add(row);
            }
            return result;
        }
    }

    public Map<String, Object> upsertMemory(Map<String, Object> item) {
        if (item == null) throw new IllegalArgumentException("记忆对象不能为空");
        String id = Json.str(item, "id", "").trim();
        if (id.isEmpty()) id = "mem_" + System.currentTimeMillis() + "_" + UUID.randomUUID().toString().substring(0, 6);
        String pid = normalizeProfileId(Json.str(item, "profile_id", Json.str(item, "profileId", "default")));
        String cat = normalizeCategory(Json.str(item, "category", "playbook"));
        String rawTags = Json.str(item, "tags", "");
        String rawContent = Json.str(item, "content", "").trim();
        if (rawContent.isEmpty()) throw new IllegalArgumentException("记忆内容 content 不能为空");

        Set<String> runtimeSecrets = collectRuntimeSecrets();
        String safeTags = sanitizeSensitiveText(rawTags, runtimeSecrets);
        String safeContent = sanitizeSensitiveText(rawContent, runtimeSecrets);
        long now = System.currentTimeMillis();

        synchronized (dbLock) {
            SQLiteDatabase db = getWritableDatabase();
            long existingHits = 0;
            try (Cursor c = db.rawQuery("SELECT hit_count FROM " + TABLE_MEM + " WHERE id = ?", new String[]{id})) {
                if (c.moveToFirst()) existingHits = c.getLong(0);
            }

            ContentValues cv = new ContentValues();
            cv.put("id", id);
            cv.put("profile_id", pid);
            cv.put("category", cat);
            cv.put("tags", safeTags);
            cv.put("content", safeContent);
            cv.put("updated_at", now);
            cv.put("hit_count", existingHits);
            db.insertWithOnConflict(TABLE_MEM, null, cv, SQLiteDatabase.CONFLICT_REPLACE);

            if (fts5Available) {
                try {
                    db.delete(TABLE_FTS, "id = ?", new String[]{id});
                    ContentValues fcv = new ContentValues();
                    fcv.put("id", id);
                    fcv.put("profile_id", pid);
                    fcv.put("category", cat);
                    fcv.put("tags", safeTags);
                    fcv.put("content", safeContent);
                    db.insert(TABLE_FTS, null, fcv);
                } catch (Throwable ignored) {}
            }

            Map<String, Object> saved = new LinkedHashMap<>();
            saved.put("id", id);
            saved.put("profile_id", pid);
            saved.put("category", cat);
            saved.put("tags", safeTags);
            saved.put("content", safeContent);
            saved.put("updated_at", now);
            saved.put("hit_count", existingHits);
            return saved;
        }
    }

    public boolean deleteMemory(String id) {
        if (id == null || id.trim().isEmpty()) return false;
        String cleanId = id.trim();
        synchronized (dbLock) {
            SQLiteDatabase db = getWritableDatabase();
            int n = db.delete(TABLE_MEM, "id = ?", new String[]{cleanId});
            if (fts5Available) {
                try { db.delete(TABLE_FTS, "id = ?", new String[]{cleanId}); } catch (Throwable ignored) {}
            }
            return n > 0;
        }
    }

    public boolean clearMemories(String profileId) {
        String pid = normalizeProfileId(profileId);
        synchronized (dbLock) {
            SQLiteDatabase db = getWritableDatabase();
            int n = db.delete(TABLE_MEM, "profile_id = ?", new String[]{pid});
            if (fts5Available) {
                try { db.delete(TABLE_FTS, "profile_id = ?", new String[]{pid}); } catch (Throwable ignored) {}
            }
            return n >= 0;
        }
    }

    // ---------- 脱敏与检索辅助 ----------
    private Set<String> collectRuntimeSecrets() {
        Set<String> secrets = new HashSet<>();
        try {
            SharedPreferences sp = appContext.getSharedPreferences("blockpanel_prefs", Context.MODE_PRIVATE);
            String aiRaw = sp.getString("aiConfig", "");
            if (aiRaw != null && !aiRaw.isEmpty()) {
                Map<String, Object> ai = Json.parseObject(aiRaw);
                String key = Json.str(ai, "apiKey", "").trim();
                if (key.length() >= 6) secrets.add(key);
            }
            String profRaw = sp.getString("profiles", "");
            if (profRaw != null && !profRaw.isEmpty()) {
                Object parsed = Json.parse(profRaw);
                if (parsed instanceof List) {
                    for (Object item : (List<?>) parsed) {
                        if (item instanceof Map) {
                            @SuppressWarnings("unchecked")
                            String pwd = Json.str((Map<String, Object>) item, "authmePassword", "").trim();
                            if (pwd.length() >= 3) secrets.add(pwd);
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return secrets;
    }

    public static String sanitizeSensitiveText(String raw, Set<String> runtimeSecrets) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw;
        if (runtimeSecrets != null) {
            for (String sec : runtimeSecrets) {
                if (sec != null && sec.length() >= 3 && s.contains(sec)) {
                    s = s.replace(sec, "[REDACTED]");
                }
            }
        }
        s = PAT_KEY_VALUE_SECRET.matcher(s).replaceAll("$1$2[REDACTED]");
        s = PAT_SK_TOKEN.matcher(s).replaceAll("[REDACTED_KEY]");
        s = PAT_BEARER.matcher(s).replaceAll("Bearer [REDACTED]");
        s = PAT_AUTHME_CMD.matcher(s).replaceAll("$1[REDACTED]");
        return s.trim();
    }

    private static String normalizeProfileId(String pid) {
        String s = pid == null ? "" : pid.trim();
        return s.isEmpty() ? "default" : s;
    }

    private static String normalizeCategory(String cat) {
        String c = cat == null ? "" : cat.trim().toLowerCase(Locale.ROOT);
        if ("core".equals(c) || "playbook".equals(c) || "summary".equals(c)) return c;
        return "playbook";
    }

    private static Map<String, Object> readRow(Cursor c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", c.getString(0));
        m.put("profile_id", c.getString(1));
        m.put("category", c.getString(2));
        m.put("tags", c.getString(3) != null ? c.getString(3) : "");
        m.put("content", c.getString(4));
        m.put("updated_at", c.getLong(5));
        m.put("hit_count", c.getLong(6));
        return m;
    }

    private static List<String> extractSearchTokens(String query) {
        Set<String> set = new LinkedHashSet<>();
        String[] parts = query.split("[\\s,，。；;:/\\\\|\\[\\](){}]+");
        for (String p : parts) {
            String t = p.trim();
            if (t.length() >= 2) set.add(t);
        }
        if (set.isEmpty() && !query.trim().isEmpty()) {
            set.add(query.trim());
        }
        return new ArrayList<>(set);
    }

    private static String buildFtsQuery(List<String> tokens) {
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (String t : tokens) {
            String clean = t.replace("\"", "").replace("*", "").trim();
            if (clean.length() < 2) continue;
            if (count > 0) sb.append(" OR ");
            sb.append('"').append(clean).append('"');
            count++;
            if (count >= 8) break;
        }
        return sb.toString();
    }

    private static double scoreRow(Map<String, Object> row, List<String> tokens, boolean fromFts) {
        double score = fromFts ? 10.0 : 4.0;
        String content = String.valueOf(row.get("content")).toLowerCase(Locale.ROOT);
        String tags = String.valueOf(row.get("tags")).toLowerCase(Locale.ROOT);
        String cat = String.valueOf(row.get("category"));
        for (String tk : tokens) {
            String l = tk.toLowerCase(Locale.ROOT);
            if (tags.contains(l)) score += 6.0;
            if (content.contains(l)) score += 3.5;
        }
        if ("core".equals(cat)) score += 2.5;
        else if ("playbook".equals(cat)) score += 1.5;
        long hits = ((Number) row.get("hit_count")).longValue();
        score += Math.min(8.0, Math.log1p(Math.max(0, hits)) * 2.2);
        long updatedAt = ((Number) row.get("updated_at")).longValue();
        double ageDays = Math.max(0.0, (System.currentTimeMillis() - updatedAt) / 86400000.0);
        score += 3.0 / (1.0 + ageDays / 7.0);
        return score;
    }

    private static final class ScoredRow {
        final Map<String, Object> row;
        final double score;
        ScoredRow(Map<String, Object> row, double score) {
            this.row = row;
            this.score = score;
        }
    }
}
