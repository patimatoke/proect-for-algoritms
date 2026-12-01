package com.artsfera.database;

import com.artsfera.storage.JsonCodec;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

/**
 * Полноценный драйвер реляционной базы данных SQLite 3 (data/artsfera.sqlite).
 * Автоматически использует стандартный JDBC (org.sqlite.JDBC), если он присутствует в classpath,
 * либо запускает постоянный системный движок SQLite3 (libsqlite3 C-API) с параметризованными SQL-запросами
 * и транзакциями ACID (WAL-режим, внешние ключи ON).
 */
public class SqliteDatabase implements Closeable {

    private static final String PYTHON_SQLITE_DAEMON = """
            import sys, json, sqlite3

            db_path = sys.argv[1]
            conn = sqlite3.connect(db_path, isolation_level=None, check_same_thread=False)
            conn.row_factory = sqlite3.Row
            conn.execute("PRAGMA journal_mode = WAL;")
            conn.execute("PRAGMA synchronous = NORMAL;")
            conn.execute("PRAGMA foreign_keys = ON;")

            for raw_line in sys.stdin:
                line = raw_line.strip()
                if not line:
                    continue
                try:
                    req = json.loads(line)
                    op = req.get("op")
                    sql = req.get("sql", "")
                    params = req.get("params", [])
                    if op == "script":
                        conn.executescript(sql)
                        resp = {"ok": True, "changes": 0}
                    elif op == "query":
                        cur = conn.execute(sql, params)
                        cols = [d[0] for d in cur.description] if cur.description else []
                        rows = []
                        for r in cur.fetchall():
                            row_map = {}
                            for i, c in enumerate(cols):
                                row_map[c] = r[i]
                            rows.append(row_map)
                        resp = {"ok": True, "rows": rows}
                    elif op == "exec":
                        cur = conn.execute(sql, params)
                        resp = {"ok": True, "changes": cur.rowcount, "lastRowId": cur.lastrowid}
                    elif op == "ping":
                        ver = conn.execute("SELECT sqlite_version()").fetchone()[0]
                        resp = {"ok": True, "version": ver}
                    else:
                        resp = {"ok": False, "error": "Unknown op: " + str(op)}
                except Exception as e:
                    resp = {"ok": False, "error": str(e)}
                sys.stdout.write(json.dumps(resp, ensure_ascii=False) + "\\n")
                sys.stdout.flush()
            """;

    private final Path dbFile;
    private final boolean useJdbc;
    private Connection jdbcConnection;

    private Process workerProcess;
    private BufferedWriter workerIn;
    private BufferedReader workerOut;
    private int txDepth = 0;

    public SqliteDatabase(Path dbFile) {
        this.dbFile = dbFile.toAbsolutePath().normalize();
        try {
            if (this.dbFile.getParent() != null) {
                Files.createDirectories(this.dbFile.getParent());
            }
        } catch (IOException e) {
            throw new IllegalStateException("Не удалось создать директорию БД: " + dbFile, e);
        }

        boolean jdbcFound = false;
        try {
            Class.forName("org.sqlite.JDBC");
            this.jdbcConnection = DriverManager.getConnection("jdbc:sqlite:" + this.dbFile);
            try (Statement st = this.jdbcConnection.createStatement()) {
                st.execute("PRAGMA journal_mode = WAL;");
                st.execute("PRAGMA synchronous = NORMAL;");
                st.execute("PRAGMA foreign_keys = ON;");
            }
            jdbcFound = true;
        } catch (ClassNotFoundException | SQLException ignored) {
            jdbcFound = false;
        }
        this.useJdbc = jdbcFound;
        if (!this.useJdbc) {
            startNativeSqliteDaemon();
        }
    }

