package com.kucl;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import redis.clients.jedis.Jedis;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;

/**
 * KuCL demo app: two backing services, two different jobs.
 *
 *  - MySQL  -> durable system of record. Every visit is inserted as a row.
 *              Survives Pod/container restarts as long as its own storage does.
 *  - Redis  -> fast, disposable cache/counter. incr() on every hit.
 *              If Redis restarts with no persistence configured, this counter
 *              resets to zero -- which is the point: it's for speed, not truth.
 *
 * Intended to be run as its own container/Pod, talking to separate MySQL and
 * Redis containers/Pods over the network (see docker-compose.yml / Dockerfile).
 * All connection details come from environment variables so it drops straight
 * into a Docker Compose file, a Kubernetes Deployment + Secret/ConfigMap, etc.
 */
public class App {

    private static String env(String key, String def) {
        String v = System.getenv(key);
        return (v == null || v.isEmpty()) ? def : v;
    }

    private static final String MYSQL_HOST     = env("MYSQL_HOST", "localhost");
    private static final String MYSQL_PORT     = env("MYSQL_PORT", "3306");
    private static final String MYSQL_DB       = env("MYSQL_DB", "kucl_app");
    private static final String MYSQL_USER     = env("MYSQL_USER", "root");
    private static final String MYSQL_PASSWORD = env("MYSQL_PASSWORD", "root");

    private static final String REDIS_HOST = env("REDIS_HOST", "localhost");
    private static final int    REDIS_PORT = Integer.parseInt(env("REDIS_PORT", "6379"));

    private static final int APP_PORT = Integer.parseInt(env("APP_PORT", "8080"));

    private static Connection getMysqlConnection() throws Exception {
        String url = String.format(
                "jdbc:mysql://%s:%s/%s?useSSL=false&allowPublicKeyRetrieval=true",
                MYSQL_HOST, MYSQL_PORT, MYSQL_DB);
        return DriverManager.getConnection(url, MYSQL_USER, MYSQL_PASSWORD);
    }

    /** Creates the visits table if it doesn't exist yet. Safe to call on every startup. */
    private static void ensureSchema() {
        String ddl = "CREATE TABLE IF NOT EXISTS visits (" +
                "id INT AUTO_INCREMENT PRIMARY KEY, " +
                "visited_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP, " +
                "client VARCHAR(64))";
        int attempts = 0;
        while (attempts < 10) {
            try (Connection conn = getMysqlConnection(); Statement st = conn.createStatement()) {
                st.execute(ddl);
                System.out.println("MySQL schema ready.");
                return;
            } catch (Exception e) {
                attempts++;
                System.err.println("MySQL not ready yet (attempt " + attempts + "): " + e.getMessage());
                try { Thread.sleep(3000); } catch (InterruptedException ignored) {}
            }
        }
        System.err.println("Giving up on MySQL schema init after 10 attempts. App will still start.");
    }

    /** GET / -> increments the Redis counter, inserts a MySQL row, reports both. */
    static class VisitHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            long redisCount = -1;
            int mysqlTotal = -1;
            StringBuilder warnings = new StringBuilder();

            try (Jedis jedis = new Jedis(REDIS_HOST, REDIS_PORT)) {
                redisCount = jedis.incr("visit_count");
            } catch (Exception e) {
                warnings.append("Redis error: ").append(e.getMessage()).append("\n");
            }

            try (Connection conn = getMysqlConnection()) {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO visits (client) VALUES (?)")) {
                    ps.setString(1, String.valueOf(exchange.getRemoteAddress()));
                    ps.executeUpdate();
                }
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM visits")) {
                    if (rs.next()) mysqlTotal = rs.getInt(1);
                }
            } catch (Exception e) {
                warnings.append("MySQL error: ").append(e.getMessage()).append("\n");
            }

            String body = "KuCL Redis + MySQL Demo\n" +
                    "------------------------\n" +
                    "Redis visit_count  (cache, resets if Redis restarts fresh): " + redisCount + "\n" +
                    "MySQL total visits (durable, survives Redis restart):       " + mysqlTotal + "\n" +
                    (warnings.length() == 0 ? "" : "\nWarnings:\n" + warnings);

            byte[] bytes = body.getBytes();
            exchange.getResponseHeaders().set("Content-Type", "text/plain");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    /** GET /recent -> last 5 visit timestamps from MySQL, to make "the data is really there" visible. */
    static class RecentHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            StringBuilder body = new StringBuilder("Last 5 visits (from MySQL):\n");
            try (Connection conn = getMysqlConnection();
                 Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery(
                         "SELECT id, visited_at, client FROM visits ORDER BY id DESC LIMIT 5")) {
                while (rs.next()) {
                    Timestamp ts = rs.getTimestamp("visited_at");
                    body.append(String.format("  #%d  %s  from %s%n",
                            rs.getInt("id"), ts, rs.getString("client")));
                }
            } catch (Exception e) {
                body.append("MySQL error: ").append(e.getMessage());
            }
            byte[] bytes = body.toString().getBytes();
            exchange.getResponseHeaders().set("Content-Type", "text/plain");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    static class HealthHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange exchange) throws IOException {
            byte[] bytes = "OK".getBytes();
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        ensureSchema();
        HttpServer server = HttpServer.create(new InetSocketAddress(APP_PORT), 0);
        server.createContext("/", new VisitHandler());
        server.createContext("/recent", new RecentHandler());
        server.createContext("/health", new HealthHandler());
        server.setExecutor(null);
        System.out.println("KuCL Redis+MySQL demo listening on :" + APP_PORT);
        server.start();
    }
}