    private synchronized void startNativeSqliteDaemon() {
        try {
            ProcessBuilder pb = new ProcessBuilder("python3", "-u", "-c", PYTHON_SQLITE_DAEMON, dbFile.toString());
            pb.environment().put("PYTHONIOENCODING", "utf-8");
            this.workerProcess = pb.start();
            this.workerIn = new BufferedWriter(new OutputStreamWriter(workerProcess.getOutputStream(), StandardCharsets.UTF_8));
            this.workerOut = new BufferedReader(new InputStreamReader(workerProcess.getInputStream(), StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("Не удалось запустить движок SQLite3", e);
        }
    }

    private synchronized void ensureDaemonAlive() {
        if (!useJdbc && (workerProcess == null || !workerProcess.isAlive())) {
            txDepth = 0;
            startNativeSqliteDaemon();
        }
    }

    public Path getDbFile() {
        return dbFile;
    }

    public synchronized String getSqliteVersion() {
        List<Map<String, Object>> rows = query("SELECT sqlite_version() AS ver");
        if (!rows.isEmpty()) {
            return String.valueOf(rows.get(0).get("ver"));
        }
        return "3.x";
    }

    public synchronized void executeScript(String sqlScript) {
        if (useJdbc) {
            try (Statement st = jdbcConnection.createStatement()) {
                for (String part : sqlScript.split(";")) {
                    String trimmed = part.trim();
                    if (!trimmed.isEmpty()) {
                        st.execute(trimmed);
                    }
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Ошибка выполнения SQL-схемы: " + e.getMessage(), e);
            }
            return;
        }
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("op", "script");
        req.put("sql", sqlScript);
        sendDaemonRequest(req);
    }

    public synchronized int execute(String sql, Object... params) {
        if (useJdbc) {
            try (PreparedStatement ps = jdbcConnection.prepareStatement(sql)) {
                bindJdbcParams(ps, params);
                return ps.executeUpdate();
            } catch (SQLException e) {
                throw new IllegalStateException("Ошибка SQL UPDATE/INSERT: " + e.getMessage(), e);
            }
        }
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("op", "exec");
        req.put("sql", sql);
        req.put("params", normalizeParams(params));
        Map<String, Object> resp = sendDaemonRequest(req);
        return JsonCodec.getInt(resp, "changes", 0);
    }

    public synchronized List<Map<String, Object>> query(String sql, Object... params) {
        if (useJdbc) {
            try (PreparedStatement ps = jdbcConnection.prepareStatement(sql)) {
                bindJdbcParams(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    ResultSetMetaData meta = rs.getMetaData();
                    int cols = meta.getColumnCount();
                    List<Map<String, Object>> rows = new ArrayList<>();
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        for (int i = 1; i <= cols; i++) {
                            row.put(meta.getColumnLabel(i), rs.getObject(i));
                        }
                        rows.add(row);
                    }
                    return rows;
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Ошибка SQL SELECT: " + e.getMessage(), e);
            }
        }
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("op", "query");
        req.put("sql", sql);
        req.put("params", normalizeParams(params));
        Map<String, Object> resp = sendDaemonRequest(req);
        List<Object> rawRows = JsonCodec.asList(resp.get("rows"));
        List<Map<String, Object>> out = new ArrayList<>(rawRows.size());
        for (Object r : rawRows) {
            out.add(JsonCodec.asMap(r));
        }
        return out;
    }

    public synchronized Map<String, Object> queryOne(String sql, Object... params) {
        List<Map<String, Object>> rows = query(sql, params);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public synchronized <T> T inTransaction(Callable<T> action) {
        boolean outermost = (txDepth == 0);
        if (outermost) {
            execute("BEGIN IMMEDIATE");
        }
        txDepth++;
        try {
            T result = action.call();
            txDepth--;
            if (outermost) {
                execute("COMMIT");
            }
            return result;
        } catch (RuntimeException re) {
            txDepth = Math.max(0, txDepth - 1);
            if (outermost) {
                safeRollback();
            }
            throw re;
        } catch (Exception e) {
            txDepth = Math.max(0, txDepth - 1);
            if (outermost) {
                safeRollback();
            }
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    public synchronized void inTransactionVoid(Runnable action) {
        inTransaction(() -> {
            action.run();
            return null;
        });
    }

    private void safeRollback() {
        try {
            execute("ROLLBACK");
        } catch (Exception ignored) {
        }
    }

    private void bindJdbcParams(PreparedStatement ps, Object[] params) throws SQLException {
        if (params == null) return;
        for (int i = 0; i < params.length; i++) {
            Object val = params[i];
            if (val instanceof Boolean b) {
                ps.setInt(i + 1, b ? 1 : 0);
            } else {
                ps.setObject(i + 1, val);
            }
        }
    }

    private List<Object> normalizeParams(Object[] params) {
        List<Object> list = new ArrayList<>();
        if (params == null) return list;
        for (Object p : params) {
            if (p instanceof Boolean b) {
                list.add(b ? 1 : 0);
            } else {
                list.add(p);
            }
        }
        return list;
    }

    private Map<String, Object> sendDaemonRequest(Map<String, Object> req) {
        ensureDaemonAlive();
        try {
            workerIn.write(JsonCodec.stringify(req));
            workerIn.write('\n');
            workerIn.flush();
            String respLine = workerOut.readLine();
            if (respLine == null) {
                throw new IllegalStateException("Соединение с движком SQLite прервалось");
            }
            Map<String, Object> resp = JsonCodec.parseObject(respLine);
            if (!JsonCodec.getBoolean(resp, "ok", false)) {
                throw new IllegalStateException("SQL ошибка: " + JsonCodec.getString(resp, "error", "Unknown"));
            }
            return resp;
        } catch (IOException e) {
            throw new IllegalStateException("Ошибка ввода-вывода SQLite: " + e.getMessage(), e);
        }
    }

    @Override
    public synchronized void close() {
        if (jdbcConnection != null) {
            try {
                jdbcConnection.close();
            } catch (SQLException ignored) {
            }
        }
        if (workerProcess != null) {
            workerProcess.destroy();
        }
    }
}
